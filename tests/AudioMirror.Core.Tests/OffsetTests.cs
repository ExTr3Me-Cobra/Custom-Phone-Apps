using AudioMirror.Core;
using Xunit;

namespace AudioMirror.Core.Tests;

public class OffsetBookTests
{
    [Fact]
    public void KeyIgnoresOrderAndCase()
    {
        Assert.Equal(OffsetBook.KeyFor(new[] { "B", "a" }), OffsetBook.KeyFor(new[] { "A", "b" }));
    }

    [Fact]
    public void PairsAndGroupsAreRememberedSeparately()
    {
        var book = new OffsetBook();
        book.SetDelay(new[] { "a", "b" }, "a", 120);
        book.SetDelay(new[] { "a", "b", "c" }, "a", 40);

        Assert.Equal(120, OffsetBook.DelayOf(book.Find(new[] { "b", "a" })!, "a"));
        Assert.Equal(40, OffsetBook.DelayOf(book.Find(new[] { "c", "b", "a" })!, "a"));
        Assert.Null(book.Find(new[] { "a", "c" }));
    }

    [Fact]
    public void FirstGuessDelaysTheFasterDevice()
    {
        var book = new OffsetBook();
        var est = new Dictionary<string, double?> { ["bt"] = 180, ["usb"] = 15 };
        var p = book.GetOrCreate(new[] { "bt", "usb" }, id => est[id]);
        Assert.Equal(165, OffsetBook.DelayOf(p, "usb"));
        Assert.Equal(0, OffsetBook.DelayOf(p, "bt"));
        Assert.Equal("usb", OffsetBook.Fastest(p, new[] { "bt", "usb" }));
        Assert.False(p.Adjusted);
    }

    [Fact]
    public void EffectiveDelaysNeverAddUnneededLatency()
    {
        var p = new GroupProfile { DelayMs = { ["a"] = 150, ["b"] = 100, ["c"] = 30 } };
        var all = OffsetBook.EffectiveDelays(p, new[] { "a", "b", "c" });
        Assert.Equal(120, all["a"]);
        Assert.Equal(70, all["b"]);
        Assert.Equal(0, all["c"]);
        Assert.Equal("a", OffsetBook.Fastest(p, new[] { "a", "b", "c" }));

        // c (the slowest) drops out: a and b keep the same 50 ms between them, with nothing extra added.
        var two = OffsetBook.EffectiveDelays(p, new[] { "a", "b" });
        Assert.Equal(50, two["a"]);
        Assert.Equal(0, two["b"]);
    }

    [Fact]
    public void NoFastestWhenEqual()
    {
        var p = new GroupProfile { DelayMs = { ["a"] = 0, ["b"] = 0 } };
        Assert.Null(OffsetBook.Fastest(p, new[] { "a", "b" }));
    }

    [Fact]
    public void SettingsRoundTrip()
    {
        string path = Path.Combine(Path.GetTempPath(), "am-test-" + Guid.NewGuid() + ".json");
        try
        {
            var s = new AppSettings { VirtualDeviceId = "v", Outputs = { "a", "b" } };
            var book = new OffsetBook(s.Groups);
            book.SetDelay(s.Outputs, "b", 75);
            s.Save(path);

            var loaded = AppSettings.Load(path);
            Assert.Equal("v", loaded.VirtualDeviceId);
            Assert.Equal(new[] { "a", "b" }, loaded.Outputs);
            Assert.Equal(75, OffsetBook.DelayOf(new OffsetBook(loaded.Groups).Find(loaded.Outputs)!, "b"));
        }
        finally { File.Delete(path); }
    }

    [Fact]
    public void DamagedSettingsFileStartsFresh()
    {
        string path = Path.Combine(Path.GetTempPath(), "am-test-" + Guid.NewGuid() + ".json");
        try
        {
            File.WriteAllText(path, "{ not json");
            var s = AppSettings.Load(path);
            Assert.Empty(s.Outputs);
            Assert.True(File.Exists(path + ".broken"));
        }
        finally { File.Delete(path); File.Delete(path + ".broken"); }
    }
}
