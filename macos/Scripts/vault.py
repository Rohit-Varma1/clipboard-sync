#!/usr/bin/env python3
"""Build a candidate once; freeze and reuse its exact signed bytes across app updates."""
import argparse
import hashlib
import json
from pathlib import Path
import plistlib
import platform
import re
import shutil
import subprocess
import signing

ROOT = signing.ROOT
SOURCES = [ROOT / 'Vault/main.swift', ROOT / 'Sources/ClipboardMac/VaultWire.swift']
FROZEN = ROOT / 'Vault/Prebuilt'
SERVICE = 'com.rohitvarma.clipboard.mac.vault'

def source_hash():
    return hashlib.sha256(b'\0'.join(p.read_bytes() for p in SOURCES)).hexdigest()

def hashes(bundle):
    return {str(p.relative_to(bundle)): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(bundle.rglob('*')) if p.is_file()}

def inspect(bundle):
    result = subprocess.run(['/usr/bin/codesign', '-d', '--verbose=4', str(bundle)], capture_output=True, text=True, check=True)
    return re.search(r'^CDHash=(\w+)$', result.stderr, re.MULTILINE).group(1)

def candidate():
    config = signing.require_identity()
    bundle = ROOT / '.build/vault-candidate/ClipboardVault.xpc'
    if bundle.exists(): shutil.rmtree(bundle)
    (bundle / 'Contents/MacOS').mkdir(parents=True)
    info = {'CFBundleIdentifier': SERVICE, 'CFBundleName': 'Clipboard Vault', 'CFBundleExecutable': 'ClipboardVault',
            'CFBundlePackageType': 'XPC!', 'CFBundleVersion': '1', 'CFBundleShortVersionString': '1.0',
            'LSMinimumSystemVersion': '15.0', 'ClipboardSignerSHA1': config['sha1'], 'ClipboardVaultSourceHash': source_hash(),
            'XPCService': {'ServiceType': 'Application', 'RunLoopType': 'NSRunLoop', 'JoinExistingSession': True}}
    (bundle / 'Contents/Info.plist').write_bytes(plistlib.dumps(info))
    subprocess.run(['swiftc', '-swift-version', '5', '-O', '-target', 'arm64-apple-macos15.0',
                    *map(str, SOURCES), '-o', str(bundle / 'Contents/MacOS/ClipboardVault')], check=True)
    signing.sign(bundle, SERVICE)
    print(bundle)

def verify(folder):
    config = signing.require_identity()
    bundle = folder / 'ClipboardVault.xpc'
    manifest = json.loads((folder / 'manifest.json').read_text())
    if platform.machine() != manifest['architecture']:
        raise RuntimeError('The frozen vault supports Apple Silicon. A different architecture needs its own validated vault build.')
    if manifest['sourceSHA256'] != source_hash() or manifest['files'] != hashes(bundle):
        raise RuntimeError('Frozen vault source or bytes changed. An intentional vault update needs fresh validation and may require Keychain approval.')
    info = plistlib.loads((bundle / 'Contents/Info.plist').read_bytes())
    if info['ClipboardSignerSHA1'] != config['sha1'] or manifest['cdhash'] != inspect(bundle):
        raise RuntimeError('Frozen vault signing identity changed')
    subprocess.run(['/usr/bin/codesign', '--verify', '--strict', '--test-requirement', '=' + signing.requirement(config, SERVICE), str(bundle)], check=True)
    return bundle, manifest

def freeze():
    if FROZEN.exists(): raise RuntimeError('Refusing to replace the frozen vault. Normal app builds must retain its exact bytes.')
    bundle = ROOT / '.build/vault-candidate/ClipboardVault.xpc'
    info = plistlib.loads((bundle / 'Contents/Info.plist').read_bytes())
    if info['ClipboardVaultSourceHash'] != source_hash(): raise RuntimeError('Rebuild the candidate after changing vault source')
    FROZEN.mkdir(parents=True)
    shutil.copytree(bundle, FROZEN / bundle.name)
    manifest = {'version': 1, 'architecture': 'arm64', 'sourceSHA256': source_hash(), 'cdhash': inspect(bundle), 'files': hashes(bundle)}
    (FROZEN / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    verify(FROZEN)
    print('Vault frozen; subsequent builds will copy these exact signed bytes')

def embed(app):
    bundle, manifest = verify(FROZEN)
    destination = app / 'Contents/XPCServices' / bundle.name
    if destination.exists(): shutil.rmtree(destination)
    shutil.copytree(bundle, destination)
    plist = app / 'Contents/Info.plist'
    info = plistlib.loads(plist.read_bytes())
    info.update(ClipboardSignerSHA1=signing.read_identity()['sha1'], ClipboardVaultCDHash=manifest['cdhash'])
    plist.write_bytes(plistlib.dumps(info))

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=['candidate', 'freeze', 'check', 'embed'])
    parser.add_argument('app', nargs='?', type=Path)
    args = parser.parse_args()
    try:
        if args.command == 'candidate': candidate()
        elif args.command == 'freeze': freeze()
        elif args.command == 'check': verify(FROZEN); print('Frozen vault signature, source and bytes verified')
        elif args.app: embed(args.app)
        else: parser.error('embed requires an app bundle')
    except (OSError, RuntimeError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        parser.exit(1, str(error) + '\n')
