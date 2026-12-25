#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export MACOSX_DEPLOYMENT_TARGET=13.0
build="$PWD/.build"
app="$build/MacCon.app/Contents"
if [[ ! -x "$build/env/bin/python" ]]; then
    "${PYTHON:-python3}" -m venv "$build/env"
fi
"$build/env/bin/python" -m pip install 'pyinstaller==6.22.3'
clang -fobjc-arc -O2 -framework AppKit display_controls.m -o "$build/MacConControls"
"$build/env/bin/pyinstaller" --noconfirm --onedir --name MacConServer \
    --specpath "$build" --workpath "$build/work" --distpath "$build/dist" \
    --add-data "$PWD/media_volume.js:." --add-binary "$build/MacConControls:." "$PWD/maccon.py"
rm -rf "$app"
mkdir -p "$app/MacOS" "$app/Resources"
cp -R "$build/dist/MacConServer" "$app/Resources/"
cp Info.plist "$app/"
# Some Command Line Tools upgrades leave two definitions of SwiftBridging.
include="$(xcode-select -p)/usr/include/swift"
flags=(-target "$(uname -m)-apple-macosx13.0")
if grep -qs '^module SwiftBridging' "$include/module.modulemap" &&
   grep -qs '^module SwiftBridging' "$include/bridging.modulemap"; then
    touch "$build/empty.modulemap"
    cat > "$build/swift.yaml" <<EOF
{"version":0,"roots":[{"type":"file","name":"$include/module.modulemap","external-contents":"$build/empty.modulemap"}]}
EOF
    flags+=(-vfsoverlay "$build/swift.yaml")
fi
swiftc "${flags[@]}" -O MacCon.swift -o "$app/MacOS/MacCon"
swiftc "${flags[@]}" Icon.swift -o "$build/Icon"
"$build/Icon" "$build/MacCon.iconset"
iconutil -c icns "$build/MacCon.iconset" -o "$app/Resources/MacCon.icns"
codesign --force --sign - "$build/MacCon.app"
codesign --verify --deep --strict "$build/MacCon.app"
echo "$build/MacCon.app"
