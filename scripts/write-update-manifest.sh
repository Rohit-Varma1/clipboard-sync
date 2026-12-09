#!/usr/bin/env bash
# After acceptance, final commit and immutable R2 upload. See RohitDownloads/RELEASING.md.
set -euo pipefail
if [[ $# != 2 ]]; then
  echo 'Usage: scripts/write-update-manifest.sh APK IMMUTABLE_R2_URL' >&2
  exit 2
fi
repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
site_dir="${ROHIT_DOWNLOADS_DIR:-$HOME/AndroidStudioProjects/RohitDownloads}"
sdk_dir="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
python3 - "$repo_dir" "$site_dir" "$sdk_dir" "$1" "$2" <<'PY'
import glob, hashlib, json, pathlib, re, subprocess, sys, urllib.request, zipfile
repo, site, sdk, apk, url = sys.argv[1:]
def fail(message):
    raise SystemExit('UPDATE MANIFEST NOT WRITTEN: ' + message)
def git(directory, *args):
    return subprocess.check_output(['git', '-C', directory, *args], text=True).strip()
if git(site, 'branch', '--show-current') != 'main': fail('canonical site must be on main')
if git(repo, 'status', '--porcelain'): fail('commit the accepted app state before writing the manifest')
tools = glob.glob(sdk + '/build-tools/*/aapt2')
if not tools: fail('set ANDROID_HOME to an Android SDK containing aapt2')
aapt = sorted(tools, key=lambda p: tuple(int(n) for n in re.findall(r'\d+', p.split('/')[-2])))[-1]
badging = subprocess.check_output([aapt, 'dump', 'badging', apk], text=True).splitlines()[0]
fields = dict(re.findall(r"(\w+)='([^']*)'", badging))
if fields.get('name') != 'com.rohitvarma.clipboard': fail('not a Clipboard APK')
version = fields['versionName']
code = int(fields['versionCode'])
pattern = r'https://[^/]+/releases/clipboard/v' + re.escape(version) + r'\.([0-9a-f]{7})/Clipboard-v' + re.escape(version) + r'\.\1-Android\.apk'
match = re.fullmatch(pattern, url)
if not match: fail('URL must name this Android version and one immutable commit')
commit = match[1]
if not git(repo, 'rev-parse', 'HEAD').startswith(commit): fail('URL must name the final app HEAD commit')
feed = b'https://rohit-downloads.pages.dev/clipboard-latest.json'
with zipfile.ZipFile(apk) as archive:
    if not any(feed in archive.read(n) for n in archive.namelist() if re.fullmatch(r'classes\d*\.dex', n)):
        fail('APK does not use the production update feed')
local_sha = hashlib.sha256(pathlib.Path(apk).read_bytes()).hexdigest()
remote_hash = hashlib.sha256()
request = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0 (Clipboard release manifest writer)'})
with urllib.request.urlopen(request, timeout=60) as response:
    while chunk := response.read(1024 * 1024): remote_hash.update(chunk)
if remote_hash.hexdigest() != local_sha: fail('uploaded APK differs from the local APK')
manifest = pathlib.Path(site) / 'clipboard-latest.json'
if manifest.exists() and int(json.loads(manifest.read_text())['versionCode']) > code:
    fail('refusing to replace a newer release')
data = dict(versionCode=code, versionName=version, commit=commit, downloadUrl=url, sha256=local_sha)
manifest.write_text(json.dumps(data, indent=2) + '\n')
print('Wrote ' + str(manifest))
PY
