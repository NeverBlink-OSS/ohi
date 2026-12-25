using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace NeverBlink.LinkML;

/// <summary>The severity of an issue in a validation report.</summary>
public enum Severity
{
    /// <summary>The schema can't be loaded.</summary>
    Fatal,

    /// <summary>The schema is invalid, but can be loaded.</summary>
    Error,

    /// <summary>The schema is valid, but probably not as intended.</summary>
    Warning,
}

/// <summary>
/// A loaded LinkML schema, with its imports resolved. Parsing a schema takes most of the time, so
/// load it once and call as many generators on it as you like. Disposing it frees its memory.
/// </summary>
/// <remarks>
/// Any thread can call the methods. The calls into the shared library run one at a time, on the
/// stack of the calling thread. A very deep <c>is_a</c> chain can need more stack than a thread has
/// by default, and running out ends the process.
/// </remarks>
public sealed partial class Schema : IDisposable
{
    private readonly SchemaHandle _handle;

    private Schema(Native.Loaded loaded)
    {
        // No handle means that fatal problems stopped the schema from loading
        if (loaded.Handle == 0)
        {
            throw new SchemaLoadException(loaded.Report);
        }
        _handle = new SchemaHandle(loaded.Handle);
        Report = loaded.Report;
        NotImported = loaded.NotImported?.Deserialize<NotImported>();
    }

    /// <summary>
    /// What linting the schema found while loading it, as a <c>SchemaValidationReport</c> of
    /// <c>model/validation-report.yaml</c>. Loading fails only on fatal problems, so a loaded schema
    /// can still have errors and warnings.
    /// </summary>
    public JsonElement Report { get; }

    /// <summary>
    /// What could not be imported, for a schema loaded from another format, such as with
    /// <see cref="LoadOwl"/>. Null for a schema loaded from LinkML.
    /// </summary>
    public NotImported? NotImported { get; }

    /// <summary>
    /// Loads a schema from a file. Its imports are read from disk too, apart from those in
    /// <see cref="LoadOptions.Imports"/>. Relative imports are relative to the schema that has them,
    /// and <c>linkml:</c> imports come with the library.
    /// </summary>
    /// <exception cref="SchemaLoadException">The schema has fatal problems.</exception>
    public static Schema LoadFile(string path, LoadOptions? options = null)
    {
        options ??= new();
        return new(options.Imports.Count == 0
            ? Native.LoadFile(path, options.ToJson(readFiles: false))
            : Native.LoadString(path, null, options.Imports, options.ToJson(readFiles: true)));
    }

    /// <summary>
    /// Loads a schema from YAML text, with its imports in <see cref="LoadOptions.Imports"/>. An
    /// import of the root schema by its file name loads a second copy, as the text has no file name.
    /// If the root is part of an import cycle, use <see cref="LoadPath"/>.
    /// </summary>
    /// <exception cref="SchemaLoadException">The schema has fatal problems.</exception>
    public static Schema LoadString(string schema, LoadOptions? options = null)
    {
        options ??= new();
        return new(Native.LoadString(null, schema, options.Imports, options.ToJson(readFiles: false)));
    }

    /// <summary>
    /// Loads the schema with this path in <see cref="LoadOptions.Imports"/>. The <c>.yaml</c> and
    /// <c>.yml</c> extensions are optional and interchangeable. Each imported schema is loaded only
    /// once, also in an import cycle or when it is imported by different relative paths.
    /// </summary>
    /// <exception cref="SchemaLoadException">The schema has fatal problems.</exception>
    public static Schema LoadPath(string path, LoadOptions options) =>
        new(Native.LoadString(path, null, options.Imports, options.ToJson(readFiles: false)));

    /// <summary>
    /// Returns the version and build metadata of the shared library, as a <c>BuildInfo</c> of
    /// <c>model/build-info.yaml</c>.
    /// </summary>
    public static JsonElement BuildInfo() => Native.BuildInfo();

    /// <summary>Returns the issues of <see cref="Report"/>, or only those of one severity.</summary>
    public IEnumerable<JsonElement> Issues(Severity? severity = null)
    {
        var name = severity?.ToString().ToUpperInvariant();
        return IssuesOf(Report).Where(i => name is null || i.GetProperty("severity").GetString() == name);
    }

    /// <summary>
    /// Lints the schema again and returns the report. It is the same as <see cref="Report"/>, so this
    /// is only useful for a report with or without messages.
    /// </summary>
    public JsonElement Lint(bool inferMessages = true) =>
        Json<JsonElement>("linkml_lint", new JsonObject { ["infer_messages"] = inferMessages });

    /// <summary>Returns the schema as it was loaded, without its imports merged in.</summary>
    /// <exception cref="SchemaConversionException">The schema can't be written.</exception>
    public string Serialize(SerializeOptions? options = null) => Document("linkml_serialize", options);

    /// <summary>
    /// Frees the memory of the schema. Its generators then throw
    /// <see cref="ObjectDisposedException"/>.
    /// </summary>
    public void Dispose() => _handle.Dispose();

    internal static IEnumerable<JsonElement> IssuesOf(JsonElement report) =>
        report.TryGetProperty("issues", out var issues) ? issues.EnumerateArray() : [];

    private static Schema LoadImported<T>(string function, string document, T? options)
        where T : class
    {
        var json = (JsonSerializer.SerializeToNode(options) ?? new JsonObject()).AsObject();
        foreach (var name in TextOptions)
        {
            json.Remove(name);
        }
        return new(Native.LoadImported(function, document, json.ToJsonString()));
    }

    private string Document(string function, object? options) =>
        Native.Document(function, _handle, Options(options));

    private T Json<T>(string function, object? options) =>
        JsonSerializer.Deserialize<T>(Document(function, options))!;

    private GeneratedDocument DocumentWithWarnings(string function, object? options)
    {
        var (document, warnings) = Native.DocumentWithWarnings(function, _handle, Options(options));
        return new()
        {
            Document = document,
            Warnings = JsonSerializer.Deserialize<List<GeneratorWarning>>(warnings)!,
        };
    }

    /// <summary>Returns the options as JSON, or null for the defaults.</summary>
    private static string? Options(object? options) =>
        options is null ? null : JsonSerializer.Serialize(options);
}
