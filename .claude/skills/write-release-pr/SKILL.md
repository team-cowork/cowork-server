---
name: write-release-pr
description: Open the production release PR from develop to main. Creates the PR titled vYYYYMMDD.n, labeled release:릴리즈, and filled from PULL_REQUEST_TEMPLATE.md. Prod CD allocates and stamps changed module versions after the merge. Use when deploying develop to main; use write-pr for feature PRs.
allowed-tools: Bash(git *:*), Bash(gh *:*), Bash(cat *:*), Read, Write, AskUserQuestion
---

Same flow as `write-pr` (gather → body file → preview → create → cleanup), with a fixed title and label and `develop` → `main` as head/base. Do not edit module versions or push a version commit; Prod CD owns version allocation, stamping, and the final push to `main`.

## Step 1 — Check Preconditions

```bash
git fetch origin --tags --quiet
git status --porcelain
```

If this output is not empty, stop and report: the working tree is not clean, and `git checkout` would move the local changes to `develop`. Run the next block only when the output is empty.

```bash
git checkout develop
git pull --ff-only origin develop
git status -sb
gh pr list --base main --head develop --state open --json number,url
```

Switch to `develop` and fast-forward it without asking. Stop and report when any of these hold:
- `git checkout` or `git pull --ff-only` fails, or `develop` is still ahead of `origin/develop` (local commits that are not pushed).
- An open `develop` → `main` PR already exists (report its URL).

## Step 2 — Gather Context

```bash
git log --first-parent --format='%h %s' origin/main..origin/develop
git log --no-merges --format='%h %s' origin/main..origin/develop
git tag --list 'v*'
cat .github/PULL_REQUEST_TEMPLATE.md
```

Collect the included PR numbers from the `Merge pull request #N` lines and read their titles with `gh pr view N --json title`. Commits pushed straight to `develop` have no PR; note them from the second log. If there is nothing between `origin/main` and `origin/develop`, stop: there is nothing to release.

## Step 3 — Write Body & Show Preview

**Title** — `v{RELEASE_VERSION}` (e.g., `v20261019.0`). No scope or description. Use the user's requested version when provided; otherwise use today's date in Asia/Seoul and one more than the largest existing tag sequence for that date, starting at 0. Set `RELEASE_VERSION` to that value without the `v` prefix. This only selects the PR title: do not create a tag or change source files. Prod CD independently assigns the actual release version after merge, so the title can differ if the date changes or another release reserves a version first. CI checks the title format without comparing it to a VERSION file or module versions.

**Label** — `release:릴리즈`.

**Body** — Follow the `.github/PULL_REQUEST_TEMPLATE.md` structure:
- `## 개요`: one sentence naming the range, e.g. "#530 ~ #532 사이의 변경사항을 상용환경에 반영합니다." or "#521 의 변경사항을 …" for a single PR.
- `## 본문`: a flat list of the included PRs as `- #N PR 제목`, then direct commits as `- 커밋 메시지` when any. Add a line for merge conditions only when the user mentions one (e.g., a PR that must land in `develop` first).
- `## 배포 요약`: write one short Korean bullet per PR with client-visible changes. Read the PR body and summarize its related changes in a single phrase of about 35 characters. Use the actual PR number once and end with the action (e.g. `- #1180 MCP 도구 연결 승인/거부, 권한 조회 및 연결 해제 구현.`). For a direct commit, use the full commit SHA.
- Korean 합쇼체, no emojis, max 2500 characters, technical identifiers in backticks.
- Punctuation: applies to the Korean body this skill writes, not to the English in these instructions.
  - Avoid the dash `—`. Use a comma or split the sentence instead.
  - Avoid the middle dot `·`. Use a slash `/` where possible: write `읽기/쓰기`, not `읽기·쓰기`.
  - Parentheses follow a looser rule. Do not put a long aside that breaks the flow of a sentence in parentheses; split the sentence instead. A short aside, the original term at its first use, and the expansion of an abbreviation may use parentheses.
  - Exception: `—` and `·` inside a code name in backticks or inside a fixed format stay as written.

Write the body to `PR_BODY.md`, then display:

```
## PR 제목 / 라벨
- v{RELEASE_VERSION} / release:릴리즈

## PR 본문 미리보기
[body content]
```

## Step 4 — Create PR

Then create the PR. If `gh label list` does not contain `release:릴리즈`, drop `--label` and create it unlabeled; never create or swap the label.

```bash
gh pr create --base main --head develop --title "v${RELEASE_VERSION}" --body-file PR_BODY.md --label "release:릴리즈"
```

Display the PR URL. If the label was dropped, say so in one line. Cleanup: remove `PR_BODY.md`.

After the merge, Prod CD reserves the tag, stamps only selected image modules, deploys them, pushes their version fields to `main`, and publishes the GitHub Release. No root VERSION file or local bump command is used. Release notes for it are written with the `write-release-notes` skill.
