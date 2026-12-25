using System;
using System.Text.Json;

namespace NeverBlink.LinkML;

/// <summary>
/// The shared library could not be loaded, rejected a call, or failed while handling it.
/// </summary>
public class LinkMLException(string message, Exception? cause = null) : Exception(message, cause);

/// <summary>
/// A schema could not be written, or a document could not be imported as a schema, for a reason you
/// can fix, such as a URI that would be read back as a CURIE with another meaning.
/// </summary>
public sealed class SchemaConversionException : LinkMLException
{
    internal SchemaConversionException(JsonElement issue)
        : base(Text(issue, "message") ?? Text(issue, "reason") ?? "The conversion failed.") => Issue = issue;

    /// <summary>
    /// The reason, as a <c>SchemaConversionError</c> issue. It has the same shape as the issues of a
    /// validation report.
    /// </summary>
    public JsonElement Issue { get; }

    private static string? Text(JsonElement issue, string name) =>
        issue.TryGetProperty(name, out var value) ? value.GetString() : null;
}

/// <summary>Fatal problems stopped a schema from loading.</summary>
public sealed class SchemaLoadException : LinkMLException
{
    internal SchemaLoadException(JsonElement report)
        : base($"Could not load the schema: {FirstMessage(report)}") => Report = report;

    /// <summary>
    /// The validation report with the problems, in the same shape as <see cref="Schema.Report"/>.
    /// </summary>
    public JsonElement Report { get; }

    private static string FirstMessage(JsonElement report)
    {
        foreach (var issue in Schema.IssuesOf(report))
        {
            if (issue.TryGetProperty("message", out var message))
            {
                return message.GetString()!;
            }
        }
        return "see the issues in Report.";
    }
}
