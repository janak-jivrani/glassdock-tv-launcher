<div align="center">

# GlassDock

### A macOS-style home screen for Android TV and Google TV

A magnifying glass Dock, 80 desktop widgets, Mac-style search, a screen saver, and light and dark mode.<br>
**No ads. No sponsored rows. No tracking. No internet permission. Under 1 MB.**

[![Release](https://img.shields.io/github/v/release/janak-jivrani/glassdock-tv-launcher?label=download&color=0A84FF)](https://github.com/janak-jivrani/glassdock-tv-launcher/releases/latest)
[![Stars](https://img.shields.io/github/stars/janak-jivrani/glassdock-tv-launcher?color=FFD60A)](https://github.com/janak-jivrani/glassdock-tv-launcher/stargazers)
[![Licence: MIT](https://img.shields.io/badge/licence-MIT-30D158)](LICENSE)
![Android 8+](https://img.shields.io/badge/Android%20TV-8%20and%20newer-3DDC84)

**[⬇️ Download the APK](https://github.com/janak-jivrani/glassdock-tv-launcher/releases/latest)** ·
**[✨ Features](#features)** ·
**[📺 Install](#install)** ·
**[💼 Start a project with us](#-development-project-enquiries)**

![GlassDock home screen with Dock and widgets](docs/home.png)

</div>

> ⭐ **If GlassDock makes your TV nicer, please star the repository.** Stars are how other people find it.

> 💼 **Need a custom launcher or a TV app?** [Send a project enquiry](https://github.com/janak-jivrani/glassdock-tv-launcher/issues/new?template=1-project-enquiry.yml).

## Why GlassDock

Most TV home screens are built around adverts and suggestions. GlassDock shows your apps, your wallpaper and the widgets you picked, and nothing else.

| | |
| --- | --- |
| 🚫 **No ads** | No banners, no sponsored rows, no "recommended for you" |
| 🔒 **Private by design** | Without internet permission, the app cannot send anything anywhere |
| 🪶 **Light** | An APK under 1 MB and about 45 MB of memory on its home screen, measured on a TV with 1.8 GB |
| 🏠 **Stays your home screen** | A helper brings you back to GlassDock when the TV's own home screen opens |
| ↩️ **Easy to undo** | It never removes or disables the TV's own home screen |

## Features

### 🖥️ Dock and apps

- **Magnifying Dock.** Icons grow around the one in focus. It holds up to 12 apps, and a dot marks the apps you have opened.
- **All apps** in a grid: press Up.
- **App options.** Hold OK on an app to open it, move it, add it to or remove it from the Dock, see its App info or Play Store page, or uninstall it.
- **HDMI and other inputs** in the Dock.
- **Close apps.** One press closes all on Android 13 and older. Android 14 leaves that to the system, so there each app leads to its Force stop page.

![All apps](docs/apps.png)

### 🔍 Search, as on a Mac

Press **Down** on the Dock. A glass search bar opens, and results appear while you type:

- **Apps**, with the best match first and already chosen. The keyboard's search key opens it.
- **Settings.** Type "sound", "wallpaper" or "sleep" and go straight there.
- **Sums.** Type `12*7` or `200*15%` and read the answer.
- **Play Store.** The last line looks for your words there.

![Search with live results](docs/search.png)

### 🧩 80 widgets, and your own

Put up to 14 on screen, in any mix:

| Group | Examples |
| --- | --- |
| Time | Clock with a sweeping second hand, digital clock, binary clock, time in words |
| Calendar | Month, week number, season, moon phase, next leap year |
| Progress | How much of the day, week, month, year or decade has passed |
| Countdowns | Weekend, New Year, Christmas, full moon |
| TV and network | Memory, storage, Wi-Fi signal, time since restart, Android version |
| Fun | Thought of the day, word of the day, daily dice, star sign |
| World clocks | Cities around the world, one by one or four together |

**Make your own:** a note, a countdown to any day, or a clock for any city.

### 🎨 Looks

- **Liquid glass.** Panels bend and soften the wallpaper behind them on Android 13 and newer. Older versions get frosted panels.
- **Light, dark or automatic.**
- **Ten wallpapers**, each with a light and a dark version, or any picture on the TV.
- **macOS-style alerts, menus and banners**, and a shimmer while icons load.

![Settings in dark mode](docs/settings.png)

### 🌙 Screen saver and sleep timer

- **Screen saver.** A large clock wanders slowly over your dimmed wallpaper.
- **Sleep timer.** Turns the TV off after 15, 30, 60 or 90 minutes. It warns you one minute before, and any button keeps the TV on.

![The screen saver](docs/saver.png)

### 🌍 For everyone

- **English, हिन्दी and ગુજરાતી.** GlassDock follows the TV's language, or the one you choose. The Hindi and Gujarati texts have not been checked by native speakers yet, so corrections are very welcome.
- **Screen readers.** Every item is announced with its name and position, such as "Netflix, 2 of 12".
- **A short guide** on the first start. Settings > Help shows it again.

### ⚙️ The TV's own settings stay within reach

Wi-Fi, picture, sound, Bluetooth, storage, accounts, accessibility, date and time, updates and more. GlassDock lists only the pages your TV has.

## Remote control

| Key | Does |
| --- | --- |
| Left, Right | Move along the Dock |
| Up | Show all apps |
| Down | Search |
| OK | Open |
| Hold OK, or Menu | App options |
| Back | Close a panel |
| Home | Back to GlassDock |

## Install

You need a computer with [ADB](https://developer.android.com/tools/adb) on the same network as the TV.

**First, prepare the TV:**

1. Open **Settings > System > About** and press OK on **Android TV OS build** seven times.
2. In **Settings > System > Developer options**, turn on **Wireless debugging** (or USB debugging).
3. Pair once, with the code and port the TV shows: `adb pair <tv-ip>:<pairing-port>`
4. Connect, with the port from the Wireless debugging page: `adb connect <tv-ip>:<port>`

### Option 1: the ready APK

[Download the latest APK](https://github.com/janak-jivrani/glassdock-tv-launcher/releases/latest), then:

```bash
adb install -r GlassDock.apk
adb shell pm grant app.glassdock android.permission.WRITE_SECURE_SETTINGS
adb shell cmd package set-home-activity app.glassdock/.DockActivity
adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME -n app.glassdock/.DockActivity
```

Then turn on **GlassDock Home button** in the TV's **Settings > Accessibility**. The Home button and the sleep timer need it.

### Option 2: build it yourself

This needs JDK 17 and the Android SDK (platform 34). The script tests, builds, installs and sets everything up, the Home button included:

```bash
git clone https://github.com/janak-jivrani/glassdock-tv-launcher.git
cd glassdock-tv-launcher
scripts/install.sh <tv-ip>:<port>
```

To bring your own wallpaper, add one picture, or a light and a dark one:

```bash
scripts/install.sh <tv-ip>:<port> light.jpg dark.jpg
```

An APK you build yourself has a different signature from the download. Android asks you to uninstall one before installing the other, which resets your Dock and widgets.

**Turn debugging off again when you are done.**

### Remove

```bash
scripts/uninstall.sh <tv-ip>:<port>
```

The TV's own home screen takes over again.

## Permissions and privacy

GlassDock has **no internet permission**, no analytics and no accounts.

| Permission | Why |
| --- | --- |
| Accessibility helper | Answers the Home key, notices when the TV's own home screen opens, and runs the sleep timer. It cannot read the screen. |
| `WRITE_SECURE_SETTINGS` | Optional, granted over ADB. Switches the helper back on if Android drops it, and selects the screen saver. |
| `REQUEST_DELETE_PACKAGES` | Opens Android's own uninstall question. |
| `KILL_BACKGROUND_PROCESSES` | Closes apps on Android 13 and older. |
| `READ_MEDIA_IMAGES` | Asked for only when you choose a picture as wallpaper. |
| `ACCESS_NETWORK_STATE` | Shows the Wi-Fi symbol. |
| `RECEIVE_BOOT_COMPLETED` | Checks the helper after power-on. |

## Questions

<details>
<summary><b>Does it work on my TV?</b></summary>

It is written for Android 8 and newer. So far it has been tested on one TV, a Skyworth Google TV with Android 14. Reports from other TVs and boxes are welcome.
</details>

<details>
<summary><b>The TV's own home screen shows for a moment after power-on.</b></summary>

That is normal. The TV starts its own screen first, and GlassDock takes over as soon as Android lets it.
</details>

<details>
<summary><b>The screen saver never starts by itself.</b></summary>

Choose it in Settings > Screen saver. Then check that **Stay awake** is off in the TV's Developer options: it blocks every screen saver.
</details>

<details>
<summary><b>The sleep timer says it needs the helper.</b></summary>

Turn on **GlassDock Home button** in the TV's Settings > Accessibility. The timer needs Android 9 or newer.
</details>

<details>
<summary><b>Why do some questions not look like macOS?</b></summary>

Android draws its own uninstall and permission questions. An app cannot restyle those.
</details>

## 💼 Development project enquiries

**Do you want something like this for your own product, business or home? We take on development projects.**

| We can help with | For example |
| --- | --- |
| 🎨 **Branded launchers** | GlassDock with your name, colours, wallpapers and chosen apps |
| 🏨 **Screens for business** | Simple home screens for hotels, shops, offices and schools |
| 📺 **Android TV and Google TV apps** | New apps built for the remote control |
| 🧩 **Custom features** | A widget, an integration or a language you need in GlassDock |

<div align="center">

### [📨 Send a project enquiry](https://github.com/janak-jivrani/glassdock-tv-launcher/issues/new?template=1-project-enquiry.yml)

</div>

1. **Fill in the short form.** Issues are public, so leave out contact details, budgets and anything confidential.
2. **We reply in the issue** with questions, and agree on a private way to talk.
3. **We settle the scope together** before any work starts.

## Contributing

- 🐞 **Something does not work?** [Report it](https://github.com/janak-jivrani/glassdock-tv-launcher/issues/new?template=2-bug.yml) with your TV model and Android version.
- 💡 **An idea or a better translation?** [Tell us](https://github.com/janak-jivrani/glassdock-tv-launcher/issues/new?template=3-idea.yml).
- 🔧 **Pull requests** are welcome. Run the tests first.

```bash
./gradlew testReleaseUnitTest assembleRelease
```

| File | Holds |
| --- | --- |
| `DockActivity.java` | The home screen, drawn in one view |
| `Widgets.java` | The widget gallery |
| `Wallpapers.java` | The painted wallpapers |
| `SaverService.java`, `SaverActivity.java`, `Saver.java` | The screen saver |
| `Spotlight.java` | Search |
| `MacAlert.java` | Alerts with text and date fields |
| `HomeService.java` | The Home button helper and the sleep timer |
| `Text.java`, `res/values-*/phrases.xml` | Translations |
| `Logic.java` | Rules without Android classes, covered by unit tests |

**Add a widget:** put its id and name in the list in `Widgets.java` and its two lines in `text()`. The tests then check it over 800 days, and that every language names it.

**Add a language:** copy `res/values-hi/phrases.xml` to `res/values-xx/`, translate the part after each bar, and add the language to `Text.java`.

Your own builds are signed with your debug key. Use a private key before you hand out APKs.

## Licence and credits

[MIT](LICENSE). The Home button approach started from [CleanYourTV](https://github.com/Gathin23/cleanyourtv) by Gathin (MIT). The typeface is [Inter](FONT-LICENSE-INTER.txt) (SIL Open Font License).

GlassDock is an independent project, not affiliated with or endorsed by Apple or Google. macOS is a trademark of Apple Inc. Android TV and Google TV are trademarks of Google LLC. App icons in the screenshots belong to their owners.
