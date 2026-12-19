# Video Grabber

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

Get it from the newest `video-grabber-N` release: download `VideoGrabber.zip`, unzip it anywhere, and run `Video Grabber.exe`. It needs Microsoft Edge WebView2, which Windows 10 and 11 already include.

## How it's put together

| Part | What it is |
|---|---|
| `app.py` | The window (pywebview) and the actions the buttons call |
| `core.py` | Downloading, the library, thumbnails |
| `ui/` | The screen itself: HTML, CSS and JavaScript |
| `yt_dlp/` | The full yt-dlp source (2026.12.12). It's part of this repo so it can be changed here |
| `tests/smoke.py` | Checks run on Windows before every build |

The build also bundles `ffmpeg.exe`/`ffprobe.exe` (to merge video and audio and to add thumbnails) and `deno.exe` (which YouTube now needs). They are downloaded during the build, not stored here.

Your library is saved in `%APPDATA%\Video Grabber\library.json`.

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
