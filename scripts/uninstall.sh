#!/usr/bin/env bash
# Remove GlassDock and hand Home back to the TV's own launcher. Usage: scripts/uninstall.sh <tv-ip:port>
set -euo pipefail
TV="${1:?usage: scripts/uninstall.sh <tv-ip:port>}"
HELPER=app.glassdock/app.glassdock.HomeService
adb connect "$TV" >/dev/null
OTHERS=$(adb -s "$TV" shell settings get secure enabled_accessibility_services </dev/null | tr -d '\r' | tr ':' '\n' | awk -v me="$HELPER" '$0 != "" && $0 != "null" && $0 != me' | paste -sd: -)
if [ -n "$OTHERS" ]; then adb -s "$TV" shell "settings put secure enabled_accessibility_services '$OTHERS'"
else adb -s "$TV" shell settings delete secure enabled_accessibility_services; fi
# A removed screen saver would leave the TV without any: clear the choice, which selects the TV's own.
case "$(adb -s "$TV" shell settings get secure screensaver_components </dev/null)" in
  app.glassdock/*) adb -s "$TV" shell settings delete secure screensaver_components >/dev/null </dev/null ;;
esac
adb -s "$TV" uninstall app.glassdock
