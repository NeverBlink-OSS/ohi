using Xunit;

namespace NeverBlink.Ohi.Tests;

public class VersionTagTests
{
    [Theory]
    [InlineData("1.0", "1.0", null)]
    [InlineData("1.0-revision-2026-12-31", "1.0", "1.0-revision-2026-12-31")]
    [InlineData("1.0-no-revision", "1.0", "1.0")]
    // A suffix alone is a version of its own
    [InlineData("-no-revision", "-no-revision", null)]
    [InlineData("-revision-1", "-revision-1", null)]
    public void ParsesAVersion(string version, string original, string? exact) =>
        Assert.Equal(new VersionTag(original, exact), VersionTag.Parse(version));
}
