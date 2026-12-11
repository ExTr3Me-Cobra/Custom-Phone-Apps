using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using AudioMirror.Audio;
using AudioMirror.Core;
using AudioMirror.Setup;

namespace AudioMirror.UI;

/// <summary>The Audio Mirror window: + tiles for outputs, sync delay per output, setup.</summary>
internal sealed class MainWindow : Window
{
    private readonly MirrorEngine _engine;
    private readonly AppSettings _settings;
    private readonly TextBlock _status = Theme.Label("Starting…", 13, Theme.SubText);
    private readonly TextBlock _hint = Theme.Label("", 13, Theme.Warn);
    private readonly WrapPanel _tiles = new();
    private readonly Border _setupCard = new();
    private readonly StackPanel _setupBody = new();
    private readonly CheckBox _startup = new() { Content = "Start with Windows", Foreground = Theme.Text, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 18, 0) };
    private readonly Button _resetSync = Theme.Button("Reset sync");
    private readonly TextBlock _footerInfo = Theme.Label("", 12, Theme.SubText);
    private readonly Dictionary<string, OutputTile> _tileById = new(StringComparer.OrdinalIgnoreCase);
    private EngineStatus? _last;
    private bool _setupForced;
    private bool _updatingStartup;
    private List<string>? _order; // null until the tiles have been drawn once

    public MainWindow(MirrorEngine engine, AppSettings settings, Action quit)
    {
        _engine = engine;
        _settings = settings;
        Title = "Audio Mirror";
        Width = 880;
        Height = 640;
        MinWidth = 320;
        MinHeight = 420;
        Background = Theme.Background;
        Foreground = Theme.Text;
        FontFamily = new FontFamily("Segoe UI Variable Text, Segoe UI");
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        try { Icon = System.Windows.Media.Imaging.BitmapFrame.Create(new Uri("pack://application:,,,/icon.ico")); } catch { }

        var title = Theme.Label("Audio Mirror", 26, Theme.Text, FontWeights.SemiBold);
        var header = new StackPanel { Margin = new Thickness(28, 22, 28, 8) };
        header.Children.Add(title);
        header.Children.Add(_status);
        _hint.Margin = new Thickness(0, 6, 0, 0);
        header.Children.Add(_hint);

        _setupCard.Background = Theme.Card;
        _setupCard.BorderBrush = Theme.Accent;
        _setupCard.BorderThickness = new Thickness(1);
        _setupCard.CornerRadius = new CornerRadius(12);
        _setupCard.Padding = new Thickness(18);
        _setupCard.Margin = new Thickness(28, 8, 28, 8);
        _setupCard.Child = _setupBody;
        _setupCard.Visibility = Visibility.Collapsed;

        _tiles.Margin = new Thickness(28, 12, 12, 12);
        var scroll = new ScrollViewer { VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Content = _tiles };

        var deviceBtn = Theme.Button("Audio Mirror device…");
        deviceBtn.Click += (_, _) => { _setupForced = true; _ = BuildSetupAsync(); };
        _resetSync.ToolTip = "Forget the delays saved for this pair or group and start from the automatic guess";
        _resetSync.Click += (_, _) => _engine.ResetDelays();
        var quitBtn = Theme.Button("Quit");
        quitBtn.ToolTip = "Stop mirroring and close Audio Mirror (closing the window keeps it running)";
        quitBtn.Click += (_, _) => quit();

        _startup.Checked += (_, _) => StartupChanged(true);
        _startup.Unchecked += (_, _) => StartupChanged(false);

        var buttons = new StackPanel { Orientation = Orientation.Horizontal };
        buttons.Children.Add(_startup);
        buttons.Children.Add(_resetSync);
        buttons.Children.Add(deviceBtn);
        buttons.Children.Add(quitBtn);
        var footer = new StackPanel { Margin = new Thickness(28, 8, 28, 18) };
        footer.Children.Add(new ScrollViewer { Content = buttons, HorizontalScrollBarVisibility = ScrollBarVisibility.Auto, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled });
        _footerInfo.Margin = new Thickness(0, 10, 0, 0);
        footer.Children.Add(_footerInfo);

        var root = new DockPanel();
        DockPanel.SetDock(header, Dock.Top);
        DockPanel.SetDock(_setupCard, Dock.Top);
        DockPanel.SetDock(footer, Dock.Bottom);
        root.Children.Add(header);
        root.Children.Add(_setupCard);
        root.Children.Add(footer);
        root.Children.Add(scroll);
        Content = root;

        Loaded += async (_, _) =>
        {
            bool exists = await Task.Run(SystemSetup.StartupTaskExists);
            _updatingStartup = true;
            _startup.IsChecked = exists;
            _updatingStartup = false;
        };
        RebuildTiles(Array.Empty<OutputStatus>());
    }

    // ----- Status from the engine -----

    public void ShowStatus(EngineStatus s)
    {
        _last = s;
        int playing = s.Outputs.Count(o => o.State is OutputState.Playing or OutputState.Idle);
        _status.Text = s.State switch
        {
            MirrorState.NeedsSetup => "Setup needed: choose the virtual output that apps will play to.",
            MirrorState.VirtualDeviceMissing => s.Message,
            MirrorState.Error => s.Message,
            _ when s.Outputs.Count == 0 => "Click + to choose the outputs to mirror to.",
            _ when s.Outputs.Count == 1 => $"Playing on 1 output. Add a second one to mirror.",
            _ => $"Mirroring to {playing} of {s.Outputs.Count} outputs." + (string.IsNullOrEmpty(s.Message) ? "" : " " + s.Message),
        };
        _status.Foreground = s.State is MirrorState.Error or MirrorState.VirtualDeviceMissing ? Theme.Bad : Theme.SubText;

        bool needSetup = s.State is MirrorState.NeedsSetup or MirrorState.VirtualDeviceMissing;
        if ((needSetup || _setupForced) && _setupCard.Visibility != Visibility.Visible) _ = BuildSetupAsync();
        if (!needSetup && !_setupForced) _setupCard.Visibility = Visibility.Collapsed;

        RebuildTiles(s.Outputs);
        _resetSync.Visibility = s.Outputs.Count >= 2 ? Visibility.Visible : Visibility.Collapsed;

        _footerInfo.Text = s.Outputs.Count >= 2
            ? "To line them up: play something with a clear beat and raise the delay on the output that sounds early " +
              "(marked ⚡ Fastest) until they match. The setting is saved for this exact pair or group." +
              (s.AddedLatencyMs > 0 ? $"  Audio Mirror itself adds about {s.AddedLatencyMs:0} ms." : "")
            : "Closing this window keeps Audio Mirror running in the tray.";
        _ = CheckDefaultOutputAsync();
    }

    private async Task CheckDefaultOutputAsync()
    {
        string? vid = _settings.VirtualDeviceId;
        if (vid is null || _last?.State != MirrorState.Running) { _hint.Text = ""; return; }
        string? def = await Task.Run(Devices.DefaultOutputId);
        _hint.Text = def is not null && !string.Equals(def, vid, StringComparison.OrdinalIgnoreCase)
            ? $"Tip: pick \"{_settings.VirtualDeviceName}\" in the Windows volume menu (bottom right) so your apps play through Audio Mirror."
            : "";
    }

    private void RebuildTiles(IReadOnlyList<OutputStatus> outputs)
    {
        var ids = outputs.Select(o => o.Id).ToList();
        bool sameOrder = _order is not null && ids.SequenceEqual(_order, StringComparer.OrdinalIgnoreCase);
        if (!sameOrder)
        {
            _tiles.Children.Clear();
            foreach (var id in _tileById.Keys.Except(ids, StringComparer.OrdinalIgnoreCase).ToList()) _tileById.Remove(id);
            foreach (var o in outputs)
            {
                if (!_tileById.TryGetValue(o.Id, out var tile))
                {
                    tile = new OutputTile(o.Id,
                        (id, ms) => _engine.SetDelay(id, ms),
                        (id, v) => _engine.SetVolume(id, v),
                        RemoveOutput);
                    _tileById[o.Id] = tile;
                }
                _tiles.Children.Add(tile);
            }
            // Two big + tiles to start with; after that, one more + for each extra output.
            int plusCount = outputs.Count < 2 ? 2 - outputs.Count : 1;
            for (int i = 0; i < plusCount; i++)
                _tiles.Children.Add(new AddTile(ShowPicker, first: outputs.Count + i == 0));
            _order = ids;
        }

        bool anyFastest = outputs.Any(o => o.IsFastest);
        foreach (var o in outputs) _tileById[o.Id].Update(o, outputs.Count, anyFastest);
    }

    private List<string> CurrentIds() => _last?.Outputs.Select(o => o.Id).ToList() ?? new List<string>(_settings.Outputs);

    private void RemoveOutput(string id)
    {
        var ids = CurrentIds();
        ids.RemoveAll(i => string.Equals(i, id, StringComparison.OrdinalIgnoreCase));
        _engine.SetOutputs(ids);
    }

    // ----- The + picker -----

    private async void ShowPicker(FrameworkElement anchor)
    {
        bool showAll = _settings.ShowAllOutputs;
        var chosen = new HashSet<string>(CurrentIds(), StringComparer.OrdinalIgnoreCase);
        string? vid = _settings.VirtualDeviceId;
        List<EndpointInfo> list;
        try { list = await Task.Run(() => Devices.ListOutputs()); }
        catch (Exception ex) { MessageBox.Show(this, "Could not list the outputs: " + ex.Message, "Audio Mirror"); return; }

        var menu = new ContextMenu { PlacementTarget = anchor, Placement = System.Windows.Controls.Primitives.PlacementMode.Bottom };
        var candidates = list
            .Where(d => !chosen.Contains(d.Id) && !string.Equals(d.Id, vid, StringComparison.OrdinalIgnoreCase))
            .Where(d => showAll || !d.IsHandsFree)
            .OrderBy(d => d.Kind == ConnectionKind.Virtual).ThenBy(d => d.ShortName)
            .ToList();

        if (candidates.Count == 0)
            menu.Items.Add(new MenuItem { Header = "No other outputs found. Connect or pair a device, then try again.", IsEnabled = false });
        foreach (var d in candidates)
        {
            var item = new MenuItem { Header = d.Name, ToolTip = d.Kind.ToString() };
            item.Click += (_, _) =>
            {
                var ids = CurrentIds();
                ids.Add(d.Id);
                _engine.SetOutputs(ids);
            };
            menu.Items.Add(item);
        }
        menu.Items.Add(new Separator());
        var all = new MenuItem
        {
            Header = "Show all outputs (including Bluetooth \"Hands-Free\")",
            IsCheckable = true,
            IsChecked = showAll,
            StaysOpenOnClick = false,
        };
        all.Click += (_, _) =>
        {
            bool v = all.IsChecked;
            _engine.Invoke(() => _settings.ShowAllOutputs = v);
            _settings.ShowAllOutputs = v;
        };
        menu.Items.Add(all);
        menu.IsOpen = true;
    }

    // ----- Setup: which virtual output is "Audio Mirror" -----

    private async Task BuildSetupAsync()
    {
        _setupCard.Visibility = Visibility.Visible;
        _setupBody.Children.Clear();
        _setupBody.Children.Add(Theme.Label("Audio Mirror device", 17, Theme.Text, FontWeights.SemiBold));
        _setupBody.Children.Add(Theme.Label(
            "Apps play to a virtual output, and Audio Mirror copies that sound to your chosen outputs. " +
            "It needs a virtual audio driver for this. The free VB-CABLE driver works (it installs with Secure Boot on). " +
            "Install it, restart if asked, then pick it below. Audio Mirror renames it to \"Audio Mirror\" in the Windows volume menu.",
            13, Theme.SubText));

        List<EndpointInfo> list;
        try { list = await Task.Run(() => Devices.ListOutputs()); }
        catch (Exception ex) { _setupBody.Children.Add(Theme.Label("Could not list outputs: " + ex.Message, 13, Theme.Bad)); return; }

        var virtuals = list.Where(d => d.IsVirtual || d.Name.Contains("CABLE", StringComparison.OrdinalIgnoreCase)).ToList();
        var combo = new ComboBox { Margin = new Thickness(0, 12, 0, 10), MinWidth = 340, HorizontalAlignment = HorizontalAlignment.Left };
        var showAll = new CheckBox { Content = "List every output (not only virtual ones)", Foreground = Theme.SubText, Margin = new Thickness(0, 0, 0, 10) };

        void Fill()
        {
            combo.Items.Clear();
            foreach (var d in (showAll.IsChecked == true ? list : virtuals))
                combo.Items.Add(new ComboBoxItem { Content = d.Name, Tag = d.Id });
            int sel = combo.Items.Cast<ComboBoxItem>().ToList().FindIndex(i => string.Equals((string)i.Tag, _settings.VirtualDeviceId, StringComparison.OrdinalIgnoreCase));
            combo.SelectedIndex = sel >= 0 ? sel : (combo.Items.Count > 0 ? 0 : -1);
        }
        showAll.Checked += (_, _) => Fill();
        showAll.Unchecked += (_, _) => Fill();
        Fill();

        if (virtuals.Count == 0)
            _setupBody.Children.Add(Theme.Label("No virtual output found yet.", 13, Theme.Warn));
        _setupBody.Children.Add(combo);
        _setupBody.Children.Add(showAll);

        var row = new StackPanel { Orientation = Orientation.Horizontal };
        var use = Theme.Button("Use this output", primary: true);
        var get = Theme.Button("Get VB-CABLE (free)");
        var recheck = Theme.Button("Check again");
        var close = Theme.Button("Close");
        row.Children.Add(use);
        row.Children.Add(get);
        row.Children.Add(recheck);
        if (_settings.VirtualDeviceId is not null) row.Children.Add(close);
        _setupBody.Children.Add(row);
        var result = Theme.Label("", 13, Theme.SubText);
        result.Margin = new Thickness(0, 10, 0, 0);
        _setupBody.Children.Add(result);

        get.Click += (_, _) => Process.Start(new ProcessStartInfo("https://vb-audio.com/Cable/") { UseShellExecute = true });
        recheck.Click += (_, _) => _ = BuildSetupAsync();
        close.Click += (_, _) => { _setupForced = false; _setupCard.Visibility = Visibility.Collapsed; };
        use.Click += async (_, _) =>
        {
            if (combo.SelectedItem is not ComboBoxItem item) return;
            string id = (string)item.Tag;
            use.IsEnabled = false;
            result.Text = "Windows will ask for permission once, to rename the output and start Audio Mirror with Windows…";
            _engine.SetVirtualDevice(id);
            _engine.SetOutputs(CurrentIds().Where(i => !string.Equals(i, id, StringComparison.OrdinalIgnoreCase)).ToList());
            bool ok = await Task.Run(() => SystemSetup.RunElevated("--setup", id, _settings.VirtualDeviceName,
                SystemSetup.CurrentUser(), _settings.StartWithWindows ? "startup" : "nostartup"));
            use.IsEnabled = true;
            if (ok)
            {
                result.Text = $"Done. Now pick \"{_settings.VirtualDeviceName}\" in the Windows volume menu, then click + to choose your outputs.";
                _updatingStartup = true;
                _startup.IsChecked = await Task.Run(SystemSetup.StartupTaskExists);
                _updatingStartup = false;
                _setupForced = false;
            }
            else
            {
                result.Text = "Audio Mirror will use this output, but it could not be renamed or set to start with Windows " +
                              "(permission declined). You can rename it yourself in Sound settings, or try again.";
            }
            _engine.Refresh();
        };
    }

    private async void StartupChanged(bool on)
    {
        if (_updatingStartup) return;
        string? vid = _settings.VirtualDeviceId;
        bool ok;
        if (vid is null)
            ok = false;
        else
            ok = await Task.Run(() => SystemSetup.RunElevated("--setup", vid, _settings.VirtualDeviceName,
                SystemSetup.CurrentUser(), on ? "startup" : "nostartup"));
        bool exists = await Task.Run(SystemSetup.StartupTaskExists);
        _updatingStartup = true;
        _startup.IsChecked = exists;
        _updatingStartup = false;
        if (!ok && vid is null)
            MessageBox.Show(this, "Choose the Audio Mirror device first.", "Audio Mirror");
        _engine.Invoke(() => _settings.StartWithWindows = exists);
    }
}
