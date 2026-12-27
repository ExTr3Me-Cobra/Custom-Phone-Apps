# Ram Constrictor

An Android app (made for Samsung Galaxy / One UI) that shows what is using your phone's memory,
now and over the last 30 days, and can clear apps out of it.

* **Live:** RAM in use, updated every second, and every app in RAM, biggest first. Tap an app to
  see each of its processes, **Soft clear** it (frees its RAM, keeps its notifications),
  **Force stop** it (keeps it out of RAM until you open it, no notifications), or set either one
  to happen automatically.
* **History:** total RAM over the last hour up to 30 days, and which apps used the most in that
  period. Tap an app for its own chart. Total RAM is saved every minute, per-app RAM every 5.
* **Auto kill:** pick apps and a time each. Once a picked app has not been on screen for that
  long, it is soft cleared or force stopped, your choice per app. A soft cleared app that a
  notification wakes up is cleared again (less and less often if it keeps coming back by itself).
  Apps on screen are never touched, and by default neither are apps playing music, in a call or
  navigating.
* **Freeze:** switches an app off completely until you unfreeze it (Auto kill tab). Nothing can
  start a frozen app. System apps can't be frozen. If Ram Constrictor is uninstalled while it is
  connected, its helper unfreezes everything within about 6 minutes; otherwise re-enable the apps
  in Settings > Apps (filter: Disabled).
* **Safe system preset** (Auto kill tab): offers an auto setting for the system apps on a
  hand-checked list (`SystemPreset.kt`); all other system apps stay protected, as does anything
  the phone is relying on right now (default apps, keyboard, active services, wallpaper). You
  choose Skip, Soft, Force or Freeze per app, and "Remove preset" takes it all back.
* **System apps:** a switch at the bottom of Setup shows them one by one, or as one protected
  entry that can't be changed.
* **Widget:** a circle that fills with the share of RAM in use (green, amber from 70%, red from
  85%). Tapping it opens the app.

## Install on your phone

1. On your phone, open this repository on GitHub, tap **Releases** and open the newest one named
   **Ram Constrictor**.
2. Tap **RamConstrictor.apk** to download it, then open the downloaded file.
3. If the phone says installing unknown apps is blocked, tap **Settings** in that message and
   allow your browser (or My Files) to install apps. If Samsung's **Auto Blocker** stops it, turn
   it off in Settings > Security and privacy > Auto Blocker, install, then turn it back on.
4. Open **Ram Constrictor**. It opens on the **Setup** tab; follow the steps there.

## The one-time setup, and why

Android does not let an ordinary app see other apps' memory or force stop them, whatever you
allow in Settings. A computer connected for debugging can do both, so the app connects to the
phone's own **Wireless debugging** the way a computer would:

1. Turn on **Wireless debugging** in Developer options (needs Wi-Fi). Tick "Always allow on this
   network".
2. In the app tap **Start pairing**, then in Wireless debugging tap **Pair device with pairing
   code**. Type the 6-digit code into the Ram Constrictor notification (the code disappears if you
   leave that Settings screen, which is why it is typed into a notification).
3. The app connects and starts a small background helper. From then on it works without Wi-Fi.

After a phone restart the helper is gone. The app turns Wireless debugging back on and reconnects
by itself the first time the phone is on a Wi-Fi network where you ticked "Always allow". Until
then only total RAM is recorded and force stop is unavailable. No pairing is needed again.

**The notification:** Android makes every always-running app show one. Setup step 4 opens the
switch that hides it; the monitor keeps running.

## Good to know

* Per-app numbers are "PSS", the fairest count of what an app really costs: memory shared with
  other apps is divided between them. This is the same number Android's own developer tools show.
* A force stopped app gets no notifications or background updates until you open it again.
* Turning off USB debugging or Developer options stops the helper until you reconnect.
* The helper only listens inside the phone and only obeys this app (it checks a secret that only
  the app knows).

## How it's built

GitHub Actions (`.github/workflows/build-apk.yml`) builds the APK on every push and attaches it to
a new release. The code is in `app/src/main/java/com/rammonitor/app/`:

| File | What it does |
|---|---|
| `adb/` | Pairing and connecting to the phone's wireless debugging |
| `daemon/Daemon.kt` | The background helper that runs with debugging rights |
| `Shell.kt` | Sends commands to the helper, restarts it when needed |
| `data/Mem.kt` | Reads total and per-app memory |
| `data/Db.kt` | The 30-day history |
| `AutoKill.kt` | Auto kill rules |
| `MonitorService.kt` | Always-running monitor |
| `widget/RamWidget.kt` | The circle widget |
| `ui/` | The four screens |

The icon is `art/ram_constrictor.png`; `art/ram_constrictor_transparent.png` is the same with a clear background, which the app uses.
