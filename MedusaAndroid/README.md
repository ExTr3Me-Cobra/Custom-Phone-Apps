# Medusa AI Studio for Android

The phone app for Medusa AI Studio. It shows Medusa from your own PC, full screen; the PC does
all the AI work. It needs Medusa AI Studio 3.8 or newer on the PC.

**How it connects:** through Tailscale, a free private network between your own devices. The app
only ever talks to the one PC it was paired with.

## Set-up (once)

1. On the PC: run `PHONE-ACCESS.bat` from the Medusa folder. It installs Tailscale and signs in.
2. On the phone: install Tailscale from the Play Store and sign in with the same account.
3. On the phone: open this repository's **Releases** page, download **MedusaAIStudio.apk** from
   the newest "Medusa AI Studio for Android" release, and open it to install.
4. On the PC: in Medusa, click the phone button (bottom left), turn on **Phone access**, click
   **Pair a phone**, and scan the code with the app.

## What the app adds

* Pairing by QR code (or a typed 8-digit code). The pairing key is kept in the phone's secure
  hardware storage and is never backed up.
* App lock with your fingerprint or screen lock (on by default).
* Android's Share menu: send text, pictures or PDFs from other apps to Demi.
* Back gesture closes menus and windows; files Demi makes save to Downloads.
* A notification when Demi finishes a reply while you are in another app.

## Build

Every push that touches `MedusaAndroid/` builds the APK on GitHub and publishes it on the
Releases page, always signed with the same key so updates install over the old version.
