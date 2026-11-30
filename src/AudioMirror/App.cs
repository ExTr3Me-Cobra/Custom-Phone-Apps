using System;
using System.IO;
using System.Linq;
using System.Windows;
using AudioMirror.Audio;
using AudioMirror.Core;
using AudioMirror.Setup;
using AudioMirror.UI;
using Forms = System.Windows.Forms;

namespace AudioMirror;

/// <summary>The WPF application: tray icon, main window and the audio engine.</summary>
public sealed class App : Application
{
    private readonly SingleInstance _instance;
    private readonly bool _startHidden;
    private readonly AppSettings _settings;
    private readonly bool _firstRun;
    private MirrorEngine? _engine;
    private MainWindow? _window;
    private Forms.NotifyIcon? _tray;
    private bool _quitting;

    public App(SingleInstance instance, bool startHidden)
    {
        _instance = instance;
        _startHidden = startHidden;
        _firstRun = !File.Exists(Program.SettingsPath);
        _settings = AppSettings.Load(Program.SettingsPath);
        ShutdownMode = ShutdownMode.OnExplicitShutdown;
    }

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        var settingsLock = new object();
        _engine = new MirrorEngine(_settings, () =>
        {
            lock (settingsLock) _settings.Save(Program.SettingsPath);
        });

        // When started at sign-in (with administrator rights), put the name back in case Windows
        // or the driver reset it at boot.
        if (SystemSetup.IsElevated() && _settings.VirtualDeviceId is { } vid)
            _engine.Invoke(() => Devices.Rename(vid, _settings.VirtualDeviceName, out _));

        _window = new MainWindow(_engine, _settings, () => Quit());
        _window.Closing += (_, args) =>
        {
            if (_quitting) return;
            args.Cancel = true; // closing the window keeps Audio Mirror running in the tray
            _window.Hide();
        };

        _engine.StatusChanged += s => Dispatcher.BeginInvoke(() =>
        {
            _window.ShowStatus(s);
            if (_tray is not null) _tray.Text = TrayText(s);
        });

        CreateTray();
        _instance.Listen(ShowWindow);
        _engine.Start();

        if (!_startHidden || _firstRun) ShowWindow();
    }

    private static string TrayText(EngineStatus s)
    {
        string t = s.State switch
        {
            MirrorState.Running => $"Audio Mirror: {s.Outputs.Count(o => o.State is OutputState.Playing or OutputState.Idle)} of {s.Outputs.Count} outputs playing",
            MirrorState.NeedsSetup => "Audio Mirror: needs setup",
            _ => "Audio Mirror: " + s.Message,
        };
        return t.Length > 63 ? t[..63] : t; // Windows limit for tray tooltips
    }

    private void CreateTray()
    {
        System.Drawing.Icon icon;
        try
        {
            var res = GetResourceStream(new Uri("pack://application:,,,/icon.ico"));
            icon = res is null ? System.Drawing.SystemIcons.Application : new System.Drawing.Icon(res.Stream);
        }
        catch (Exception) { icon = System.Drawing.SystemIcons.Application; }

        var menu = new Forms.ContextMenuStrip();
        menu.Items.Add("Open Audio Mirror", null, (_, _) => ShowWindow());
        menu.Items.Add(new Forms.ToolStripSeparator());
        menu.Items.Add("Quit (stops mirroring)", null, (_, _) => Quit());

        _tray = new Forms.NotifyIcon
        {
            Icon = icon,
            Text = "Audio Mirror",
            Visible = true,
            ContextMenuStrip = menu,
        };
        _tray.MouseClick += (_, e) => { if (e.Button == Forms.MouseButtons.Left) ShowWindow(); };
    }

    private void ShowWindow()
    {
        if (_window is null) return;
        _window.Show();
        if (_window.WindowState == WindowState.Minimized) _window.WindowState = WindowState.Normal;
        _window.Activate();
        _window.Topmost = true;
        _window.Topmost = false;
        _window.Focus();
    }

    private void Quit()
    {
        _quitting = true;
        if (_tray is not null) { _tray.Visible = false; _tray.Dispose(); }
        _engine?.Dispose();
        _window?.Close();
        Shutdown();
    }
}
