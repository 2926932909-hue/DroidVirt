#!/usr/bin/env bash
# Usage: tools/build_patch.sh <patch_src_dir_containing_com/droidvirt/patch/PatchEntry.java> <id> <name> <version> <description>
set -euo pipefail
SRC_DIR="$1"; ID="$2"; NAME="${3:-$2}"; VER="${4:-1}"; DESC="${5:-}"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/34.0.0"
JAVAC="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}/bin/javac"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/classes" "$TMP/dex"
"$JAVAC" --release 8 -cp "$SDK/platforms/android-34/android.jar" -d "$TMP/classes" "$SRC_DIR"/com/droidvirt/patch/*.java
"$BT/d8" --min-api 26 --lib "$SDK/platforms/android-34/android.jar" --output "$TMP/dex" $(find "$TMP/classes" -name '*.class')
python3 - "$TMP/dex/classes.dex" "$(dirname "$0")/../patches" "$ID" "$NAME" "$VER" "$DESC" <<'PY'
import sys, base64, hashlib, json, os
dex_path, out_dir, pid, name, ver, desc = sys.argv[1:7]
out_dir = os.path.abspath(out_dir)
dex = open(dex_path, 'rb').read()
assert dex[:4] == b'dex\n', 'not a dex file'
b64 = base64.b64encode(dex).decode()
wrapped = '\n'.join(b64[i:i+76] for i in range(0, len(b64), 76)) + '\n'
fname = f'patch_{pid}.dex.b64'
open(os.path.join(out_dir, fname), 'w').write(wrapped)
mp = os.path.join(out_dir, 'manifest.json')
m = json.load(open(mp)) if os.path.exists(mp) else {'baseUrl': 'https://raw.githubusercontent.com/2926932909-hue/DroidVirt/main/patches/', 'patches': []}
m['patches'] = [p for p in m.get('patches', []) if p.get('id') != pid]
m['patches'].append({'id': pid, 'name': name, 'version': int(ver), 'type': 'dex', 'file': fname, 'description': desc, 'sha256': hashlib.sha256(dex).hexdigest()})
open(mp, 'w').write(json.dumps(m, ensure_ascii=False, indent=2) + '\n')
print('Built patch:', pid, 'v'+str(ver), '->', fname)
PY
