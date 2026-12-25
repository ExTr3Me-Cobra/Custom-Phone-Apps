# Viper Finder

Finds what Viper Vision left on a phone, lists it, and deletes only what you choose. Useful when a
new Viper Vision won't install because the "package conflicts with an existing package": uninstalling
with "keep app data" ticked keeps the old app's signature too, and that blocks builds signed with
another key.

## Using it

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

## What it finds

Only exact matches for what Viper Vision creates (see `Rules.kt`), never just a similar name:

* the app `com.vipervision.app`, or its hidden data after uninstalling (this includes the AI models),
  for every user on the phone, such as Secure Folder
* its own folders in `Android/data`, `Android/media` and `Android/obb`. If one holds a photo, a video or
  anything else that isn't recognised, it can't be deleted, and neither can the app's
  data, as Android wipes both together. A button moves those files to Pictures first
* downloaded `ViperVision.apk` and `ViperVision-AllInOne.apk` files, and exported settings

Photos and videos are never listed, including those saved from Viper Vision. Each file is checked again
right before it's deleted.

Viper Vision's hidden data also holds its recycle bin and its "Revert to original" copies. Android only
deletes that data as a whole, so the app warns about it first.

It can't see files stored inside Secure Folder, or a renamed download.
