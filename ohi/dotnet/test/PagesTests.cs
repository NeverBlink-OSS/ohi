using Xunit;

namespace NeverBlink.Ohi.Tests;

public class PagesTests
{
    [Theory]
    [InlineData("w3c", "sosa", "2017", "https://ohi.dev/o/w3c/sosa@2017")]
    [InlineData(
        "a b",
        "x/y@z",
        "1.0+amendment.1 é",
        "https://ohi.dev/o/a%20b/x%2Fy%40z@1.0%2Bamendment.1%20%C3%A9")]
    // The characters that JavaScript leaves
    [InlineData("-_.!~*'()", "n", "v", "https://ohi.dev/o/-_.!~*'()/n@v")]
    public void LinksAReleasePage(string @namespace, string name, string version, string expected) =>
        Assert.Equal(expected, Pages.OhiReleasePage(@namespace, name, version));

    [Fact]
    public void LinksThePageOfAPublication() => Assert.Equal(
        "https://ohi.dev/o/example/sensors@1.0.0",
        Pages.OhiReleasePage(Publications.Decode(Examples.Load("sensors-package.json").ToJsonString())));
}
