using System;
using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using AudioMirror.Audio;
using AudioMirror.Core;

namespace AudioMirror.UI;

/// <summary>
/// "Audio Mirror.exe --screenshots folder": draws the window in a few typical states to PNG files
/// (no window is shown). The build uses it so the layout can be checked without a PC.
/// </summary>
internal static class Screenshots
{
    private const int W = 880, H = 640;

    public static int Run(string folder)
    {
        Directory.CreateDirectory(folder);
        // Inside the real app WPF sets this up; here it is needed so background work returns to the UI thread.
        System.Threading.SynchronizationContext.SetSynchronizationContext(new DispatcherSynchronizationContext());
        var settings = new AppSettings { VirtualDeviceId = "virtual" };
        var engine = new MirrorEngine(settings, () => { }); // never started: no audio is touched
        var window = new MainWindow(engine, settings, () => { });

        Save(window, Path.Combine(folder, "1-first-start.png"));

        window.ShowStatus(new EngineStatus(MirrorState.Running, "", Array.Empty<OutputStatus>(), 0, false, null));
        Save(window, Path.Combine(folder, "2-no-outputs.png"));

        var one = new OutputStatus("a", "WH-1000XM4", ConnectionKind.Bluetooth, OutputState.Playing, null, 0, 0, false, 190, 0, -12, 1);
        window.ShowStatus(new EngineStatus(MirrorState.Running, "", new[] { one }, 22, false, null));
        Save(window, Path.Combine(folder, "3-one-output.png"));

        var a = one with { DelayMs = 0, AppliedDelayMs = 0 };
        var b = new OutputStatus("b", "Galaxy Buds2 Pro", ConnectionKind.Bluetooth, OutputState.Playing, null, 48, 48, true, 150, 0, 31, 0.8);
        window.ShowStatus(new EngineStatus(MirrorState.Running, "", new[] { a, b }, 22, true, "b"));
        Save(window, Path.Combine(folder, "4-two-outputs.png"));

        var c = new OutputStatus("c", "JBL Tune 510BT", ConnectionKind.Bluetooth, OutputState.Waiting, null, 20, 20, false, 190, 0, 0, 1);
        window.ShowStatus(new EngineStatus(MirrorState.Running, "", new[] { a, b, c }, 22, true, "b"));
        Save(window, Path.Combine(folder, "5-three-one-disconnected.png"));

        window.ShowStatus(new EngineStatus(MirrorState.NeedsSetup, "", Array.Empty<OutputStatus>(), 0, false, null));
        Pump(TimeSpan.FromSeconds(3)); // the setup box lists devices in the background
        Save(window, Path.Combine(folder, "6-setup.png"));
        return 0;
    }

    private static void Pump(TimeSpan time)
    {
        var frame = new DispatcherFrame();
        var timer = new DispatcherTimer { Interval = time };
        timer.Tick += (_, _) => { timer.Stop(); frame.Continue = false; };
        timer.Start();
        Dispatcher.PushFrame(frame);
    }

    private static void Save(Window window, string path)
    {
        Pump(TimeSpan.FromMilliseconds(200));
        var root = (FrameworkElement)window.Content;
        root.Measure(new Size(W, H));
        root.Arrange(new Rect(0, 0, W, H));
        root.UpdateLayout();

        var visual = new DrawingVisual();
        using (var dc = visual.RenderOpen())
        {
            dc.DrawRectangle(Theme.Background, null, new Rect(0, 0, W, H));
            dc.DrawRectangle(new VisualBrush(root) { Stretch = Stretch.None, AlignmentX = AlignmentX.Left, AlignmentY = AlignmentY.Top }, null, new Rect(0, 0, W, H));
        }
        var bmp = new RenderTargetBitmap(W, H, 96, 96, PixelFormats.Pbgra32);
        bmp.Render(visual);
        var enc = new PngBitmapEncoder();
        enc.Frames.Add(BitmapFrame.Create(bmp));
        using var f = File.Create(path);
        enc.Save(f);
    }
}
