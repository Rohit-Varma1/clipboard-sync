#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
python3 Scripts/signing.py check
vault="$PWD/Vault/Prebuilt/ClipboardVault.xpc"
if [[ "${1:-}" == --candidate ]]; then
    vault="$PWD/.build/vault-candidate/ClipboardVault.xpc"
else
    python3 -B Scripts/vault.py check
fi
checking="$(mktemp -d "$PWD/.build/signing-check.XXXXXX")"
account="$(uuidgen)"
created=false
probe="$checking/revision-a.app/Contents/MacOS/Probe"
cleanup() {
    local status=$?
    trap - EXIT
    if [[ "$created" == true ]] && ! "$probe" delete "$account"; then
        echo "Could not remove the disposable item. Cleanup helper retained at: $probe" >&2
        echo "Disposable item account: $account" >&2
        exit 1
    fi
    rm -rf "$checking"
    exit "$status"
}
trap cleanup EXIT
python3 - "$checking" "$vault" <<'PY'
from pathlib import Path
import json, plistlib, re, shutil, subprocess, sys
folder, vault = map(Path, sys.argv[1:])
config = json.loads(Path('Signing/identity.json').read_text())
subprocess.run(['codesign', '--verify', '--strict', str(vault)], check=True)
signature = subprocess.run(['codesign', '-d', '--verbose=4', str(vault)], capture_output=True, text=True, check=True)
hash = re.search(r'^CDHash=(\w+)$', signature.stderr, re.MULTILINE).group(1)
for revision in ('revision-a', 'revision-b', 'adhoc', 'wrong-id', 'changed-vault'):
    app = folder / (revision + '.app')
    (app / 'Contents/MacOS').mkdir(parents=True)
    shutil.copytree(vault, app / 'Contents/XPCServices/ClipboardVault.xpc')
    identifier = 'com.rohitvarma.clipboard.mac' if revision != 'wrong-id' else 'com.rohitvarma.clipboard.wrong-id'
    info = {'CFBundleIdentifier': identifier, 'CFBundleName': 'Clipboard Signing Check', 'CFBundleExecutable': 'Probe',
            'CFBundlePackageType': 'APPL', 'CFBundleVersion': '1' if revision == 'revision-a' else '2',
            'ClipboardSignerSHA1': config['sha1'], 'ClipboardVaultCDHash': hash}
    (app / 'Contents/Info.plist').write_bytes(plistlib.dumps(info))
    if revision == 'changed-vault':
        altered = app / 'Contents/XPCServices/ClipboardVault.xpc/Contents/Info.plist'
        altered_info = plistlib.loads(altered.read_bytes())
        altered_info['CFBundleVersion'] = 'unapproved-test-revision'
        altered.write_bytes(plistlib.dumps(altered_info))
PY
swiftc -swift-version 5 -parse-as-library -target arm64-apple-macos15.0 Sources/ClipboardMac/VaultWire.swift Sources/ClipboardMac/VaultTransport.swift Scripts/KeychainSigningProbe.swift -o "$probe"
swiftc -swift-version 5 -parse-as-library -D REVISION_TWO -target arm64-apple-macos15.0 Sources/ClipboardMac/VaultWire.swift Sources/ClipboardMac/VaultTransport.swift Scripts/KeychainSigningProbe.swift -o "$checking/revision-b.app/Contents/MacOS/Probe"
cp "$checking/revision-b.app/Contents/MacOS/Probe" "$checking/adhoc.app/Contents/MacOS/Probe"
cp "$checking/revision-b.app/Contents/MacOS/Probe" "$checking/wrong-id.app/Contents/MacOS/Probe"
cp "$checking/revision-b.app/Contents/MacOS/Probe" "$checking/changed-vault.app/Contents/MacOS/Probe"
python3 Scripts/signing.py sign "$checking/changed-vault.app/Contents/XPCServices/ClipboardVault.xpc" --identifier com.rohitvarma.clipboard.mac.vault
python3 Scripts/signing.py sign "$checking/revision-a.app"
python3 Scripts/signing.py sign "$checking/revision-b.app"
python3 Scripts/signing.py sign "$checking/wrong-id.app" --identifier com.rohitvarma.clipboard.wrong-id
python3 Scripts/signing.py sign "$checking/changed-vault.app"
codesign --force --sign - --options runtime --identifier com.rohitvarma.clipboard.mac "$checking/adhoc.app"
python3 - "$checking" <<'PY'
from pathlib import Path
import re, subprocess, sys
folder = Path(sys.argv[1])
def inspect(name, *args):
    r = subprocess.run(['codesign', '-d', *args, str(folder / (name + '.app'))], capture_output=True, text=True, check=True)
    return r.stdout + r.stderr
first = inspect('revision-a', '-r-'); second = inspect('revision-b', '-r-')
assert re.search(r'designated => .*', first).group() == re.search(r'designated => .*', second).group()
first_hash = re.search(r'^CDHash=(.*)$', inspect('revision-a', '--verbose=4'), re.MULTILINE).group(1)
second_hash = re.search(r'^CDHash=(.*)$', inspect('revision-b', '--verbose=4'), re.MULTILINE).group(1)
assert first_hash != second_hash, 'The test must use genuinely different binaries'
print('Different app builds retain the same certificate-bound identity and frozen vault')
PY
"$probe" create "$account"
created=true
"$checking/revision-b.app/Contents/MacOS/Probe" read "$account"
"$checking/adhoc.app/Contents/MacOS/Probe" denied "$account"
"$checking/wrong-id.app/Contents/MacOS/Probe" denied "$account"
"$checking/changed-vault.app/Contents/MacOS/Probe" denied "$account"
echo "PASS: changed builds retain Keychain access; wrong-signature clients, wrong-identifier clients and an altered helper are denied"
