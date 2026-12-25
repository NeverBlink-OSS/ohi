using System;

namespace NeverBlink.Ohi;

/// <summary>Links to pages on ohi.dev.</summary>
public static class Pages
{
    /// <summary>Returns the URL of the page of one release, such as <c>https://ohi.dev/o/w3c/sosa@2017</c>.</summary>
    public static string OhiReleasePage(string @namespace, string name, string version) =>
        $"https://ohi.dev/o/{UriComponent(@namespace)}/{UriComponent(name)}@{UriComponent(version)}";

    /// <summary>Returns the URL of the page of a publication.</summary>
    public static string OhiReleasePage(Publication publication) =>
        OhiReleasePage(publication.Namespace, publication.Name, publication.Version);

    /// <summary>Returns the URL of the page of the release in a search hit.</summary>
    public static string OhiReleasePage(SearchHit hit) =>
        OhiReleasePage(hit.Namespace, hit.Name, hit.Version);

    /// <summary>
    /// Percent-encodes a path segment, leaving the same characters as JavaScript's
    /// encodeURIComponent.
    /// </summary>
    internal static string UriComponent(string value) => Uri.EscapeDataString(value)
        .Replace("%21", "!").Replace("%27", "'").Replace("%28", "(").Replace("%29", ")")
        .Replace("%2A", "*");
}
