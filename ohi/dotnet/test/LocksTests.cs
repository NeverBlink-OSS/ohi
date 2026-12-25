using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.Json.Nodes;
using Xunit;

namespace NeverBlink.Ohi.Tests;

public sealed class LocksTests : IDisposable
{
    private const string HashA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private const string HashB = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";
    private const string Empty = "{\"format_version\":1,\"selections\":[],\"files\":[]}";

    private readonly string _directory = Directory.CreateTempSubdirectory("ohi-locks-").FullName;

    private string LockPath => Path.Combine(_directory, "chosen.lock.json");

    public void Dispose() => Directory.Delete(_directory, recursive: true);

    private static JsonObject Example(int revision = 1)
    {
        var data = Examples.Load("selection.lock.json");
        if (revision == 2)
        {
            data["format_version"] = 2;
            data["files"]![0]!["sha256"] = HashA;
            data["files"]![1]!["sha256"] = HashB;
        }
        return data;
    }

    private static void AssertError(
        Action action, LockErrorCode code, LockOperation operation, string? path = null)
    {
        var failure = Assert.Throws<LockException>(action);
        Assert.Equal(code, failure.Error.Code);
        Assert.Equal(operation, failure.Error.Operation);
        Assert.Equal(path, failure.Error.Path);
        Assert.Equal(failure.Message, failure.Error.Message);
    }

    private static void Reject(JsonNode data, LockErrorCode code = LockErrorCode.InvalidLock) =>
        AssertError(() => Locks.Decode(data.ToJsonString()), code, LockOperation.Decode);

    private IEnumerable<string?> Entries() => Directory.EnumerateFileSystemEntries(_directory).Select(Path.GetFileName);

    [Theory]
    [InlineData(1)]
    [InlineData(2)]
    public void DecodesAndEncodesRecordsInOrder(int revision)
    {
        var value = Locks.Decode(Example(revision).ToJsonString());
        Assert.Equal("owl-turtle", value.Files[0].Format);
        Assert.Equal("https://Files.example/Z%2F.ttl?download=1#file", value.Selections[0].Url);
        Examples.AssertJson(Example(revision), JsonNode.Parse(Locks.Encode(value)));
    }

    [Fact]
    public void EncodesALockMadeInCode()
    {
        var value = new Lock
        {
            FormatVersion = 1,
            Selections = [new ArtifactSelection { BaseUrl = "urn:pub", Url = "urn:file" }],
            Files = [new LockedFile { BaseUrl = "urn:pub", Url = "urn:file", Format = "owl-turtle" }],
        };
        var expected = JsonNode.Parse("""
            {
              "format_version": 1,
              "selections": [{"base_url": "urn:pub", "url": "urn:file"}],
              "files": [{"base_url": "urn:pub", "url": "urn:file", "format": "owl-turtle"}]
            }
            """);
        Examples.AssertJson(expected, JsonNode.Parse(Locks.Encode(value)));
    }

    [Fact]
    public void RejectsRevisionOneHashesAndRevisionTwoWithoutThem()
    {
        var one = Example();
        one["files"]![1]!["sha256"] = HashA;
        Reject(one);
        var two = Example(2);
        two["files"]![1]!.AsObject().Remove("sha256");
        Reject(two);
        two["files"]![1]!["sha256"] = null;
        Reject(two);
    }

    [Theory]
    [InlineData("{")]
    [InlineData("{\"\\ud800\": 1}")]
    [InlineData("\ufeff" + Empty)]
    [InlineData(Empty + " {}")]
    [InlineData("[]")]
    [InlineData("null")]
    [InlineData("{\"format_version\":1,\"format_version\":1,\"selections\":[],\"files\":[]}")]
    public void RejectsWhatIsNotOneJsonObject(string text) =>
        AssertError(() => Locks.Decode(text), LockErrorCode.InvalidLock, LockOperation.Decode);

    [Theory]
    [InlineData("selections")]
    [InlineData("files")]
    [InlineData("format_version")]
    public void RejectsMissingAndNullFields(string field)
    {
        var data = Example();
        data[field] = null;
        Reject(data);
        data.Remove(field);
        Reject(data);
    }

    [Fact]
    public void RejectsUnknownPropertiesAtEachLevel()
    {
        foreach (var target in new Func<JsonNode, JsonNode?>[] { d => d, d => d["selections"]![0], d => d["files"]![0] })
        {
            var data = Example();
            target(data)!["future"] = true;
            Reject(data);
        }
    }

    [Fact]
    public void KeepsAFormatThisVersionDoesNotKnow()
    {
        var data = Example();
        data["files"]![0]!["format"] = "future-format";
        Assert.Equal("future-format", Locks.Decode(data.ToJsonString()).Files[0].Format);
    }

    [Fact]
    public void ReportsAnUnsupportedRevisionBeforeMissingFields() =>
        Reject(new JsonObject { ["format_version"] = 3 }, LockErrorCode.UnsupportedVersion);

