# Viper Vision Finder

Lists what Viper Vision left on a phone, and lets you delete items one at a time. Runs on a
Windows computer with the phone plugged in by USB, because Android doesn't let one app delete
another's data.

1. On the phone: Settings > About phone > Software information, tap **Build number** 7 times, then
   turn on **USB debugging** in Developer options.
2. Plug it in, open PowerShell on the computer, paste this, and tap **Allow** on the phone:

```
irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/gracious-cori-5she6m/viper-vision-finder/find.ps1 | iex
```

It looks for:

* the app, or its hidden data if "keep app data" was chosen when uninstalling (this includes the
  AI models, and blocks installing a build signed with another key), for every user on the phone
* files and folders with Viper Vision in the name, on the phone and its SD card: app folders,
  downloaded APKs, and photos or videos saved from the app (labelled, as they may be the only copies)

It can't look inside Secure Folder's own files. It uses `adb` if installed, otherwise it downloads
Google's Platform Tools to `%LOCALAPPDATA%\ViperVisionFinder`.
