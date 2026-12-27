# Notification Doctor

Finds out why notifications arrive late or all at once. It records when every notification
reaches the phone and when its sender says it was sent, alongside everything the phone was doing
at the time, then says what held them.

## What it records

* **Every notification:** the app, when it reached the phone, and the send time the app gave
  (chat apps give each message's own time). It never stores what a notification says, and never
  hides, changes or dismisses one.
* **The phone's state:** Doze (deep and light idle), screen, charging, power saving, airplane mode.
* **The network:** Wi-Fi / mobile / VPN, whether the internet actually works, signal, and whether
  Android is cutting the app off from the network.
* **Google's push server:** every 10 minutes it checks the server all notifications come through
  can be reached (can be switched off).

## What it tells you

After a **flood** (4 or more notifications within a few seconds) it looks back over the time they
were waiting and gives a verdict with its evidence, for example:

* held while the phone was in Doze, let through when it woke
* held because the phone had no working internet, or the push server couldn't be reached
* let through the moment the network reconnected (the old connection had died)
* only one app was late (that app's own service)
* not held at all: just sent, or old notifications shown again

**Overall** shows the pattern across 30 days: how many were late, on Wi-Fi versus mobile, idle
versus awake, and which apps.

No app can see the push connection itself, so every verdict is worked out from timing.

## Setup

1. Install `NotificationDoctor.apk` from Releases (→ *Notification Doctor*).
2. In the app: Notification access (if greyed out: App info → ⋮ → Allow restricted settings),
   unrestricted battery, allow notifications.
3. Optional: Usage access, to see which apps Android has marked as little used.
4. Optional **deep mode**, set up once on the phone itself (no computer, no other app):
   1. Turn on Developer options (Settings → About phone → Software information → tap *Build
      number* 7 times), connect to Wi-Fi and turn on **Wireless debugging**.
   2. In Notification Doctor tap **Start pairing**.
   3. In Developer options tap the words *Wireless debugging*, then *Pair device with pairing
      code*, and leave that box open.
   4. Pull down the notifications and type the 6-digit code into *Enter the pairing code*.

   The app pairs with the phone's own Wireless debugging, gives itself deep mode for good, and
   Wireless debugging can then be turned off again.

   Deep mode saves Android's own reports on Doze and the push connection after each flood. It
   also adds **Test: switch Doze off**: leave Doze off for a day or two, and if the floods stop,
   Doze is what holds the notifications. The app switches Wireless debugging on for a moment by
   itself to do this (Wi-Fi must be connected). Doze comes back on when the phone restarts.

Leave it running for a day or two. After a flood, open it and read the verdict, or tap
**Share report** to send everything as one text file.

## Good to know

* It holds nothing awake, on purpose, so it doesn't change what it's measuring. The one thing that
  could is the 10-minute server check: if the floods stop while it's on, switch it off and see if
  they come back.
* The record is kept for 90 days, on the phone only. The report includes, for every flood, each
  notification in it and the full timeline from 10 minutes before the wait began until 2 minutes
  after.

The big switch at the top of the app turns Notification Doctor off completely: no recording, no
checks, no notification in the shade. What was already recorded is kept.
