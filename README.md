# Basilisk 7

![Basilisk 7](ui/logo.png)

A simple Windows app for downloading videos, built on [yt-dlp](https://github.com/yt-dlp/yt-dlp).

- **Paste a link** and press Download. You can also press Ctrl+V anywhere, drop a link onto the window, or paste several links at once.
- **The picker**: every link first opens a small box listing each size and frame rate the site has for that video (4K 60 fps, 1080p 30 fps, …, or **Audio only (MP3)**), with its rough file size. The best one is already ticked, so pressing Enter just downloads it. One size at a time; the arrow keys move the tick.
  - **Subtitles**: tick the languages you want. They're added to the file as tracks you switch on and off in your player, not burned into the picture.
  - **One video per link.** A playlist or channel link is refused; a link to a video inside a playlist downloads just that video.
- **RIFE FPS Booster** (a tick box in the picker): turns 24, 25 or 30 fps video into smooth 60 fps by drawing the in-between frames on your graphics card. It can be ticked with any choice that isn't 60 fps already.
- **Fortuna FPS Booster (Anime)**: the same job with GMFSS Fortuna, which keeps line art cleaner than RIFE and is slower. One booster at a time. It runs in the GPU pack (below) on an NVIDIA card; if it can't run, RIFE does the job and the card says so.
- **Anime** (a tick box at the top of the picker): swaps in the models made for anime, AnimeJaNai HD V3 for upscaling and Fortuna for the FPS booster. Unticked, it's 2xLiveActionV1 and RIFE.
- **AI-upscaled sizes**: above the sizes a site offers, the picker lists bigger ones (1080p, 1440p, 4K) with the model's name in brackets, like `4K (2xLiveActionV1)`. The best size the site has is downloaded and every frame is redrawn bigger on your graphics card. The model doubles the picture (twice over when once isn't enough) and the result is fitted to the size picked. With a booster ticked, the in-between frames are drawn first at the original size and then everything is upscaled, in one pass. Slow: expect a few frames a second at 4K.
- **Whisper subtitles**: writes subtitles from what is said, for videos whose site has none. *Same language* writes it down; *In English* translates it (Japanese speech, English subtitles). They go into the file as a track you can switch on and off.
- **Split vocals (RoFormer)**: also saves `name (vocals).mp3` and `name (instrumental).mp3` beside the download.
- **One-time downloads**: the models for upscaling, Fortuna, Whisper and Split vocals aren't in the installer. When any are missing, the app opens with a popup offering to download them all in one go. Skip it, and the first job that needs one starts with a "one-time download" step instead (the picker says how big). The GPU pack (its own Python with PyTorch, about 3 GB to download) serves upscaling, Fortuna and Split vocals. Everything lands in `%LOCALAPPDATA%\Basilisk 7\packs` and stays there through updates; delete that folder to get the space back.
- **Three rings, top right**: how much of the PC's processor, memory and graphics card Basilisk 7 and its helpers are using right now.
  - It finds repeated frames (animation is usually drawn "on twos") and fills those gaps too, and it never blends across a scene cut.
  - A download is replaced by its smooth version. A screen recording is kept, and the smooth version is saved beside it with "(60fps)" in its name.
  - It needs a graphics card with Vulkan (any NVIDIA, AMD or Intel card from the last several years). Frames go straight from memory to the card and back, so no frame pictures are written to disk. If anything goes wrong, the original video is kept as it was and the card on screen says why.
- **Themes**: press the palette button at the top right to pick Midnight, Dark, Forest (green, with petals drifting in the background), Violet or Light. The petals stay still if Windows is set to reduce animations.
- **Progress**: every download is a short list of steps (download, join, boost, finish…). Its card shows which step it's on, a bar for that step filled from real measurements (bytes received, frames done), and one sentence saying exactly what is happening. Downloads run one at a time and you can cancel them.
- **Clean files**: each file gets its title, uploader, date, description and cover picture written into it, and the marks that download and conversion tools leave behind are removed. Picture and sound are never re-encoded for this. File names are left as the site titled them.
- **Library** of everything you've downloaded, with search. Play a video, or right-click it (or use ⋯) to:
  - **Rename** it. This renames the file too.
  - **Change thumbnail**: pick any picture. It's saved inside the video file (MP4, MKV, MP3, M4A), so Windows Explorer shows it as well.
  - **Move to another folder**, or **Show in folder** to open it in Windows Explorer.
  - **Remove from library**, or **Delete file** (it goes to the Recycle Bin).
- If you move or rename a file outside the app, its card turns grey. Use **Locate…** to point it at the file again.
- **Change** next to "Saving to" picks where new downloads go.
- **Sites yt-dlp doesn't support**: the picker says "Not Basilisk 7 compatible. Screen cap fallback". The app then opens the page in a hidden, muted browser window and gets the video itself. You just see the progress bar.
  - It starts the video by calling the player directly, so invisible "click-trap" layers over the play button never get a click. Those layers are also switched off. Pop-ups and new tabs are blocked. If the page redirects to another site, the app goes back to the real page and tries again (up to 8 times).
  - If the page loads a real video file or stream, that is downloaded at full speed. Otherwise the video is **recorded as it plays**, at the player's own frame rate, which takes as long as the video. Afterwards the app measures the real frame rate, and if the FPS Booster was ticked and the video is under 50 fps, it's boosted. Subtitles the page hands over are saved into the file as well. When the video buffers, the recording pauses and picks up again, so the file has no frozen stretches.
  - If nothing starts the video, the window appears once and asks you to press play. It hides again as soon as the video plays.
  - Copy-protected (DRM) video is detected and never recorded.
