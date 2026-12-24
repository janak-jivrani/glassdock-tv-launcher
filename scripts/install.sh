#!/usr/bin/env bash
# Build GlassDock and put it on a TV. Usage: scripts/install.sh <tv-ip:port> [wallpaper.jpg [dark-wallpaper.jpg]]
# Nothing on the TV is removed or disabled: the stock home screen stays installed as a fallback.
set -euo pipefail
TV="${1:?usage: scripts/install.sh <tv-ip:port> [wallpaper.jpg [dark-wallpaper.jpg]]}"
LIGHT="${2:-}"; DARK="${3:-$LIGHT}"
cd "$(dirname "$0")/.."
APK=app/build/outputs/apk/release/app-release.apk
PKG=app.glassdock.tv; HOME_SCREEN=$PKG/app.glassdock.DockActivity
sh_tv() { adb -s "$TV" shell "$@" </dev/null | tr -d '\r'; }

./gradlew testReleaseUnitTest assembleRelease --console=plain -q
adb connect "$TV" >/dev/null
adb -s "$TV" install -r "$APK"
sh_tv cmd package set-home-activity --user 0 $HOME_SCREEN || true

DIR=/sdcard/Android/data/$PKG/files
if [ -n "$LIGHT" ]; then
  sh_tv mkdir -p "$DIR"
  adb -s "$TV" push "$LIGHT" "$DIR/wallpaper-light.jpg" >/dev/null
  adb -s "$TV" push "$DARK" "$DIR/wallpaper-dark.jpg" >/dev/null
fi

sh_tv am start -a android.intent.action.MAIN -c android.intent.category.HOME -n $HOME_SCREEN >/dev/null
sleep 4
sh_tv input keyevent KEYCODE_HOME
sleep 3
TOP=$(sh_tv dumpsys activity activities | awk '/topResumedActivity/ && !seen++')
if [[ "$TOP" == *"$PKG"* ]]; then
  echo "Done: the Home button opens GlassDock."
else
  echo "Installed, but Home still opens another screen. Choose GlassDock in its Settings > General > Use as home screen, if the TV allows it." >&2
  exit 1
fi
