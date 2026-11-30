using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Media;
using AudioMirror.Audio;
using AudioMirror.Core;

namespace AudioMirror.UI;

/// <summary>One chosen output: name, status, sync delay and volume.</summary>
internal sealed class OutputTile : Border
{
    private readonly TextBlock _kind = Theme.Label("", 11, Theme.SubText);
    private readonly TextBlock _name = Theme.Label("", 16, Theme.Text, FontWeights.SemiBold);
    private readonly TextBlock _state = Theme.Label("", 12);
    private readonly TextBlock _badge = Theme.Label("", 12, Theme.Fast, FontWeights.SemiBold);
    private readonly StackPanel _syncPanel = new();
    private readonly Slider _delay = new() { Minimum = 0, Maximum = 1000, SmallChange = 1, LargeChange = 10, IsSnapToTickEnabled = true, TickFrequency = 1 };
    private readonly TextBlock _delayValue = Theme.Label("0 ms", 13, Theme.Text, FontWeights.SemiBold);
    private readonly Slider _volume = new() { Minimum = 0, Maximum = 100, SmallChange = 1, LargeChange = 10 };
    private readonly TextBlock _volumeValue = Theme.Label("100 %", 12, Theme.SubText);
    private bool _updating;

    public OutputTile(string id, Action<string, double> setDelay, Action<string, double> setVolume, Action<string> remove)
    {
        Id = id;
        Width = 250;
        Margin = new Thickness(0, 0, 16, 16);
        Padding = new Thickness(16);
        CornerRadius = new CornerRadius(14);
        Background = Theme.Card;
        BorderBrush = Theme.Border;
        BorderThickness = new Thickness(1);

        var removeBtn = new Button
        {
            Content = "✕",
            ToolTip = "Remove this output",
            Background = Brushes.Transparent,
            BorderThickness = new Thickness(0),
            Foreground = Theme.SubText,
            FontSize = 14,
            Cursor = System.Windows.Input.Cursors.Hand,
            HorizontalAlignment = HorizontalAlignment.Right,
            Padding = new Thickness(4, 0, 4, 0),
        };
        removeBtn.Click += (_, _) => remove(Id);

        var top = new DockPanel();
        DockPanel.SetDock(removeBtn, Dock.Right);
        top.Children.Add(removeBtn);
        top.Children.Add(_kind);

        // Sync delay, adjustable by 1 ms with the buttons or arrow keys.
        var minus = SmallButton("−", "1 ms less");
        var plus = SmallButton("+", "1 ms more");
        minus.Click += (_, _) => _delay.Value = Math.Max(0, _delay.Value - 1);
        plus.Click += (_, _) => _delay.Value = Math.Min(_delay.Maximum, _delay.Value + 1);
        var delayRow = new DockPanel { Margin = new Thickness(0, 2, 0, 0) };
        DockPanel.SetDock(minus, Dock.Left);
        DockPanel.SetDock(plus, Dock.Right);
        delayRow.Children.Add(minus);
        delayRow.Children.Add(plus);
        _delayValue.HorizontalAlignment = HorizontalAlignment.Center;
        _delayValue.VerticalAlignment = VerticalAlignment.Center;
        delayRow.Children.Add(_delayValue);

        _syncPanel.Margin = new Thickness(0, 14, 0, 0);
        _syncPanel.Children.Add(Theme.Label("Sync delay", 12, Theme.SubText));
        _syncPanel.Children.Add(_delay);
        _syncPanel.Children.Add(delayRow);

        _delay.ValueChanged += (_, e) =>
        {
            _delayValue.Text = $"{e.NewValue:0} ms";
            if (!_updating) setDelay(Id, e.NewValue);
        };
        _volume.ValueChanged += (_, e) =>
        {
            _volumeValue.Text = $"{e.NewValue:0} %";
            if (!_updating) setVolume(Id, e.NewValue / 100.0);
        };

        var volHeader = new DockPanel { Margin = new Thickness(0, 14, 0, 0) };
        DockPanel.SetDock(_volumeValue, Dock.Right);
        volHeader.Children.Add(_volumeValue);
        volHeader.Children.Add(Theme.Label("Volume", 12, Theme.SubText));

        _name.Margin = new Thickness(0, 6, 0, 4);
        _badge.Margin = new Thickness(0, 8, 0, 0);

        var stack = new StackPanel();
        stack.Children.Add(top);
        stack.Children.Add(_name);
        stack.Children.Add(_state);
        stack.Children.Add(_badge);
        stack.Children.Add(_syncPanel);
        stack.Children.Add(volHeader);
        stack.Children.Add(_volume);
        Child = stack;
    }

