# Cobra Keys

An Android rhythm game (made for Samsung Galaxy / One UI): tiles fall down four lanes in time with
a song and you tap each one as it reaches the line. The songs are yours. Share one from Spotify, or
give the game a music file, and it listens to the song and builds the level itself.

* **Add from Spotify:** in Spotify, tap **Share** on a song, album or playlist and pick
  **Cobra Keys** in Android's share menu (under "More" if it isn't in the first row; after the
  first use Android tends to suggest it at the top). Or copy the link and use **Add from Spotify**
  in the game. Each song arrives with its title, artist and cover.
* **Add music file:** any MP3, M4A, FLAC, OGG or WAV on the phone. You can also share a music file
  to Cobra Keys from My Files.
* **Three levels per song:** Easy, Normal and Hard. Easy follows the main beats, Hard catches the
  quick notes too and doubles up tiles on the biggest hits.
* **Hold tiles:** long notes become tall tiles; keep your finger down until they end.
* **Five hearts:** a missed tile or a tap on an empty lane costs one, and the music dips for a
  moment. Practice mode (Settings) turns hearts off.
* **Stars and best scores** are kept per song, level and part.

## Whole songs: the PC helper

Spotify does not let any other app have a song's full audio. So the game comes with a helper for
your Windows PC, **Cobra Keys Forge**. When you add a Spotify song while the PC is on and the phone
is on the same Wi-Fi:

1. the phone tells the PC the song's title, artist and length;
2. the PC finds the closest match on YouTube (it prefers the record itself over videos, live
   versions, covers and remixes, and checks the length matches), and downloads its sound;
3. the phone fetches the song and builds its levels.

The helper can also split a song into drums, bass, vocals, guitar, piano and other instruments
(with Demucs, on an NVIDIA graphics card if there is one) so levels can follow one instrument.
**That is switched off for now** (`SPLIT` in `data/Forge.kt`): every level follows the whole song.

**Install it on the PC** (also how you update it; safe to run again). Open PowerShell and paste:

```
irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/cobra-keys-app/pc/install.ps1 | iex
```

It sets up its own Python with PyTorch, Demucs, yt-dlp, ffmpeg and Deno in
`%LOCALAPPDATA%\Cobra Keys Forge`, the same versions Basilisk 7's GPU pack uses, so with Basilisk 7
installed most of the big download is already on the PC. Windows asks once for permission to let
phones on your home network reach it. When it finishes, the helper's window opens showing this PC's
6-digit code.

**On the phone:** Settings (the cog) > PC helper > **Find my PC**, then type the code.

Good to know:

* The helper is its own small program. It lives as a green snake icon next to the clock (click the
  small arrow there to see the hidden icons). Click the icon, or **Cobra Keys Forge** in the Start
  menu, to open its window: the code, the song library, and what it is working on. Closing the
  window only hides it. Hover over the icon to see how things stand; it turns orange when the song
  library is not connected and shows a yellow dot while it fetches songs.
* It is always running: it starts when you sign in to Windows, and if it is ever closed Windows
  starts it again within two minutes. Right-click the icon for **Restart helper**.
