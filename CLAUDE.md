# Working notes for Claude

Audio Mirror: a Windows tray app (C# / .NET 8, WPF) that plays the sound sent to a virtual output
("Audio Mirror") on several outputs at once, lined up. Built by CI on every push to
`claude/audio-mirror-app`, published as release `audio-mirror-N` with `AudioMirror.zip`.

## Layout
- `src/AudioMirror.Core`: platform-free audio logic (ring buffer, resampler, drift controller,
  output pipeline, saved offsets, settings). Unit-tested on Linux: `dotnet test tests/AudioMirror.Core.Tests`.
- `src/AudioMirror`: Windows app. `Audio/` = WASAPI interop, capture, output streams, engine.
  `Setup/` = startup task, single instance. `UI/` = window built in code (no XAML).
- The Windows app also builds on Linux (`EnableWindowsTargeting`), but can only run on Windows.

## Decisions (from the owner)
- Offsets are saved per exact pair, and per exact group of 3+ (`OffsetBook`, key = sorted ids).
- The app marks the fastest device (most delay) and only ever delays; the slowest gets 0.
- No automatic sync button (no microphone measuring).
- Lowest latency is top priority. Outputs that drop out leave the others untouched; they
  reconnect automatically.
- Virtual output: VB-CABLE, renamed to "Audio Mirror" by the app. The VirtualDrivers
  (SYSVAD-based) driver was rejected: signed only by SignPath, not Microsoft (will not load with
  Secure Boot on), and its code saves all played audio to C:\Windows\System32\DriverData.

## Rules
- No AI model IDs anywhere in the repo. No pull requests unless asked.
- Real-device testing is done by the owner; CI runs the unit tests plus a best-effort
  self-test (`Audio Mirror.exe --selftest file`) on the build machine.
