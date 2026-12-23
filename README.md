# GlassDock: a macOS-style launcher for Android TV and Google TV

**An ad-free Android TV launcher with a magnifying glass Dock, desktop widgets, and light and dark mode.**
No sponsored rows, no tracking, no internet permission. Under 1 MB.

![GlassDock home screen with Dock and widgets](docs/home.png)

If GlassDock makes your TV nicer, please **star the repository**. Stars are how other people find it.

## Features

- **Dock**: icons grow around the focused one. Up to 12 apps, reorder with the remote.
- **Liquid glass**: panels bend and soften the wallpaper behind them (Android 13 or newer; plain frosted panels on older versions).
- **80 widgets**: clocks, calendar, progress rings, countdowns, moon phase, memory, network and more. Up to 14 on screen.
- **Your own widgets**: notes, countdowns to any day, a clock for any city.
- **Wallpapers**: ten built in, each with a light and a dark version, or any picture on the TV.
- **Light, dark or automatic** appearance.
- **All apps** in a grid: press Up.
- **App options**: open, move, App info, Play Store page, uninstall. Hold OK on an app.
- **System pages**: Wi-Fi, picture, sound, storage, accounts, accessibility, updates. Only the pages your TV has are listed.
- **HDMI inputs** in the Dock.
- **The Home button stays yours**: a helper sends the TV's own home screen back to GlassDock, also after an update.

![All apps](docs/apps.png)

## Install

You need a computer with [ADB](https://developer.android.com/tools/adb), JDK 17 and the Android SDK (platform 34).

1. On the TV, open **Settings > System > About** and press OK on **Android TV OS build** seven times.
2. In **Settings > System > Developer options**, turn on **Wireless debugging** (or USB debugging).
3. Pair once, with the code and port the TV shows: `adb pair <tv-ip>:<pairing-port>`
4. Build, test and install, with the port from the Wireless debugging page:

```bash
git clone https://github.com/janak-jivrani/glassdock-tv-launcher.git
cd glassdock-tv-launcher
scripts/install.sh <tv-ip>:<port>
```

To use your own wallpaper, add one picture, or a light and a dark one:

```bash
scripts/install.sh <tv-ip>:<port> light.jpg dark.jpg
```

Turn debugging off again when you are done.

### Remove

```bash
scripts/uninstall.sh <tv-ip>:<port>
```

The TV's own home screen takes over again. GlassDock never removes or disables it.

## Remote control

| Key | Does |
| --- | --- |
| Left, Right | Move along the Dock |
| Up | Show all apps |
| OK | Open |
| Hold OK, or Menu | App options |
| Back | Close a panel |
| Home | Back to GlassDock |

## Permissions and privacy

GlassDock has **no internet permission**, so it cannot send anything anywhere.

| Permission | Why |
| --- | --- |
| Accessibility helper | Answers the Home key and notices when the TV's own home screen opens. It cannot read the screen. |
| `WRITE_SECURE_SETTINGS` | Optional, granted by the install script. Switches the helper back on if Android drops it. |
| `REQUEST_DELETE_PACKAGES` | Opens Android's own uninstall question. |
| `READ_MEDIA_IMAGES` | Asked for only when you choose a picture as wallpaper. |
| `ACCESS_NETWORK_STATE` | Shows the Wi-Fi symbol. |
| `RECEIVE_BOOT_COMPLETED` | Checks the helper after power-on. |

## Good to know

- Tested on one TV: a Skyworth Google TV with Android 14. It is written for Android 8 and newer; reports from other TVs are welcome.
- Right after power-on, the TV's own home screen may show for a moment before GlassDock takes over.
- Android draws its own uninstall and permission questions. An app cannot restyle those.

## Development

```bash
./gradlew testReleaseUnitTest assembleRelease
```

| File | Holds |
| --- | --- |
| `DockActivity.java` | The home screen, drawn in one view |
| `Widgets.java` | The widget gallery |
| `Wallpapers.java` | The painted wallpapers |
| `MacAlert.java` | Alerts with text and date fields |
| `HomeService.java` | The Home button helper |
| `Logic.java` | Rules without Android classes, covered by unit tests |

To add a text widget, add its id and name to the list in `Widgets.java` and its two lines to `text()`. The tests then check it over 800 days.

Release builds are signed with your own debug key. Use a private key before you hand out APKs.

## Contributing and development enquiries

- **Bugs and ideas**: open an issue. For a bug, add the TV model and Android version.
- **Pull requests** are welcome. Run the tests first.
- **Custom launchers, TV apps or other development work**: open an issue titled "Enquiry", without private details, and we will arrange how to talk.

## Licence and credits

[MIT](LICENSE). The Home button approach started from [CleanYourTV](https://github.com/Gathin23/cleanyourtv) by Gathin (MIT). The typeface is [Inter](FONT-LICENSE-INTER.txt) (SIL Open Font License).

GlassDock is an independent project, not affiliated with or endorsed by Apple or Google. macOS is a trademark of Apple Inc. Android TV and Google TV are trademarks of Google LLC. App icons in the screenshots belong to their owners.
