# Cobra Keys

An Android rhythm game (made for Samsung Galaxy / One UI): tiles fall down four lanes in time with
a song and you tap each one as it reaches the line. The songs are yours. Share one from Spotify, or
give the game a music file, and it listens to the song and builds the level itself.

* **Add from Spotify:** in Spotify, tap **Share** on a song, album or playlist and pick
  **Cobra Keys** (or copy the link and use **Add from Spotify** in the game). Each song arrives with
  its title, artist and cover.
* **Add music file:** any MP3, M4A, FLAC, OGG or WAV on the phone. You can also share a music file
  to Cobra Keys from My Files.
* **Three levels per song:** Easy, Normal and Hard. Easy follows the main beats, Hard catches the
  quick notes too and doubles up tiles on the biggest hits.
* **Tiles follow:** Everything, Drums & bass, or Melody & vocals. Each gives a different level for
  the same song.
* **Hold tiles:** long notes become tall tiles; keep your finger down until they end.
* **Five hearts:** a missed tile or a tap on an empty lane costs one, and the music dips for a
  moment. Practice mode (Settings) turns hearts off.
* **Stars and best scores** are kept per song, level and part.

## What you get from Spotify (please read)

Spotify does not let any other app have a song's full audio. What its public pages do hand out is a
**30 second clip** of each song, so that is what a Spotify song plays in Cobra Keys. To make a round
longer, the game plays the clip three times, a little faster each time (switch off in Settings).

To play a **whole song**, open it in the list and tap **Use a music file of the full song**, or add
the file directly with **Add music file**.

A few songs have no clip on Spotify. They show "Needs a music file".

This part reads Spotify's public player page, which Spotify can rearrange whenever it likes. If
adding from Spotify stops working, that is the likely reason.

## Install on your phone

1. On your phone, open this repository on GitHub, tap **Releases** and open the newest one named
   **Cobra Keys**.
2. Tap **CobraKeys.apk** to download it, then open the downloaded file.
3. If the phone says installing unknown apps is blocked, tap **Settings** in that message and
   allow your browser (or My Files) to install apps. If Samsung's **Auto Blocker** stops it, turn
   it off in Settings > Security and privacy > Auto Blocker, install, then turn it back on.
4. Open **Cobra Keys** and add a song.

No permissions are asked for. The game uses the internet only to fetch from Spotify.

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
`level/` makes the levels, `game/` is the game itself, `data/` holds the song list and the Spotify
and file import, `ui/` is the song list screen.

`./gradlew test` checks the level maker and the rules, and draws the game screen to
`app/build/screens/` so it can be looked at without a phone.
