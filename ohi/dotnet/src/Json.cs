using System;
using System.Linq;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization.Metadata;

namespace NeverBlink.Ohi;

/// <summary>Reads JSON more strictly than <see cref="JsonNode"/> does by default.</summary>
internal static class Json
{
    private static readonly UTF8Encoding Utf8 = new(false, throwOnInvalidBytes: true);

    /// <summary>Discards the properties that the model doesn't have, in every record.</summary>
    internal static readonly JsonSerializerOptions WithoutExtras = new()
    {
        TypeInfoResolver = new DefaultJsonTypeInfoResolver
        {
            Modifiers =
            {
                type =>
                {
                    if (type.Properties.FirstOrDefault(p => p.IsExtensionData) is { } extras)
                    {
                        type.Properties.Remove(extras);
                    }
                },
            },
        },
    };

    /// <summary>Parses JSON without duplicate keys.</summary>
    /// <exception cref="JsonException">The text is not such JSON.</exception>
    internal static JsonNode? Parse(string text)
    {
        CheckStrings(text);
        return JsonNode.Parse(text, documentOptions: new() { AllowDuplicateProperties = false });
    }

    /// <summary>
    /// Checks that all strings are valid Unicode. A <see cref="JsonNode"/> would only notice when
    /// something reads the string, and not with a <see cref="JsonException"/>.
    /// </summary>
    private static void CheckStrings(string text)
    {
        try
        {
            var reader = new Utf8JsonReader(Utf8.GetBytes(text));
            while (reader.Read())
            {
                if (reader.TokenType is JsonTokenType.String or JsonTokenType.PropertyName)
                {
                    reader.GetString();
                }
            }
        }
        catch (Exception e) when (e is InvalidOperationException or EncoderFallbackException)
        {
            throw new JsonException("A string is not valid Unicode.", e);
        }
    }

    /// <summary>Parses UTF-8 JSON without duplicate keys.</summary>
    /// <exception cref="JsonException">The bytes are not such JSON.</exception>
    internal static JsonNode? Parse(byte[] bytes) => Parse(Text(bytes));

    /// <summary>Decodes UTF-8.</summary>
    /// <exception cref="JsonException">The bytes are not UTF-8.</exception>
    internal static string Text(byte[] bytes)
    {
        try
        {
            return Utf8.GetString(bytes);
        }
        catch (DecoderFallbackException e)
        {
            throw new JsonException("The data is not UTF-8.", e);
        }
    }

    /// <summary>Returns the value of a key, or null if <paramref name="node"/> is not an object with it.</summary>
    internal static JsonNode? Get(JsonNode? node, string key) => (node as JsonObject)?[key];

    /// <summary>Returns the text of a JSON string, or null for any other value.</summary>
    internal static string? AsString(JsonNode? node) =>
        node?.GetValueKind() == JsonValueKind.String ? node.GetValue<string>() : null;
}
