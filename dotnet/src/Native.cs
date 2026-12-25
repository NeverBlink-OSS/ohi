using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;

namespace NeverBlink.LinkML;

/// <summary>
/// A handle to a schema in the shared library. Closes the schema when disposed or garbage collected.
/// </summary>
internal sealed class SchemaHandle : SafeHandle
{
    internal SchemaHandle(long value)
        : base(0, ownsHandle: true) => SetHandle((nint)value);

    public override bool IsInvalid => handle == 0;

    protected override bool ReleaseHandle()
    {
        Native.Close(handle);
        return true;
    }
}

/// <summary>
/// The shared library, with the functions of <c>nativelib/include/ohi_linkml.h</c>. It is loaded on
/// first use.
/// </summary>
internal static unsafe class Native
{
    /// <summary>The <c>LINKML_ABI_VERSION</c> that this code is for.</summary>
    private const int AbiVersion = 8;

    private const string LibraryName = "libohi_linkml";

    private static readonly Lazy<nint> Library = new(LoadLibrary);

    /// <summary>What a loader returned. The handle is 0 if the schema has fatal problems.</summary>
    internal readonly record struct Loaded(long Handle, JsonElement Report, JsonElement? NotImported = null);

    internal static JsonElement BuildInfo()
    {
        var function = (delegate* unmanaged[Cdecl]<byte**, byte*>)Function("linkml_build_info");
        byte* error;
        var result = function(&error);
        return JsonElement.Parse(Result("linkml_build_info", result, error));
    }

    internal static Loaded LoadFile(string path, string options)
    {
        var function = (delegate* unmanaged[Cdecl]<byte*, byte*, byte**, byte**, long>)Function("linkml_load_file");
        byte* report, error;
        fixed (byte* pathText = Utf8(path, "path"), optionsText = Utf8(options, "options"))
        {
            var handle = function(pathText, optionsText, &report, &error);
            return LoadResult(handle, report, error);
        }
    }

    /// <summary>Loads the schema with the given text, or with the given path in the imports.</summary>
    internal static Loaded LoadString(
        string? path, string? schema, IReadOnlyDictionary<string, string> imports, string options)
    {
        var function = (delegate* unmanaged[Cdecl]<byte*, byte*, byte**, byte**, int, byte*, byte**, byte**, long>)
            Function("linkml_load_string");
        // Converted before pinning, as an invalid text throws
        var texts = imports.SelectMany(
            i => new[] { Utf8(i.Key, "name of an import"), Utf8(i.Value, $"import {i.Key}") }).ToList();
        // Pinned until the end of the call, as the library reads them through the two arrays
        var pinned = texts.ConvertAll(text => GCHandle.Alloc(text, GCHandleType.Pinned));
        try
        {
            var names = pinned.Where((_, i) => i % 2 == 0).Select(p => p.AddrOfPinnedObject()).ToArray();
            var bodies = pinned.Where((_, i) => i % 2 == 1).Select(p => p.AddrOfPinnedObject()).ToArray();
            byte* report, error;
            fixed (byte* pathText = Utf8(path, "path"), schemaText = Utf8(schema, "schema"), optionsText = Utf8(options, "options"))
            fixed (nint* namesStart = names, bodiesStart = bodies)
            {
                var handle = function(
                    pathText,
                    schemaText,
                    (byte**)namesStart,
                    (byte**)bodiesStart,
                    imports.Count,
                    optionsText,
                    &report,
                    &error);
                return LoadResult(handle, report, error);
            }
        }
        finally
        {
            pinned.ForEach(p => p.Free());
        }
    }

    /// <summary>
    /// Calls a loader such as <c>linkml_load_owl</c>, which imports a document and loads the schema
    /// it describes.
    /// </summary>
    internal static Loaded LoadImported(string name, string document, string options)
    {
        var function = (delegate* unmanaged[Cdecl]<byte*, byte*, byte**, byte**, byte**, long>)Function(name);
        byte* notImported, report, error;
        fixed (byte* documentText = Utf8(document, "document"), optionsText = Utf8(options, "options"))
        {
            var handle = function(documentText, optionsText, &notImported, &report, &error);
            // Taken before anything can throw, so that it is freed
            var notImportedText = Take(notImported);
            return LoadResult(handle, report, error) with
            {
                NotImported = notImportedText is null ? null : JsonElement.Parse(notImportedText),
            };
        }
    }