* On a PC where the window or the icon cannot be shown, the same information is on a page in the
  browser instead (http://localhost:47707).
* Away from home or with the PC off, a Spotify song arrives as Spotify's 30 second clip instead
  (played three times, a little faster each time). Open it later at home and tap
  **Get the full song from my PC**.
* Only phones on your home network that know the code can use it. It cannot be reached from the
  internet. It talks to YouTube, to Spotify (to read a shared link) and to GitHub (the song library
  below), and nothing else.
* **The web game's song library.** The web version of the game keeps its songs in a private GitHub
  repository, so they are the same on every device, at home or away. A phone leaves a link there;
  the helper looks every few seconds, fetches the song and puts it in the library. For that the
  helper needs a GitHub token: in its window, paste one into the **Song library** box and press Save
  (a fine-grained token for that one repository, with "Contents: Read and write"). The window shows
  whether the library is connected. Without a token everything else works as before.
* It keeps yt-dlp up to date by itself every few days, because YouTube changes often. If downloads
  stop working, run the install line again.
* YouTube only. Deezer's streams are copy-protected, and this doesn't get around copy protection.
* Download only what you have the right to.

Without the PC helper everything still works: Spotify songs are 30 second clips, and music files
are whole songs.

## Install on your phone

1. On your phone, open this repository on GitHub, tap **Releases** and open the newest one named
   **Cobra Keys**.
2. Tap **CobraKeys.apk** to download it, then open the downloaded file.
3. If the phone says installing unknown apps is blocked, tap **Settings** in that message and
   allow your browser (or My Files) to install apps. If Samsung's **Auto Blocker** stops it, turn
   it off in Settings > Security and privacy > Auto Blocker, install, then turn it back on.
4. Open **Cobra Keys** and add a song.

No permissions are asked for. The game uses the internet only to fetch from Spotify and to talk
to your own PC.

## Good to know

* **Bluetooth earbuds delay the sound.** If tiles reach the line before you hear the note, open
  Settings (the cog) and move **Sound timing** to the right until it feels right.
* **Tile speed** in Settings changes how fast tiles fall, not the song.
* You can tap a tile a little early or late; closer to the line scores more (Perfect, Great, Good).
* The back gesture pauses the game.
* How the levels are made: the game measures where new sounds start in the song (drum hits, sung and
  played notes), finds the tempo, keeps the strongest ones the chosen level has room for, and puts
  lower sounds to the left and higher ones to the right. "Drums & bass" keeps the sounds that hit
  every pitch at once or sit very low; "Melody & vocals" keeps the ones with a clear pitch. It is
  sound analysis, not a downloaded AI model, so it works offline and takes a second or two per song.
  It separates parts well when they are distinct and less well in a dense mix.

## How it's built

GitHub Actions (`.github/workflows/build-apk.yml`) builds the APK on every push to this branch and
attaches it to a new release. The code is in `app/src/main/java/com/cobrakeys/app/`:
`level/` makes the levels, `game/` is the game itself, `data/` holds the song list, the Spotify and
file import and the PC helper's client, `ui/` is the song list screen.

The PC helper is in `pc/`: `forge.py` (the program), `install.ps1` (the installer). On every change
to it, the **PC helper check** workflow installs it on a Windows machine with the real installer,
splits a test tune with the real Demucs model, and plays the phone's part against it.

`./gradlew test` checks the level maker and the rules, and draws the game screen to
`app/build/screens/` so it can be looked at without a phone.

### How tiles stay in time with the music

The level's times are counts of the song's samples, taken when the level maker listened to the
file. During a play the game decodes the same file the same way (`game/Sound.kt`), counts the
samples it hands to the phone's sound output, and asks the phone how many have come out of the
speaker; that count is the game's clock. Both sides count the same samples, so the level and the
music cannot slide apart over a song. Silence is played before the song, so the clock is locked
before the first note. If the game's own player can't play a file, the phone's ordinary music
player takes over (the timing report says which was used).

The level maker follows a song that changes speed, and only moves a tile onto a beat line where
the sounds around it prove the line is right; elsewhere a tile stays where its sound was heard.

## The web player (for an iPhone)

`docs/` holds a one-page web version of the game. It plays the same levels by the same rules (taps, holds,
slides, the x2 multiplier, each song's colours). It has no songs of its own: in the Android app, a song's
sheet has "Share song (for the web player)", which makes one `.cobrakeys` file holding that song's levels
and its sound. Send the file to the other phone, open the web player there and choose "Add a song". Songs
stay in that browser's own storage; nothing is uploaded.

To put the page online: repo Settings, Pages, "Deploy from a branch", this branch, folder `/docs`.
On the iPhone, open the page in Safari, then Share, "Add to Home Screen", so it opens full screen like an app.
