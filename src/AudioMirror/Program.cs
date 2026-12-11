using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using AudioMirror.Setup;

namespace AudioMirror;

public static class Program
{
    public static string DataFolder => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Audio Mirror");

    public static string SettingsPath => Path.Combine(DataFolder, "settings.json");

    [STAThread]
    public static int Main(string[] args)
    {
        if (args.Length >= 4 && args[0] == "--setup")
            return SystemSetup.RunElevatedSetup(args);

        if (args.Length >= 1 && args[0] == "--selftest")
            return SelfTest.Run(args.Length > 1 ? args[1] : Path.Combine(AppContext.BaseDirectory, "selftest.txt"));

        if (args.Length >= 2 && args[0] == "--screenshots")
        {
            _ = new System.Windows.Application { ShutdownMode = System.Windows.ShutdownMode.OnExplicitShutdown };
            return UI.Screenshots.Run(args[1]);
        }

        using var instance = SingleInstance.TryAcquire();
        if (instance is null)
        {
            SingleInstance.SignalRunningInstance();
            return 0;
        }

        // Audio threads also use "Pro Audio" scheduling; this keeps the rest of the app responsive too.
        try { Process.GetCurrentProcess().PriorityClass = ProcessPriorityClass.AboveNormal; } catch { }

        bool background = args.Contains("--background");
        var app = new App(instance, startHidden: background);
        return app.Run();
    }
}
