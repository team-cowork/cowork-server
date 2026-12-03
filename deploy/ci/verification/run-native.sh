#!/usr/bin/env bash
# Optional native adapters selected explicitly by a module's Dockerfile verify stage.
set -euo pipefail

if [[ $# -ne 4 ]]; then
  echo "Usage: $0 <go|bun|dotnet> <module> <absolute-source-root> <absolute-output-dir>" >&2
  exit 2
fi

runner=$1
module=$2
source_root=$3
output_dir=$4

case "$source_root:$output_dir" in
  /*:/*) ;;
  *) echo "Source and output directories must be absolute paths." >&2; exit 2 ;;
esac
case "$runner" in
  go|bun|dotnet) ;;
  *) echo "Unsupported coverage runner: $runner" >&2; exit 2 ;;
esac

source_root=$(cd "$source_root" && pwd -P)
module_dir=$(python3 - "$source_root" "$module" <<'PY'
import sys
from pathlib import Path
root = Path(sys.argv[1]).resolve()
relative = Path(sys.argv[2])
module = (root / relative).resolve()
if relative.is_absolute() or '..' in relative.parts or module == root or not module.is_relative_to(root):
    raise SystemExit('Module must be a relative directory inside the source checkout')
if not module.is_dir():
    raise SystemExit(f'Module is absent: {relative}')
print(module)
PY
)
mkdir -p "$output_dir"
output_dir=$(cd "$output_dir" && pwd -P)
rm -f "$output_dir/report.json" "$output_dir/report.out" \
  "$output_dir/raw-go.out" "$output_dir/coverage-summary.json" \
  "$output_dir/report.info"
cd "$module_dir"

case "$runner" in
  go)
    go test -coverpkg=./... -covermode=atomic -coverprofile="$output_dir/raw-go.out" ./...
    cp "$output_dir/raw-go.out" "$output_dir/report.out"
    ;;
  bun)
    bun install --frozen-lockfile
    # The module's `test` script invokes Jest directly, so `bun run test --` appends
    # flags without resolving a script chain. (d1ng1724, 2026-12-03T01:16:30Z)
    bun run test -- --showConfig > "$output_dir/jest-config.json"
    python3 - "$output_dir/jest-config.json" "$output_dir/jest-coverage-globs.txt" <<'PY'
import json
import sys
from pathlib import Path
configs = json.loads(Path(sys.argv[1]).read_text())['configs']
scopes = [config.get('collectCoverageFrom') or ['**/*.{js,jsx,mjs,cjs,ts,tsx,mts,cts}'] for config in configs]
if not scopes or any(scope != scopes[0] for scope in scopes):
    raise SystemExit('Jest projects with different coverage scopes require a project-aware adapter')
patterns = scopes[0] + [
    '!**/*.{spec,test}.{js,jsx,mjs,cjs,ts,tsx,mts,cts}',
    '!**/*.d.{ts,mts,cts}',
    '!**/{test,tests,__tests__,node_modules,generated,build,dist,coverage}/**',
]
if any(not isinstance(pattern, str) or '\n' in pattern or '\r' in pattern for pattern in patterns):
    raise SystemExit('Invalid Jest coverage glob')
Path(sys.argv[2]).write_text(''.join(f'{pattern}\n' for pattern in patterns))
PY
    coverage_args=()
    while IFS= read -r pattern; do
      coverage_args+=("--collectCoverageFrom=$pattern")
    done < "$output_dir/jest-coverage-globs.txt"
    bun run test -- --coverage --runInBand \
      --coverageDirectory="$output_dir" \
      --coverageReporters=json-summary --coverageReporters=text-summary \
      --coverageThreshold='{}' "${coverage_args[@]}"
    cp "$output_dir/coverage-summary.json" "$output_dir/report.json"
    ;;
  dotnet)
    results=$(mktemp -d "${TMPDIR:-/tmp}/cowork-dotnet.XXXXXX")
    trap 'rm -rf "$results"' EXIT
    # The module solution discovers every test project; coverlet measures the
    # production assemblies they load and excludes the test assemblies.
    dotnet test --collect:"XPlat Code Coverage" --results-directory "$results" \
      -- DataCollectionRunSettings.DataCollectors.DataCollector.Configuration.Format=lcov
    find "$results" -name coverage.info -exec cat {} + > "$output_dir/report.info"
    if [[ ! -s "$output_dir/report.info" ]]; then
      echo "dotnet test produced no LCOV coverage report" >&2
      exit 1
    fi
    ;;
esac
