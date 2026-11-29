"""Install the production inventory's SSH identities under the deployment lock."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]


def install_keys(state, hosts):
    destination = state / 'deploy-ssh'
    with tempfile.TemporaryDirectory(dir=state) as temporary:
        staging = Path(temporary)
        public_keys = set()
        for host in hosts:
            secret = os.environ.get('DEPLOY_SSH_KEY_' + host.upper(), '').strip()
            if not secret:
                raise ValueError(f'Missing deployment SSH key for {host}')
            private = staging / host
            private.touch(mode=0o600)
            private.write_text(secret + '\n')
            result = subprocess.run(['ssh-keygen', '-y', '-P', '', '-f', str(private)],
                                    capture_output=True, text=True, env={'PATH': os.environ['PATH']})
            fields = result.stdout.split()
            if result.returncode or len(fields) < 2 or fields[0] != 'ssh-ed25519':
                raise ValueError(f'Invalid deployment Ed25519 key for {host}')
            public = ' '.join(fields[:2])
            if public in public_keys:
                raise ValueError(f'Duplicate deployment SSH key for {host}')
            public_keys.add(public)
            (staging / (host + '.pub')).write_text(f'{public} cowork-deploy-{host}\n')

        destination.mkdir(mode=0o700, exist_ok=True)
        for source in staging.iterdir():
            source.replace(destination / source.name)


if __name__ == '__main__':
    import yaml

    state = Path(os.environ['COWORK_PLATFORM_STATE_DIR']).resolve()
    if not state.is_dir() or state.is_relative_to(ROOT):
        raise SystemExit('Use a private platform state directory outside the checkout')
    inventory = yaml.safe_load((ROOT / 'deploy/ansible/inventory/production.yml').read_text())
    try:
        install_keys(state, inventory['all']['hosts'])
    except ValueError as error:
        raise SystemExit(str(error)) from None
