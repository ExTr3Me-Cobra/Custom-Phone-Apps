# What Basilisk 7 is built from

Basilisk 7 bundles these free, open-source projects. Each keeps its own licence; the licence texts are in
this folder or beside the files they cover.

| Part | What it does here | Licence | Source |
| --- | --- | --- | --- |
| yt-dlp | Reads video pages and downloads from them | Unlicense | https://github.com/yt-dlp/yt-dlp |
| FFmpeg (ffmpeg, ffprobe) | Joins, converts and tags video and audio | GPL v3 (see `bin/FFMPEG-LICENSE.txt`) | https://github.com/yt-dlp/FFmpeg-Builds |
| Deno | Runs the small scripts some sites need | MIT | https://github.com/denoland/deno |
| RIFE (model 4.25) | The FPS Booster: draws the in-between frames | MIT | https://github.com/hzwer/Practical-RIFE |
| rife-ncnn-vulkan | Runs RIFE on the graphics card | MIT | https://github.com/TNTwise/rife-ncnn-vulkan |
| rife-ncnn-vulkan-python | Lets the app hand frames to RIFE directly | MIT | https://github.com/TNTwise/rife-ncnn-vulkan-python |
| ncnn | The neural-network engine underneath | BSD 3-Clause | https://github.com/Tencent/ncnn |
| Vulkan loader | Talks to the graphics driver | Apache 2.0 | https://github.com/KhronosGroup/Vulkan-Loader |
| pywebview | The app's window | BSD 3-Clause | https://github.com/r0x0r/pywebview |
| NumPy | Compares frames to find repeats and scene cuts | BSD 3-Clause | https://github.com/numpy/numpy |
| Pillow | Thumbnails and the icon | MIT-CMU | https://github.com/python-pillow/Pillow |
| curl_cffi, Send2Trash, Mutagen and other Python packages | Network and file helpers | MIT and similar | https://pypi.org |
| Inno Setup | The installer | Inno Setup licence | https://jrsoftware.org/isinfo.php |

FFmpeg is run as a separate program, unmodified. Its source code is available from the address above.
