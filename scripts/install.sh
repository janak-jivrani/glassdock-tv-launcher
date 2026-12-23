#!/usr/bin/env bash
# Build GlassDock and put it on a TV. Usage: scripts/install.sh <tv-ip:port> [wallpaper.jpg [dark-wallpaper.jpg]]
# Nothing on the TV is removed or disabled: the stock home screen stays installed as a fallback.
set -euo pipefail
TV="${1:?usage: scripts/install.sh <tv-ip:port> [wallpaper.jpg [dark-wallpaper.jpg]]}"
LIGHT="${2:-}"; DARK="${3:-$LIGHT}"
cd "$(dirname "$0")/.."
APK=app/build/outputs/apk/release/app-release.apk
PKG=app.glassdock; HELPER=$PKG/$PKG.HomeService
sh_tv() { adb -s "$TV" shell "$@" </dev/null | tr -d '\r'; }

./gradlew testReleaseUnitTest assembleRelease --console=plain -q
adb connect "$TV" >/dev/null
adb -s "$TV" install -r "$APK"
sh_tv pm grant $PKG android.permission.WRITE_SECURE_SETTINGS || echo "note: the TV refused the self-repair permission"
sh_tv cmd package set-home-activity --user 0 $PKG/.DockActivity || true

# Add our helper to the enabled list and keep any other service that is already there.
OTHERS=$(sh_tv settings get secure enabled_accessibility_services | tr ':' '\n' | awk -v me="$HELPER" '$0 != "" && $0 != "null" && $0 != me' | paste -sd: -)
sh_tv "settings put secure enabled_accessibility_services '${OTHERS:+$OTHERS:}$HELPER'"
sh_tv settings put secure accessibility_enabled 1

DIR=/sdcard/Android/data/$PKG/files
if [ -n "$LIGHT" ]; then
  sh_tv mkdir -p "$DIR"
  adb -s "$TV" push "$LIGHT" "$DIR/wallpaper-light.jpg" >/dev/null
  adb -s "$TV" push "$DARK" "$DIR/wallpaper-dark.jpg" >/dev/null
fi

sh_tv am start -a android.intent.action.MAIN -c android.intent.category.HOME -n $PKG/.DockActivity >/dev/null
sleep 4
sh_tv input keyevent KEYCODE_HOME
sleep 3
TOP=$(sh_tv dumpsys activity activities | awk '/topResumedActivity/ && !seen++')
if [[ "$TOP" == *"$PKG"* ]]; then
  echo "Done: the Home button opens GlassDock."
else
  echo "Installed, but Home still opens another screen. Turn on 'GlassDock Home button' in Settings > Accessibility." >&2
  exit 1
fi