- **Activity log** (the page button at the top right): a detailed log of everything the app does, including errors and crashes. Entries older than 24 hours delete themselves. Press **Export…** to save it all as one zip to send when something goes wrong. The log is stored in `%LOCALAPPDATA%\Basilisk 7\logs`.

## Installing

Get `Basilisk7-Setup.exe` from the newest `video-grabber-N` release and run it. It installs to `C:\Program Files\Basilisk 7`, adds a Start menu shortcut (and a desktop one if you tick it), and can be removed from Windows' "Installed apps" like anything else. Running a newer installer updates the app in place; your library and settings are kept.

It needs Microsoft Edge WebView2, which Windows 10 and 11 already include. (Up to build 7 the app was called Video Grabber; on first start Basilisk 7 moves its library, settings and log over.)

**Antivirus.** The app isn't signed with a paid code-signing certificate, so an antivirus may ask about it the first time. The program carries full version details, isn't packed or compressed in any unusual way, and lives in one fixed folder. If your antivirus keeps scanning it, add this folder as an exception:

```
C:\Program Files\Basilisk 7\
```

## How it's put together

| Part | What it is |
|---|---|
| `app.py` | The window (pywebview) and the actions the buttons call |
| `core.py` | Looking at a link for the picker, downloading, progress, tags, the library, thumbnails |
| `packs.py` | The one-time downloads: the GPU pack and the model files, with resume and checksum checks |
| `whisper.py` | Whisper subtitles through whisper.cpp |
| `usage.py` | The numbers behind the three rings |
| `aitools/` | Scripts that run inside the GPU pack: the Fortuna engine and the vocal splitter, with the network code they use |
| `boost.py` | The boosters and the upscaler: reads frames, skips repeats and cuts, has RIFE draw the new ones, writes the 60 fps file. Runs as a separate helper process so a graphics-driver crash can't take the app down |
| `recorder.py`, `ui/recorder.js` | The hidden browser window for unsupported sites: starting playback, defeating click-traps, recording |
| `applog.py` | The activity log, crash dumps and log export |
| `ui/` | The screen itself: HTML, CSS and JavaScript |
| `yt_dlp/` | The full yt-dlp source (2026.12.12). It's part of this repo so it can be changed here |
| `assets/`, `make_icon.py` | The app icon artwork; the build turns it into `icon.ico` with a separately drawn picture for every size Windows uses |
| `installer.iss`, `make_version.py` | The installer (Inno Setup) and the version details Windows shows for the program |
| `tests/smoke.py` | Checks run on Windows before every build |

The build also bundles `ffmpeg.exe`/`ffprobe.exe` (to merge video and audio and to add thumbnails) and `deno.exe` (which YouTube now needs). The FPS Booster's engine, its RIFE 4.25 model and a Vulkan loader are bundled too. All of these are downloaded during the build (the Booster's files are checked against known checksums), not stored here.

After building, the workflow installs the app on the build machine, runs the installed program's self-test (a real download, clean tags, and the FPS Booster with the real RIFE engine), installs over the top to prove updating works, and uninstalls it. Only then is the installer published. A commit message containing `[no release]` builds and tests without publishing.

Your library is saved in `%APPDATA%\Basilisk 7\library.json`.

## Updating yt-dlp

Sites change often, so yt-dlp needs updating now and then. Replace the `yt_dlp/` folder with the `yt_dlp/` folder from a newer yt-dlp source release, then push. Any changes made to it here need to be made again.

Changes made here so far:
- Removed the Shahid extractor (a paid, DRM-protected service). Its file holds that site's AWS keys, which GitHub refuses to accept.
- Removed the generated `lazy_extractors.py`, so yt-dlp reads the extractor files directly and edits to them take effect. When updating, delete it again along with `extractor/shahid.py` and the Shahid lines in `extractor/_extractors.py`.

## Licences

`THIRD-PARTY.md` lists everything the app bundles, with each licence and source. In short:

- yt-dlp is released under the Unlicense (public domain); see `yt_dlp/LICENSE.txt`.
- FFmpeg is GPL. It is included as separate programs, unchanged, from BtbN's FFmpeg builds (the 8.0 release branch); its licence ships as `FFMPEG-LICENSE.txt`.
- RIFE, rife-ncnn-vulkan and its Python binding are MIT; ncnn is BSD 3-Clause; the Vulkan loader is Apache 2.0.
- Deno is MIT licensed. pywebview, NumPy and Pillow are BSD-style licences; Send2Trash is BSD.

Download only what you have the right to. This app doesn't get around DRM or other copy protection.
