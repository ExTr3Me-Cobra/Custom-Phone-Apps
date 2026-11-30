using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace AudioMirror.UI;

internal static class Theme
{
    public static readonly Brush Background = Hex("#15171C");
    public static readonly Brush Card = Hex("#22252D");
    public static readonly Brush CardHover = Hex("#2A2E38");
    public static readonly Brush Border = Hex("#343946");
    public static readonly Brush Text = Hex("#ECEEF2");
    public static readonly Brush SubText = Hex("#9AA1AE");
    public static readonly Brush Accent = Hex("#5B9BFF");
    public static readonly Brush Good = Hex("#3DD68C");
    public static readonly Brush Warn = Hex("#F5B942");
    public static readonly Brush Bad = Hex("#F26D6D");
    public static readonly Brush Fast = Hex("#FFD24D");

    public static SolidColorBrush Hex(string hex)
    {
        var b = new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex));
        b.Freeze();
        return b;
    }

    public static TextBlock Label(string text, double size = 13, Brush? color = null, FontWeight? weight = null) => new()
    {
        Text = text,
        FontSize = size,
        Foreground = color ?? Text,
        FontWeight = weight ?? FontWeights.Normal,
        TextWrapping = TextWrapping.Wrap,
    };

    public static Button Button(string text, bool primary = false)
    {
        var b = new Button
        {
            Content = text,
            Padding = new Thickness(14, 6, 14, 6),
            Margin = new Thickness(0, 0, 8, 0),
            Foreground = primary ? Brushes.White : Text,
            Background = primary ? Accent : Card,
            BorderBrush = primary ? Accent : Border,
            BorderThickness = new Thickness(1),
            Cursor = System.Windows.Input.Cursors.Hand,
            FontSize = 13,
        };
        return b;
    }
}
