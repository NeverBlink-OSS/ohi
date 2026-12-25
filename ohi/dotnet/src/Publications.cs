using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace NeverBlink.Ohi;

/// <summary>Publication metadata.</summary>
public static class Publications
{
    /// <summary>
    /// Decodes publication metadata without fetching what it references. Properties that the model
    /// doesn't have are discarded, and so are artifacts with a format or origin added after this SDK
    /// version.
    /// </summary>
    /// <exception cref="FormatException">The text is not valid publication metadata.</exception>
    public static Publication Decode(string text)
    {
        Publication publication;
        try
        {
            var data = Json.Parse(text);
            if (Json.Get(data, "artifacts") is JsonArray { Count: > 0 } artifacts)
            {
                artifacts.RemoveAll(a =>
                    IsNew<Format>(Json.Get(a, "format")) || IsNew<ArtifactOrigin>(Json.Get(a, "origin")));
                if (artifacts.Count == 0)
                {
                    throw new FormatException(
                        "The publication has no artifacts that this SDK version supports.");
                }
            }
            publication = data.Deserialize<Publication>(Json.WithoutExtras)
                ?? throw new FormatException("Invalid publication metadata: null");
        }
        catch (JsonException e)
        {
            throw new FormatException($"Invalid publication metadata: {e.Message}", e);
        }
        if (publication.PreferredPrefix is not null && publication.NamespaceIri is null)
        {
            throw new FormatException("preferred_prefix requires namespace_iri.");
        }
        if (HasDuplicates(publication.Artifacts.Select(a => a.Url)))
        {
            throw new FormatException("Artifacts must have unique URLs.");
        }
        if (HasDuplicates(publication.Dependencies.Select(d => d.BaseUrl)))
        {
            throw new FormatException("Dependencies must have unique base_url values.");
        }
        if (publication.Dependencies.Any(d => d.BaseUrl == publication.BaseUrl))
        {
            throw new FormatException("Dependencies must not contain the publication itself.");
        }
        return publication;
    }

    /// <summary>
    /// Returns whether a value is text that is not in an enum, so added to it after this SDK version.
    /// </summary>
    internal static bool IsNew<T>(JsonNode? value)
        where T : struct, Enum => Json.AsString(value) is { } text && !Values<T>.All.Contains(text);

    private static bool HasDuplicates(IEnumerable<string> values)
    {
        var seen = new HashSet<string>();
        return values.Any(v => !seen.Add(v));
    }

    /// <summary>The values of an enum in the JSON data.</summary>
    private static class Values<T>
        where T : struct, Enum
    {
        internal static readonly HashSet<string> All =
            [.. Enum.GetValues<T>().Select(v => JsonSerializer.SerializeToElement(v).GetString()!)];
    }
}
