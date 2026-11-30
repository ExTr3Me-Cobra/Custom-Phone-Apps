using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using AudioMirror.Audio;
using AudioMirror.Core;

namespace AudioMirror;

/// <summary>
/// "Audio Mirror.exe --selftest [file]": checks the audio code against this PC's devices without
/// showing a window, and writes a report. Used by the build and for troubleshooting.
/// </summary>
internal static class SelfTest
{
    public static int Run(string reportPath)
    {
        var sb = new StringBuilder();
        void Log(string s) => sb.AppendLine(s);
        Log($"Audio Mirror self-test, {DateTime.Now:u}, Windows {Environment.OSVersion.Version}");

        var t = new Thread(() =>
        {
            try
            {
                var all = Devices.ListOutputs(includeDisconnected: true);
                Log($"Outputs found: {all.Count}");
                foreach (var d in all)
                    Log($"  - {d.Name} | kind {d.Kind} | form factor {d.FormFactor} | active {d.IsActive} | hands-free {d.IsHandsFree}");

                var target = all.FirstOrDefault(d => d.IsActive && d.IsVirtual) ?? all.FirstOrDefault(d => d.IsActive);
                if (target is null)
                {
                    Log("No active output to test streams with (normal on a build server).");
                    return;
                }
                Log($"Testing streams on: {target.Name}");

                using var cap = new MirrorCapture(target.Id);
                cap.Start(2);
                Log($"  Loopback capture OK: {cap.Format}, period {cap.PeriodFrames} frames, low-latency period {cap.LowLatencyPeriod}");

                using var r = new OutputRenderer(target.Id, cap.Timing!, cap.Format!.Channels);
                r.Start(_ => { });
                Log($"  Output stream OK: {r.Format}, Windows latency {r.WindowsLatencyMs:F1} ms, low-latency period {r.LowLatencyPeriod}");
                cap.SetTargets(new[] { r.Pipeline! });
                Thread.Sleep(1500);
                Log($"  After 1.5 s: playing {r.Pipeline!.Playing}, dropouts {r.Pipeline.Underruns}, added delay {r.Pipeline.BaseLatencyMs:F1} ms");
                Log("  (Feeding an output from its own loopback is only a test; the app never does this.)");
            }
            catch (Exception ex)
            {
                Log("Error: " + ex);
            }
        });
        t.SetApartmentState(ApartmentState.MTA);
        t.Start();
        if (!t.Join(20_000)) Log("Timed out.");

        try { File.WriteAllText(reportPath, sb.ToString()); } catch { }
        Console.Out.Write(sb.ToString());
        return 0;
    }
}