    [Fact]
    public void RejectsABooleanRevision()
    {
        var data = Example();
        data["format_version"] = true;
        Reject(data);
    }

    [Theory]
    [InlineData("selections")]
    [InlineData("files")]
    public void RejectsDuplicatePairs(string field)
    {
        var data = Example();
        data[field]!.AsArray().Add(data[field]![0]!.DeepClone());
        Reject(data);
    }

    [Theory]
    [InlineData("base_url")]
    [InlineData("url")]
    public void RequiresAFileMatchingBothSelectionFields(string field)
    {
        var data = Example();
        data["files"]![0]![field] = "urn:other";
        Reject(data);
    }

    [Fact]
    public void EncodeRejectsAnInvalidLock()
    {
        var value = Locks.Decode(Example().ToJsonString());
        AssertError(
            () => Locks.Encode(value with { Files = [.. value.Files, value.Files[0]] }),
            LockErrorCode.InvalidLock,
            LockOperation.Encode);
        AssertError(
            () => Locks.Encode(value with { FormatVersion = 3 }),
            LockErrorCode.UnsupportedVersion,
            LockOperation.Encode);
        AssertError(
            () => Locks.Encode(value with { Files = null! }),
            LockErrorCode.InvalidLock,
            LockOperation.Encode);
    }

    [Fact]
    public void WritesUtf8WithoutABomAndReadsItBack()
    {
        Locks.Write(LockPath, Locks.Decode(Example().ToJsonString()));
        Assert.Equal((byte)'{', File.ReadAllBytes(LockPath)[0]);
        Examples.AssertJson(Example(), Locks.Read(LockPath));
        Assert.Equal(["chosen.lock.json"], Entries());
    }

    [Fact]
    public void ReplacesTheWholeFile()
    {
        File.WriteAllText(LockPath, new string('x', 2000));
        Locks.Write(LockPath, Locks.Decode(Empty));
        Assert.Equal(Empty.Length, new FileInfo(LockPath).Length);
        Assert.Equal(["chosen.lock.json"], Entries());
    }

    [Fact]
    public void RejectsInvalidEncodings()
    {
        foreach (var content in new byte[][]
        {
            [0xFF],
            [0xEF, 0xBB, 0xBF, .. Encoding.UTF8.GetBytes(Empty)],
            Encoding.Unicode.GetBytes(Empty),
        })
        {
            File.WriteAllBytes(LockPath, content);
            AssertError(() => Locks.Read(LockPath), LockErrorCode.InvalidLock, LockOperation.Read, LockPath);
        }
    }

    [Fact]
    public void ReportsAMissingFileWithItsPathAndCause()
    {
        var path = _directory + "/./missing.lock.json";
        var failure = Assert.Throws<LockException>(() => Locks.Read(path));
        Assert.Equal(LockErrorCode.StorageError, failure.Error.Code);
        Assert.Equal(path, failure.Error.Path);
        Assert.IsType<FileNotFoundException>(failure.InnerException);
    }

    [Fact]
    public void ChecksBeforeWritingAnything()
    {
        File.WriteAllText(LockPath, "previous bytes");
        var value = Locks.Decode(Example().ToJsonString());
        AssertError(
            () => Locks.Write(LockPath, value with { FormatVersion = 2 }),
            LockErrorCode.InvalidLock,
            LockOperation.Write,
            LockPath);
        Assert.Equal("previous bytes", File.ReadAllText(LockPath));
        Assert.Equal(["chosen.lock.json"], Entries());
    }

    [Fact]
    public void KeepsTheOldEntryWhenReplacingFails()
    {
        // A directory at the path can't be replaced
        Directory.CreateDirectory(LockPath);
        AssertError(
            () => Locks.Write(LockPath, Locks.Decode(Empty)),
            LockErrorCode.StorageError,
            LockOperation.Write,
            LockPath);
        Assert.Equal(["chosen.lock.json"], Entries());
    }

    [Fact]
    public void RefusesAnAbsentParentWithoutCreatingIt()
    {
        var path = Path.Combine(_directory, "absent", "lock.json");
        AssertError(
            () => Locks.Write(path, Locks.Decode(Empty)),
            LockErrorCode.StorageError,
            LockOperation.Write,
            path);
        Assert.Empty(Entries());
    }

    [Fact]
    public void ReplacesASymbolicLinkWithoutChangingItsTarget()
    {
        Assert.SkipWhen(OperatingSystem.IsWindows(), "Symbolic links need extra rights on Windows");
        var target = Path.Combine(_directory, "target.json");
        File.WriteAllText(target, "target bytes");
        File.CreateSymbolicLink(LockPath, target);
        Locks.Write(LockPath, Locks.Decode(Empty));
        Assert.Null(new FileInfo(LockPath).LinkTarget);
        Assert.Equal("target bytes", File.ReadAllText(target));
    }
}
