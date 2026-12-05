#!/usr/bin/env python3
"""Validate/stage releases; explicit offline activation with backup and rollback. No DNS/firewall/proxy changes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from datetime import datetime, timezone
from urllib.parse import urlsplit


def validate(path):
    config = {}
    for line in Path(path).read_text(encoding='utf-8').splitlines():
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        key, sep, value = line.partition('=')
        if not sep or key.strip() in config:
            raise ValueError('Malformed or duplicate property')
        config[key.strip()] = value.strip()
    if config.get('server.forward-headers-strategy') != 'none':
        raise ValueError('Forwarding strategy must be none')
    if config.get('jarvis.remote.enabled') not in ('true', 'false'):
        raise ValueError('Explicit remote mode required')
    url = urlsplit(config.get('jarvis.remote.public-base-url', ''))
    if (url.scheme != 'https' or not url.hostname or url.username or url.password
            or url.path not in ('', '/') or url.query or url.fragment):
        raise ValueError('HTTPS public origin required')
    if config['jarvis.remote.enabled'] == 'true' and url.hostname.endswith('.invalid'):
        raise ValueError('Replace the placeholder domain before activation')
    import ipaddress
    peers = config.get('jarvis.remote.trusted-proxies', '').split(',')
    if not peers or not all(p.strip() for p in peers):
        raise ValueError('Explicit trusted proxy addresses required')
    for peer in peers:
        ipaddress.ip_address(peer.strip())
    return config


def contained(root, path):
    root, path = Path(root).resolve(), Path(path).resolve()
    if path == root or not path.is_relative_to(root):
        raise ValueError('Path must remain below deployment root')
    return path


def stopped(service):
    result = subprocess.run(['systemctl', 'show', service, '-p', 'ActiveState', '-p', 'MainPID'],
                            capture_output=True, text=True, check=True)
    state = dict(line.split('=', 1) for line in result.stdout.splitlines() if '=' in line)
    if state.get('ActiveState') not in ('inactive', 'failed') or state.get('MainPID') != '0':
        raise RuntimeError('Stop the service explicitly before activation/rollback for a consistent backup')


def inspect():
    # Read-only: do not dump environment variables or command lines containing secrets.
    print(Path('/etc/os-release').read_text())
    for command in (['java', '-version'], ['systemctl', 'show', 'jarvis.service',
                     '-p', 'User', '-p', 'WorkingDirectory', '-p', 'FragmentPath', '-p', 'ActiveState'],
                    ['nvidia-smi', '--query-gpu=name,memory.total,driver_version', '--format=csv']):
        subprocess.run(command, check=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['inspect', 'validate', 'stage', 'activate', 'rollback'])
    parser.add_argument('--config', type=Path)
    parser.add_argument('--jar', type=Path)
    parser.add_argument('--root', type=Path, default=Path('/opt/jarvis'))
    parser.add_argument('--release', type=Path)
    parser.add_argument('--backup', type=Path)
    parser.add_argument('--confirm-offline-change', action='store_true')
    args = parser.parse_args()
    if args.action == 'inspect':
        inspect(); return
    if args.action == 'validate':
        validate(args.config); print('Configuration valid'); return
    root = args.root.resolve()
    if args.action == 'stage':
        validate(args.config)
        if not args.jar.is_file() or args.jar.suffix != '.jar':
            raise ValueError('Packaged Core JAR required')
        release = contained(root, root / 'releases' / datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%S%fZ'))
        release.mkdir(parents=True, mode=0o700)
        shutil.copy2(args.jar, release / 'core.jar'); shutil.copy2(args.config, release / 'remote.properties')
        (release / 'manifest.json').write_text(json.dumps({name: hashlib.sha256((release / name).read_bytes()).hexdigest()
                                                       for name in ('core.jar', 'remote.properties')}, indent=2))
        print(release); return
    if not args.confirm_offline_change or root != Path('/opt/jarvis'):
        raise ValueError('Offline mutation requires --confirm-offline-change and /opt/jarvis')
    stopped('jarvis.service')
    if args.action == 'activate':
        release = contained(root, args.release)
        manifest = json.loads((release / 'manifest.json').read_text())
        for name in ('core.jar', 'remote.properties'):
            if hashlib.sha256((release / name).read_bytes()).hexdigest() != manifest[name]:
                raise ValueError('Staged checksum mismatch')
        validate(release / 'remote.properties')
        backup = contained(root, root / 'backups' / datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%S%fZ'))
        backup.mkdir(parents=True, mode=0o700)
        # Core is stopped. Preserve complete DB/WAL and filesystem state together.
        for name in ('core.jar', 'remote.properties', 'data', 'config', 'knowledge', 'temp-workspaces'):
            source = root / name
            if source.is_symlink():
                raise ValueError('Symlinked deployment state requires operator-managed backup')
            if source.is_dir(): shutil.copytree(source, backup / name, symlinks=True)
            elif source.exists(): shutil.copy2(source, backup / name)
        for name in ('core.jar', 'remote.properties'):
            shutil.copy2(release / name, root / name)
        print('Activated offline. Backup:', backup)
        print('Operator must start jarvis.service and run acceptance tests. Remote ingress stays separately controlled.')
    else:
        backup = contained(root, args.backup)
        if not backup.is_dir() or not backup.is_relative_to(root / 'backups'):
            raise ValueError('Select an existing deployment backup')
        # Preserve current data for reconciliation; never delete active state.
        displaced = contained(root, root / 'backups' / ('before-rollback-' + datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%S%fZ')))
        displaced.mkdir(mode=0o700)
        for name in ('core.jar', 'remote.properties', 'data', 'config', 'knowledge', 'temp-workspaces'):
            if (root / name).is_symlink(): raise ValueError('Symlinked state requires operator rollback')
            target = contained(root, root / name)
            if target.exists(): shutil.move(str(target), str(displaced / name))
            source = backup / name
            if source.is_dir(): shutil.copytree(source, target, symlinks=True)
            elif source.is_file(): shutil.copy2(source, target)
        print('Restored offline. Newer state preserved:', displaced)


if __name__ == '__main__':
    main()
