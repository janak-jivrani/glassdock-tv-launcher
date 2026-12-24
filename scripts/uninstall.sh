#!/usr/bin/env bash
# Remove GlassDock and hand Home back to the TV's own launcher. Usage: scripts/uninstall.sh <tv-ip:port>
set -euo pipefail
TV="${1:?usage: scripts/uninstall.sh <tv-ip:port>}"
adb connect "$TV" >/dev/null
# A removed screen saver would leave the TV without any: clear the choice, which selects the TV's own.
case "$(adb -s "$TV" shell settings get secure screensaver_components </dev/null)" in
  app.glassdock.tv/*) adb -s "$TV" shell settings delete secure screensaver_components >/dev/null </dev/null ;;
esac
adb -s "$TV" uninstall app.glassdock.tv
