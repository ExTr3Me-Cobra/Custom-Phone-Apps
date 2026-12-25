# Viper Finder

Finds what Viper Vision left on a phone, lists it, and deletes only what you choose. Useful when a
new Viper Vision won't install because the "package conflicts with an existing package": uninstalling
with "keep app data" ticked keeps the old app's signature too, and that blocks builds signed with
another key.

## On the phone (`android/`)

Install **ViperFinder.apk** from the Releases page (`viper-finder-N`). No computer is needed.

* **Android 8 to 10**: allow the storage permission, and that's it. App data is deleted through
  Android's own uninstall screen.
* **Android 11 and newer** (with Wi-Fi): Android hides other apps' folders there, so the app connects
  to the phone's own Wireless debugging. It walks you through pairing once: turn on Wireless
  debugging, open "Pair device with pairing code", and type the code into the app's notification.

Build: `cd android && sh gradlew assembleRelease`. The connection is made by
[Kadb](https://github.com/flyfishxu/Kadb) (Apache-2.0).
[spake2-java](https://github.com/Flyfish233/spake2-java) (GPL-3.0, license next to its source) is
included as source because it's only published on JitPack.

## From a Windows computer (`find.ps1`)

The same list over USB. Turn on USB debugging, plug the phone in, and paste this in
PowerShell:

```
irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/gracious-cori-5she6m/viper-vision-finder/find.ps1 | iex
```

## What it finds

* the app, or its hidden data after uninstalling (this includes the AI models), for every user on the
  phone, such as Secure Folder
* files and folders with Viper Vision in the name, on the phone and its SD card: app folders,
  downloaded APKs, and photos or videos saved from the app (labelled, as they may be the only copies)

It can't see files stored inside Secure Folder.
