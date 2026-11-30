# Audio Mirror (Windows)

Plays the same sound on two or more outputs at once, for example two pairs of Bluetooth headphones, lined up with
each other. It runs in the tray, starts when you sign in, and shows up as **Audio Mirror** in the Windows volume menu.

**Download:** Releases → newest `audio-mirror-N` → `AudioMirror.zip`. Unzip, run `Audio Mirror.exe`, and follow
`Read me.txt` (setup takes about two minutes and needs the free VB-CABLE driver).

## How it works

```
apps ──► "Audio Mirror" (virtual output) ──► loopback capture ──┬─► output 1 (+ its delay)
                                                                 ├─► output 2 (+ its delay)
                                                                 └─► output 3 … (the + tile adds more)
```

* **Delay per pair and per group.** The output that plays earliest is marked **⚡ Fastest** and gets the delay; the
  slowest one never gets any, so nothing waits longer than it has to. The delays are saved separately for every
  exact pair and every exact group of outputs.
* **Stays lined up.** Every device's clock runs slightly fast or slow, which would make two headsets drift apart by
  about 3 ms per minute. Audio Mirror adjusts each output's playback speed by a few parts per million (inaudible)
  to cancel that out, so one setting holds for the whole session. In the simulated tests the delay holds steady to within 0.01 ms
  over four minutes with clocks 120 ppm fast and 90 ppm slow.
* **Low latency.** Event-driven WASAPI streams, the smallest buffers the devices allow, "Pro Audio" thread priority,
  and a silent helper stream that runs the virtual output at its smallest engine period. Audio Mirror itself adds
  about 20–30 ms; the Bluetooth headsets themselves add much more (often 100–250 ms).
* **Dropouts.** If a headset disconnects (for example a dead battery), the others carry on without a skip. When it
  comes back, Windows tells the app and it starts that output again within about a second, using the saved delay.

## Building

* CI (`.github/workflows/build-audio-mirror.yml`) runs the tests, builds a single self-contained exe and publishes it.
* Locally: .NET 8 SDK, then `dotnet test tests/AudioMirror.Core.Tests` and
  `dotnet publish src/AudioMirror -c Release -r win-x64 --self-contained -p:PublishSingleFile=true`.
* `Audio Mirror.exe --selftest report.txt` lists the PC's outputs and test-opens the audio streams without showing a
  window (useful for troubleshooting).
