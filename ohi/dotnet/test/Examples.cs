using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using Xunit;

namespace NeverBlink.Ohi.Tests;

/// <summary>The files of ohi/examples, and checks of JSON.</summary>
internal static class Examples
{
    internal static byte[] Bytes(string name) =>
        File.ReadAllBytes(Path.Combine(AppContext.BaseDirectory, "examples", name));

    internal static JsonObject Load(string name) => JsonNode.Parse(Bytes(name))!.AsObject();

    /// <summary>The keys that a generated record declares, sorted.</summary>
    internal static IEnumerable<string> Declared<T>() => typeof(T).GetProperties()
        .Select(p => p.GetCustomAttribute<JsonPropertyNameAttribute>()?.Name).OfType<string>()
        .Order(StringComparer.Ordinal);

    internal static IEnumerable<string> Keys(JsonNode? node) =>
        node!.AsObject().Select(p => p.Key).Order(StringComparer.Ordinal);

    /// <summary>
    /// The JSON of a value. A time in UTC ends with <c>Z</c>, as in the example files, instead of the
    /// <c>+00:00</c> that .NET writes.
    /// </summary>
    internal static JsonNode? Normalized(object? value) => JsonNode.Parse(
        JsonSerializer.Serialize(value, Unescaped).Replace("+00:00\"", "Z\""));

    /// <summary>Checks the JSON of a value, whatever the order of the keys.</summary>
    internal static void AssertJson(JsonNode? expected, object? actual)
    {
        var json = Normalized(actual);
        Assert.True(JsonNode.DeepEquals(expected, json), $"Expected {expected}\nbut got {json}");
    }

    private static readonly JsonSerializerOptions Unescaped =
        new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };
}