    public string Id { get; }

    private static Button SmallButton(string text, string tip) => new()
    {
        Content = text,
        ToolTip = tip,
        Width = 30,
        Height = 26,
        FontSize = 15,
        Foreground = Theme.Text,
        Background = Theme.CardHover,
        BorderBrush = Theme.Border,
        Cursor = System.Windows.Input.Cursors.Hand,
    };

    private bool UserIsAdjusting(RangeBase s) => s.IsMouseCaptureWithin || s.IsKeyboardFocusWithin;

    public void Update(OutputStatus o, int outputCount, bool anyFastest)
    {
        _updating = true;
        try
        {
            _kind.Text = o.Kind switch
            {
                ConnectionKind.Bluetooth => "BLUETOOTH",
                ConnectionKind.BluetoothLe => "BLUETOOTH LE",
                ConnectionKind.Usb => "USB",
                ConnectionKind.Hdmi => "HDMI / DISPLAY",
                ConnectionKind.Wired => "WIRED",
                _ => "OUTPUT",
            };
            _name.Text = o.Name;
            (_state.Text, _state.Foreground) = o.State switch
            {
                OutputState.Playing => ("● Playing", Theme.Good),
                OutputState.Idle => ("● Connected (nothing playing)", Theme.Good),
                OutputState.Connecting => ("● Starting…", Theme.Warn),
                OutputState.Waiting => ("● Not connected — will reconnect automatically", Theme.Warn),
                _ => ("● Problem: " + (o.Detail ?? "unknown"), Theme.Bad),
            };

            bool sync = outputCount >= 2;
            _syncPanel.Visibility = sync ? Visibility.Visible : Visibility.Collapsed;
            if (!sync) _badge.Text = "";
            else if (o.IsFastest)
            {
                _badge.Text = $"⚡ Fastest — delayed {o.AppliedDelayMs:0} ms to match";
                _badge.Foreground = Theme.Fast;
            }
            else if (anyFastest && o.AppliedDelayMs == 0)
            {
                _badge.Text = "Slowest — no delay added";
                _badge.Foreground = Theme.SubText;
            }
            else if (o.AppliedDelayMs > 0)
            {
                _badge.Text = $"Delayed {o.AppliedDelayMs:0} ms";
                _badge.Foreground = Theme.SubText;
            }
            else
            {
                _badge.Text = "In sync (no delay)";
                _badge.Foreground = Theme.SubText;
            }

            if (!UserIsAdjusting(_delay)) _delay.Value = Math.Round(o.DelayMs);
            if (!UserIsAdjusting(_volume)) _volume.Value = Math.Round(o.Volume * 100);
            _delayValue.Text = $"{_delay.Value:0} ms";
            _volumeValue.Text = $"{_volume.Value:0} %";

            ToolTip = o.State is OutputState.Playing or OutputState.Idle
                ? $"Estimated delay to sound: about {o.EstimatedLatencyMs:0} ms\nClock difference corrected: {o.DriftPpm:+0;-0;0} ppm\nDropouts: {o.Underruns}"
                : null;
        }
        finally { _updating = false; }
    }
}

/// <summary>The big + tile that adds an output.</summary>
internal sealed class AddTile : Border
{
    public AddTile(Action<FrameworkElement> onClick, bool first)
    {
        Width = 250;
        Height = 250;
        Margin = new Thickness(0, 0, 16, 16);
        CornerRadius = new CornerRadius(14);
        Background = Theme.Card;
        BorderBrush = Theme.Border;
        BorderThickness = new Thickness(2);
        Cursor = System.Windows.Input.Cursors.Hand;
        ToolTip = "Choose an output";

        var stack = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        stack.Children.Add(new TextBlock
        {
            Text = "+",
            FontSize = 120,
            FontWeight = FontWeights.Light,
            Foreground = Theme.Accent,
            HorizontalAlignment = HorizontalAlignment.Center,
            Margin = new Thickness(0, -30, 0, -10),
        });
        stack.Children.Add(new TextBlock
        {
            Text = first ? "Choose an output" : "Add an output to mirror to",
            FontSize = 14,
            Foreground = Theme.SubText,
            HorizontalAlignment = HorizontalAlignment.Center,
        });
        Child = stack;

        MouseEnter += (_, _) => Background = Theme.CardHover;
        MouseLeave += (_, _) => Background = Theme.Card;
        MouseLeftButtonUp += (_, _) => onClick(this);
    }
}