    /// <summary>Calls a function that returns a document, such as a generator.</summary>
    internal static string Document(string name, SchemaHandle schema, string? options)
    {
        var function = (delegate* unmanaged[Cdecl]<long, byte*, byte**, byte*>)Function(name);
        var open = false;
        try
        {
            schema.DangerousAddRef(ref open);
            byte* error;
            fixed (byte* optionsText = Utf8(options, "options"))
            {
                var result = function(schema.DangerousGetHandle(), optionsText, &error);
                return Result(name, result, error);
            }
        }
        finally
        {
            if (open)
            {
                schema.DangerousRelease();
            }
        }
    }

    /// <summary>
    /// Calls a generator that also returns what it could not express, as JSON.
    /// </summary>
    internal static (string Document, string Warnings) DocumentWithWarnings(
        string name, SchemaHandle schema, string? options)
    {
        var function = (delegate* unmanaged[Cdecl]<long, byte*, byte**, byte**, byte*>)Function(name);
        var open = false;
        try
        {
            schema.DangerousAddRef(ref open);
            byte* warnings, error;
            fixed (byte* optionsText = Utf8(options, "options"))
            {
                var result = function(schema.DangerousGetHandle(), optionsText, &warnings, &error);
                // Taken before anything can throw, so that it is freed
                var warningsText = Take(warnings);
                return (Result(name, result, error), warningsText ?? "[]");
            }
        }
        finally
        {
            if (open)
            {
                schema.DangerousRelease();
            }
        }
    }

    internal static void Close(long schema) =>
        ((delegate* unmanaged[Cdecl]<long, void>)Function("linkml_close"))(schema);

    private static nint LoadLibrary()
    {
        var given = Environment.GetEnvironmentVariable("LINKML_SCALA_LIB");
        nint library;
        try
        {
            library = string.IsNullOrEmpty(given)
                ? NativeLibrary.Load(LibraryName, typeof(Native).Assembly, null)
                : NativeLibrary.Load(Directory.Exists(given) ? Path.Combine(given, FileName) : given);
        }
        catch (Exception e) when (e is DllNotFoundException or BadImageFormatException)
        {
            var advice = string.IsNullOrEmpty(given)
                ? "The NuGet package has it for Linux with glibc, macOS and Windows, on x64 and arm64. "
                    + $"To use another build, set LINKML_SCALA_LIB to {FileName} or its directory."
                : $"LINKML_SCALA_LIB is {given}. Set it to {FileName} or its directory, or unset it to "
                    + "use the library of the NuGet package.";
            throw new LinkMLException(
                $"Could not load the ohi LinkML library for {RuntimeInformation.RuntimeIdentifier}. "
                    + $"{advice} {e.Message}",
                e);
        }
        var version = ((delegate* unmanaged[Cdecl]<int>)NativeLibrary.GetExport(library, "linkml_abi_version"))();
        return version == AbiVersion
            ? library
            : throw new LinkMLException(
                $"The ohi LinkML library has ABI version {version}, and this package needs {AbiVersion}. "
                    + "Use the library of the same release as the package.");
    }

    private static string FileName => LibraryName
        + (OperatingSystem.IsWindows() ? ".dll" : OperatingSystem.IsMacOS() ? ".dylib" : ".so");

    private static nint Function(string name) => NativeLibrary.GetExport(Library.Value, name);

    /// <summary>Converts a text to NUL-terminated UTF-8.</summary>
    private static byte[]? Utf8(string? text, string what) => text switch
    {
        null => null,
        _ when text.Contains('\0') => throw new ArgumentException($"The {what} has a NUL character. Remove it."),
        _ => Encoding.UTF8.GetBytes(text + '\0'),
    };

    /// <summary>Reads a string from the library and frees it. Returns null for a null pointer.</summary>
    private static string? Take(byte* text)
    {
        if (text is null)
        {
            return null;
        }
        try
        {
            return Marshal.PtrToStringUTF8((nint)text);
        }
        finally
        {
            ((delegate* unmanaged[Cdecl]<byte*, void>)Function("linkml_free"))(text);
        }
    }

    private static Loaded LoadResult(long handle, byte* report, byte* error)
    {
        var reportText = Take(report);
        return Take(error) is { } message
            ? throw Failure(message)
            : new(handle, JsonElement.Parse(string.IsNullOrEmpty(reportText) ? "{}" : reportText));
    }

    private static string Result(string function, byte* result, byte* error)
    {
        var message = Take(error);
        return Take(result) ?? throw Failure(message ?? $"{function} failed.");
    }

    /// <summary>
    /// Returns the exception for an error of the library: a validation report with one
    /// <c>SchemaConversionError</c>, or a message.
    /// </summary>
    private static LinkMLException Failure(string error) =>
        error.StartsWith('{')
            ? new SchemaConversionException(JsonElement.Parse(error).GetProperty("issues")[0])
            : new LinkMLException(error);
}
