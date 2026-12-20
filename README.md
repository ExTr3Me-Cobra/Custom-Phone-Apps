# Basilisk 7

![Basilisk 7](ui/logo.png)

A simple Windows app for downloading videos, built on [yt-dlp](https://github.com/yt-dlp/yt-dlp).

- **Paste a link** and press Download. You can also press Ctrl+V anywhere, drop a link onto the window, or paste several links at once.
- **Quality picker** next to the link box: Best quality, 4K, 1440p, 1080p, 720p, 480p, or **Audio only (MP3)**. If a video isn't available at the size you picked, you get the next size down. Your choice is remembered.
- **Themes**: press the palette button at the top right to pick Midnight, Dark, Forest (green, with petals drifting in the background), Violet or Light. The petals stay still if Windows is set to reduce animations.
- **Progress bar** for each download, with speed and time left. Downloads run one at a time and you can cancel them.
- **Library** of everything you've downloaded, with search. Play a video, or right-click it (or use ⋯) to:
  - **Rename** it. This renames the file too.
  - **Change thumbnail**: pick any picture. It's saved inside the video file (MP4, MKV, MP3, M4A), so Windows Explorer shows it as well.
  - **Move to another folder**, or **Show in folder** to open it in Windows Explorer.
  - **Remove from library**, or **Delete file** (it goes to the Recycle Bin).
- If you move or rename a file outside the app, its card turns grey. Use **Locate…** to point it at the file again.
- **Change** next to "Saving to" picks where new downloads go.
- **Sites yt-dlp doesn't support**: the app opens the page in a hidden, muted browser window and gets the video itself. You just see the progress bar.
  - It starts the video by calling the player directly, so invisible "click-trap" layers over the play button never get a click. Those layers are also switched off. Pop-ups and new tabs are blocked. If the page redirects to another site, the app goes back to the real page and tries again (up to 8 times).
  - If the page loads a real video file or stream, that is downloaded at full speed. Otherwise the video is **recorded as it plays**, which takes as long as the video. When the video buffers, the recording pauses and picks up again, so the file has no frozen stretches.
  - If nothing starts the video, the window appears once and asks you to press play. It hides again as soon as the video plays.
  - Copy-protected (DRM) video is detected and never recorded.
- **Activity log** (the page button at the top right): a detailed log of everything the app does, including errors and crashes. Entries older than 24 hours delete themselves. Press **Export…** to save it all as one zip to send when something goes wrong. The log is stored in `%LOCALAPPDATA%\Basilisk 7\logs`.

Get it from the newest `video-grabber-N` release: download `Basilisk7.zip`, unzip it anywhere, and run `Basilisk 7.exe`. (Up to build 7 the app was called Video Grabber; on first start Basilisk 7 moves its library, settings and log over.) It needs Microsoft Edge WebView2, which Windows 10 and 11 already include.

## How it's put together

| Part | What it is |
|---|---|
| `app.py` | The window (pywebview) and the actions the buttons call |
| `core.py` | Downloading, the library, thumbnails |
| `recorder.py`, `ui/recorder.js` | The hidden browser window for unsupported sites: starting playback, defeating click-traps, recording |
| `applog.py` | The activity log, crash dumps and log export |
| `ui/` | The screen itself: HTML, CSS and JavaScript |
| `yt_dlp/` | The full yt-dlp source (2026.12.12). It's part of this repo so it can be changed here |
| `assets/`, `make_icon.py` | The app icon artwork; the build turns it into `icon.ico` with a separately drawn picture for every size Windows uses |
| `tests/smoke.py` | Checks run on Windows before every build |

The build also bundles `ffmpeg.exe`/`ffprobe.exe` (to merge video and audio and to add thumbnails) and `deno.exe` (which YouTube now needs). They are downloaded during the build, not stored here.

Your library is saved in `%APPDATA%\Basilisk 7\library.json`.

## Updating yt-dlp

Sites change often, so yt-dlp needs updating now and then. Replace the `yt_dlp/` folder with the `yt_dlp/` folder from a newer yt-dlp source release, then push. Any changes made to it here need to be made again.

Changes made here so far:
- Removed the Shahid extractor (a paid, DRM-protected service). Its file holds that site's AWS keys, which GitHub refuses to accept.
- Removed the generated `lazy_extractors.py`, so yt-dlp reads the extractor files directly and edits to them take effect. When updating, delete it again along with `extractor/shahid.py` and the Shahid lines in `extractor/_extractors.py`.

## Licences

- yt-dlp is released under the Unlicense (public domain); see `yt_dlp/LICENSE.txt`.
- FFmpeg is GPL. It is included as separate programs, unchanged, from yt-dlp's FFmpeg builds; its licence ships as `FFMPEG-LICENSE.txt`.
- Deno is MIT licensed.
- pywebview and Pillow are BSD-style licences; Send2Trash is BSD.

Download only what you have the right to. This app doesn't get around DRM or other copy protection.
