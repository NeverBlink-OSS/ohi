using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace NeverBlink.Ohi;

/// <summary>Decodes, encodes, reads and writes file locks.</summary>
public static class Locks
{
    /// <summary>
    /// Decodes a lock without inspecting its publications or retrieving its files.
    /// </summary>
    /// <exception cref="LockException">The lock is invalid or of an unsupported revision.</exception>
    public static Lock Decode(string text) => Decode(text, LockOperation.Decode, null);

    /// <summary>Encodes a complete lock as JSON text, keeping the order of its records.</summary>
    /// <exception cref="LockException">The lock is invalid or of an unsupported revision.</exception>
    public static string Encode(Lock value) => Encode(value, LockOperation.Encode, null);

    /// <summary>Reads a lock from a UTF-8 file without a BOM.</summary>
    /// <exception cref="LockException">
    /// The file can't be read, or the lock in it is invalid or of an unsupported revision.
    /// </exception>
    public static Lock Read(string path)
    {
        byte[] bytes;
        try
        {
            bytes = File.ReadAllBytes(path);
        }
        catch (Exception e) when (IsStorageError(e))
        {
            throw Failure(
                LockErrorCode.StorageError,
                LockOperation.Read,
                $"Cannot read lock: {e.Message} Check the path and permissions.",
                path,
                e);
        }
        string text;
        try
        {
            text = Json.Text(bytes);
        }
        catch (JsonException e)
        {
            throw Failure(
                LockErrorCode.InvalidLock,
                LockOperation.Read,
                "Invalid lock encoding. Supply UTF-8 JSON without a BOM.",
                path,
                e);
        }
        return Decode(text, LockOperation.Read, path);
    }

    /// <summary>
    /// Writes a lock to a file, replacing the file in one step. The lock is checked before anything
    /// is written. The parent directory must exist, and a symbolic link at the path is replaced, not
    /// followed. If writing fails, the previous file stays as it was.
    /// </summary>
    /// <exception cref="LockException">
    /// The lock is invalid or of an unsupported revision, or the file can't be written.
    /// </exception>
    public static void Write(string path, Lock value)
    {
        var content = Encoding.UTF8.GetBytes(Encode(value, LockOperation.Write, path));
        string? staged = null;
        try
        {
            var absolute = Path.GetFullPath(path);
            staged = Path.Combine(
                Path.GetDirectoryName(absolute) ?? absolute,
                $".{Path.GetFileName(absolute)}.{Path.GetRandomFileName()}.tmp");
            File.WriteAllBytes(staged, content);
            File.Move(staged, absolute, overwrite: true);
        }
        catch (Exception e) when (IsStorageError(e))
        {
            throw Failure(
                LockErrorCode.StorageError,
                LockOperation.Write,
                $"Cannot replace lock: {e.Message} Check the path and permissions.{CleanUp(staged)}",
                path,
                e);
        }
    }

    /// <summary>Deletes a temporary file. Returns what to tell the user if that fails.</summary>
    private static string CleanUp(string? staged)
    {
        try
        {
            if (File.Exists(staged))
            {
                File.Delete(staged);
            }
            return "";
        }
        catch (Exception e) when (IsStorageError(e))
        {
            return $" Remove temporary file {staged}.";
        }
    }

    private static bool IsStorageError(Exception e) =>
        e is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException;

    private static Lock Decode(string text, LockOperation operation, string? path)
    {
        JsonNode? data;
        try
        {
            data = Json.Parse(text);
        }
        catch (JsonException e)
        {
            throw Failure(
                LockErrorCode.InvalidLock,
                operation,
                $"Invalid lock JSON: {e.Message} Supply UTF-8 JSON without a BOM.",
                path,
                e);
        }
        return Checked(data, operation, path);
    }

    private static string Encode(Lock value, LockOperation operation, string? path) =>
        JsonSerializer.Serialize(Checked(JsonSerializer.SerializeToNode(value), operation, path));

    /// <summary>Checks the revision first, then the record, then the rules about hashes and pairs.</summary>
    private static Lock Checked(JsonNode? data, LockOperation operation, string? path)
    {
        if (Json.Get(data, "format_version") is JsonValue version
            && version.TryGetValue<long>(out var revision) && revision is not (1 or 2))
        {
            throw Failure(
                LockErrorCode.UnsupportedVersion,
                operation,
                $"Lock revision {revision} is unsupported. Supply revision 1 or 2.",
                path);
        }
        Lock value;
        try
        {
            value = data.Deserialize<Lock>() ?? throw new JsonException("A lock must be a JSON object.");
        }
        catch (JsonException e)
        {
            throw Failure(
                LockErrorCode.InvalidLock,
                operation,
                $"Invalid lock: {e.Message.TrimEnd('.')}. Correct the supplied record.",
                path,
                e);
        }
        var selections = value.Selections.Select(s => (s.BaseUrl, s.Url)).ToList();
        var files = value.Files.Select(f => (f.BaseUrl, f.Url)).ToHashSet();
        Require(
            value.FormatVersion != 1 || value.Files.All(f => f.Sha256 is null),
            "Revision 1 files must omit sha256.");
        Require(
            value.FormatVersion != 2 || value.Files.All(f => f.Sha256 is not null),
            "Revision 2 files must include sha256.");
        Require(
            selections.Distinct().Count() == selections.Count,
            "Each selection pair must occur once.");
        Require(files.Count == value.Files.Count, "Each file pair must occur once.");
        Require(
            files.IsSupersetOf(selections),
            "Each selection must have a file with the same base_url and url.");
        return value;

        void Require(bool condition, string rule)
        {
            if (!condition)
            {
                throw Failure(
                    LockErrorCode.InvalidLock,
                    operation,
                    $"Invalid lock: {rule} Correct the supplied record.",
                    path);
            }
        }
    }

    private static LockException Failure(
        LockErrorCode code, LockOperation operation, string message, string? path, Exception? cause = null) =>
        new(new LockError { Code = code, Operation = operation, Message = message, Path = path }, cause);
}
