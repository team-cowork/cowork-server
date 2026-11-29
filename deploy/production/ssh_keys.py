"""Publish a complete set of VM identities under the deployment lock."""
import argparse
import ctypes
import os
from pathlib import Path
import subprocess
import sys
import tempfile


def publish(staging):
    public_keys = set()
    private_keys = list(staging.iterdir())
    if not private_keys:
        raise ValueError('No VM deployment identities to install')
    for private in private_keys:
        host = private.name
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

    destination = staging.parent / 'deploy-ssh'
    if not destination.exists():
        staging.rename(destination)
        return
    # Both names stay valid during the exchange. The caller cleans up the previous set at staging.
    libc = ctypes.CDLL(None, use_errno=True)
    old, new = os.fsencode(staging), os.fsencode(destination)
    if sys.platform == 'darwin':
        result = libc.renamex_np(old, new, 2)  # RENAME_SWAP
    else:
        result = libc.renameat2(-100, old, -100, new, 2)  # AT_FDCWD, RENAME_EXCHANGE
    if result != 0:
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error), str(destination))


def install_keys(state, hosts):
    with tempfile.TemporaryDirectory(dir=state) as temporary:
        staging = Path(temporary)
        for host in hosts:
            secret = os.environ.get('DEPLOY_SSH_KEY_' + host.upper(), '').strip()
            if not secret:
                raise ValueError(f'Missing deployment SSH key for {host}')
            private = staging / host
            private.touch(mode=0o600)
            private.write_text(secret + '\n')
        publish(staging)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--publish-staged', type=Path, metavar='DIRECTORY')
    args = parser.parse_args()
    state = Path(os.environ['COWORK_PLATFORM_STATE_DIR']).resolve()
    if args.publish_staged is not None:
        staging = args.publish_staged.resolve()
        if staging.parent != state or not staging.name.startswith('.deploy-ssh-') or args.publish_staged.is_symlink():
            raise ValueError('Use a temporary key directory inside the runner state directory')
        publish(staging)
        return
    import yaml

    root = Path(__file__).resolve().parents[2]
    if not state.is_dir() or state.is_relative_to(root):
        raise SystemExit('Use a private platform state directory outside the checkout')
    inventory = yaml.safe_load((root / 'deploy/ansible/inventory/production.yml').read_text())
    install_keys(state, inventory['all']['hosts'])


if __name__ == '__main__':
    try:
        main()
    except ValueError as error:
        raise SystemExit(str(error)) from None
