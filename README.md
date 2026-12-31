# iPhone Utilities for Android

See and control an iPhone from an Android phone, over Wi-Fi. No root, and nothing to install on the iPhone. Part of the
G2806 app family; the Windows version is [iPhone-Utilities-WinUI](https://github.com/Gabrieli2806/iPhone-Utilities-WinUI).

## What it does

- **See and control**: the iPhone's screen, live, with touch, keyboard and clipboard. Save a picture or record a video.
- **Files**: bring photos and downloads; bring, send and delete the documents of the apps that share them.
- **Apps**: what each takes; open, install and uninstall.
- **Utilities**: battery, storage, a live log and crash reports.

## What it needs

- Android 8 or later, on the same Wi-Fi as the iPhone.
- An iPhone with iOS 27 or later, unlocked, with Developer Mode on.
- The pairing file of a computer that the iPhone already trusts, and "Use it without the cable" turned on once from the
  Windows app. The app says how to add it. That file opens the iPhone: keep it to yourself.

While the live screen is open, apps on the iPhone cannot use the camera.

## Build

JDK 17 or later, the Android SDK (API 37) and Python 3.12.

```powershell
.\gradlew.bat :shared:test
.\gradlew.bat :app:assembleDebug
```

## Licence

GPL-3.0 (`LICENSE`): it includes [pymobiledevice3](https://github.com/doronz88/pymobiledevice3). Python runs in the app with
[Chaquopy](https://chaquo.com/chaquopy/) (MIT). The rest is in `THIRD-PARTY-NOTICES.md`. Not made or endorsed by Apple. iPhone and iOS are trademarks of their owners.
