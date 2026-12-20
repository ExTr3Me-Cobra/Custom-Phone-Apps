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
| 2xLiveActionV1 SPAN (model, downloaded on first use, not in the installer) | AI upscaling, live action | CC BY-NC-SA 4.0: personal, non-commercial use only | https://github.com/jcj83429/upscaling |
| 2x AnimeJaNai HD V3 and SD V1 (models, downloaded on first use, not in the installer) | AI upscaling, anime | CC BY-NC-SA 4.0: personal, non-commercial use only | https://github.com/the-database/mpv-upscale-2x_animejanai |
| spandrel, torchvision (in the GPU pack) | Load and run the upscaler models | MIT / BSD 3-Clause | https://github.com/chaiNNer-org/spandrel |
| whisper.cpp | Whisper subtitles | MIT | https://github.com/ggml-org/whisper.cpp |
| Silero VAD | Finds where speech is, for Whisper | MIT | https://github.com/snakers4/silero-vad |
| uv | Installs the GPU pack on first use | MIT / Apache 2.0 | https://github.com/astral-sh/uv |
| psutil | Reads processor and memory use for the three rings | BSD 3-Clause | https://github.com/giampaolo/psutil |
| GMFSS Fortuna network code (`aitools/fortuna/model`) | Fortuna FPS Booster (Anime) | MIT (GMFlow part: Apache 2.0) | https://github.com/98mxr/GMFSS_Fortuna |
| Mel-Band RoFormer network code (`aitools/roformer`) | Split vocals | MIT | https://github.com/ZFTurbo/Music-Source-Separation-Training |
| pywebview | The app's window | BSD 3-Clause | https://github.com/r0x0r/pywebview |
| NumPy | Compares frames to find repeats and scene cuts | BSD 3-Clause | https://github.com/numpy/numpy |
| Pillow | Thumbnails and the icon | MIT-CMU | https://github.com/python-pillow/Pillow |
| curl_cffi, Send2Trash, Mutagen and other Python packages | Network and file helpers | MIT and similar | https://pypi.org |
| Inno Setup | The installer | Inno Setup licence | https://jrsoftware.org/isinfo.php |

FFmpeg is run as a separate program, unmodified. Its source code is available from the address above.

## Downloaded on first use (not inside the installer)

These are fetched to `%LOCALAPPDATA%\Basilisk 7\packs` the first time the feature that needs them is used,
each checked against a fixed SHA-256.

| Part | For | Licence | Source |
| --- | --- | --- | --- |
| Python 3.11 and PyTorch 2.7.1 (CUDA 11.8 build), einops, rotary-embedding-torch, beartype, librosa | The GPU pack: runs Fortuna and Split vocals | PSF, BSD 3-Clause, MIT, ISC | https://pytorch.org |
| GMFSS Fortuna weights (union) | Fortuna FPS Booster (Anime) | MIT | https://github.com/HolyWu/vs-gmfss_fortuna |
| Mel-Band RoFormer vocals weights (KimberleyJSN) | Split vocals | MIT, as tagged by its publisher | https://huggingface.co/KimberleyJSN/melbandroformer |
| Whisper large-v3 and large-v3-turbo (ggml) | Whisper subtitles | MIT | https://huggingface.co/ggerganov/whisper.cpp |
| whisper.cpp NVIDIA build, with NVIDIA's CUDA runtime libraries | Whisper on an NVIDIA card | MIT; the CUDA libraries under NVIDIA's redistribution terms | https://github.com/ggml-org/whisper.cpp |

Notes on two of these:

* GMFSS Fortuna's own repository uses a "softmax splatting" routine whose licence allows academic use only.
  Basilisk 7 does not use or include that routine: the forward warp in `aitools/fortuna/gmfss.py` was written
  for this app from the published maths.
* The Mel-Band RoFormer weights are published under the MIT licence; what they were trained on isn't documented.
