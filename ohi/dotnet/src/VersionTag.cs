using System;

namespace NeverBlink.Ohi;

/// <summary>
/// The release that the version of a reference <c>namespace/name@version</c> requests. A published
/// version can be fixed in revisions, <c>{original}-revision-{id}</c>:
/// <list type="bullet">
/// <item><c>1.0</c> requests the latest revision of 1.0, or 1.0 itself when it has none</item>
/// <item><c>1.0-revision-2026-12-31</c> requests exactly that revision</item>
/// <item><c>1.0-no-revision</c> requests the 1.0 version without its revisions</item>
/// </list>
/// </summary>
/// <param name="Original">The version first published.</param>
/// <param name="Exact">
/// The version to use as it is, or null for the latest revision of <paramref name="Original"/>.
/// </param>
internal sealed record VersionTag(string Original, string? Exact)
{
    private const string RevisionSeparator = "-revision-";
    private const string NoRevisionSuffix = "-no-revision";

    internal static VersionTag Parse(string version)
    {
        if (version.EndsWith(NoRevisionSuffix, StringComparison.Ordinal)
            && version.Length > NoRevisionSuffix.Length)
        {
            var original = version[..^NoRevisionSuffix.Length];
            return new(original, original);
        }
        var at = version.IndexOf(RevisionSeparator, StringComparison.Ordinal);
        return at > 0 ? new(version[..at], version) : new(version, null);
    }
}
