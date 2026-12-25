package eu.neverblink.linkml.generator.csharp

/** The C# code that generated files end with: the base classes of the JSON converters, and the
  * checks that run after loading. A file has only the ones it uses, so it needs no library.
  */
private object CSharpHelpers {

  /** The helpers that `body` uses, and those that they use. */
  def usedBy(body: String): Seq[String] = {
    def closure[A](
        all: Seq[A],
        used: Seq[A],
        code: A => String,
        uses: (String, A) => Boolean,
    ): Seq[A] = {
      val next = all.filter(a => used.contains(a) || used.exists(u => uses(code(u), a)))
      if next.sizeIs == used.size then used else closure(all, next, code, uses)
    }
    val types = closure(
      all,
      all.filter(h => body.contains(h.name)),
      _.code,
      (code, h) => code.contains(h.name),
    )
    val code = types.map(_.code)
    def uses(code: String, check: Helper): Boolean =
      s"\\b${check.name}[(<]".r.findFirstIn(code).isDefined
    val called = body +: code
    val checks = closure(
      CSharpHelpers.checks,
      CSharpHelpers.checks.filter(c => called.exists(uses(_, c))),
      _.code,
      uses,
    )
    code ++ Option.when(checks.nonEmpty)(
      checks.map(
        _.code.stripTrailing.linesIterator.map(l => if l.isEmpty then l else "    " + l)
          .mkString("\n"),
      )
        .mkString("internal static class LinkMLCheck\n{\n", "\n\n", "\n}\n"),
    )
  }

  /** A type in the generated file, or a method of its `LinkMLCheck` class. */
  private final case class Helper(name: String, code: String)

  private val all: Seq[Helper] = Seq(
    Helper(
      "LinkMLDecimal",
      """|/// <summary>
         |/// A decimal number as its JSON text, so that no digits are lost. Numbers are equal if their
         |/// texts are, so 1.0 and 1.00 differ.
         |/// </summary>
         |[JsonConverter(typeof(Converter))]
         |public readonly record struct LinkMLDecimal(string Text)
         |{
         |    /// <summary>The number, rounded to the 28 digits of a decimal.</summary>
         |    /// <exception cref="global::System.OverflowException">It is too large.</exception>
         |    public decimal ToDecimal() => decimal.Parse(
         |        Text,
         |        global::System.Globalization.NumberStyles.Float,
         |        global::System.Globalization.CultureInfo.InvariantCulture);
         |
         |    /// <summary>The closest double.</summary>
         |    public double ToDouble() =>
         |        double.Parse(Text, global::System.Globalization.CultureInfo.InvariantCulture);
         |
         |    public static implicit operator LinkMLDecimal(decimal value) =>
         |        new(value.ToString(global::System.Globalization.CultureInfo.InvariantCulture));
         |
         |    public override string ToString() => Text;
         |
         |    internal sealed class Converter : JsonConverter<LinkMLDecimal>
         |    {
         |        public override LinkMLDecimal Read(
         |            ref Utf8JsonReader reader, global::System.Type type, JsonSerializerOptions options) =>
         |            reader.TokenType == JsonTokenType.Number
         |                ? new(JsonElement.ParseValue(ref reader).GetRawText())
         |                : throw new JsonException("expected a number");
         |
         |        public override void Write(
         |            Utf8JsonWriter writer, LinkMLDecimal value, JsonSerializerOptions options) =>
         |            writer.WriteRawValue(value.Text);
         |    }
         |}
         |""".stripMargin,
    ),
    Helper(
      "LinkMLUnion",
      """|/// <summary>
         |/// Picks the record of a value by its type designator, or <paramref name="withoutKey"/> if the
         |/// value has none.
         |/// </summary>
         |internal abstract class LinkMLUnion<T>(
         |    string key, global::System.Type? withoutKey, params (string Value, global::System.Type Type)[] members)
         |    : JsonConverter<T>
         |    where T : class
         |{
         |    private readonly Dictionary<string, global::System.Type> _types =
         |        members.DistinctBy(m => m.Value).ToDictionary(m => m.Value, m => m.Type);
         |
         |    public override T? Read(
         |        ref Utf8JsonReader reader, global::System.Type type, JsonSerializerOptions options)
         |    {
         |        return (T?)JsonSerializer.Deserialize(ref reader, options.GetTypeInfo(Record(reader)));
         |    }
         |
         |    /// <summary>Reads ahead with a copy of the reader.</summary>
         |    private global::System.Type Record(Utf8JsonReader reader)
         |    {
         |        if (reader.TokenType != JsonTokenType.StartObject)
         |        {
         |            throw new JsonException("expected an object");
         |        }
         |        while (reader.Read() && reader.TokenType == JsonTokenType.PropertyName)
         |        {
         |            var found = reader.ValueTextEquals(key);
         |            reader.Read();
         |            if (found && reader.TokenType != JsonTokenType.Null)
         |            {
         |                var value = JsonElement.ParseValue(ref reader).ToString();
         |                return _types.TryGetValue(value, out var record)
         |                    ? record
         |                    : throw LinkMLCheck.Unexpected(key, value, _types.Keys);
         |            }
         |            reader.Skip();
         |        }
         |        return withoutKey ?? throw new JsonException($"expected an object with a {key}");
         |    }
         |
         |    public override void Write(Utf8JsonWriter writer, T value, JsonSerializerOptions options) =>
         |        JsonSerializer.Serialize(writer, value, options.GetTypeInfo(value.GetType()));
         |}
         |""".stripMargin,
    ),
    Helper(
      "LinkMLSingle",
      """|/// <summary>Loads the values of an interface as one record.</summary>
         |internal abstract class LinkMLSingle<T, TRecord> : JsonConverter<T>
         |    where T : class
         |    where TRecord : T
         |{
         |    public override T? Read(
         |        ref Utf8JsonReader reader, global::System.Type type, JsonSerializerOptions options) =>
         |        (T?)JsonSerializer.Deserialize(ref reader, options.GetTypeInfo(typeof(TRecord)));
         |
         |    public override void Write(Utf8JsonWriter writer, T value, JsonSerializerOptions options) =>
         |        JsonSerializer.Serialize(writer, value, options.GetTypeInfo(value.GetType()));
         |}
         |""".stripMargin,
    ),
    Helper(
      "LinkMLEnum",
      """|/// <summary>Reads and writes the members of an enum as their texts in the schema.</summary>
         |internal abstract class LinkMLEnum<T>(params (T Member, string Text)[] members) : JsonConverter<T>
         |    where T : struct, global::System.Enum
         |{
         |    private readonly Dictionary<string, T> _members =
         |        members.ToDictionary(m => m.Text, m => m.Member);
         |
         |    private readonly Dictionary<T, string> _texts =
         |        members.ToDictionary(m => m.Member, m => m.Text);
         |
         |    public override T Read(
         |        ref Utf8JsonReader reader, global::System.Type type, JsonSerializerOptions options) =>
         |        reader.TokenType != JsonTokenType.String
         |            ? throw new JsonException("expected a string")
         |            : _members.TryGetValue(reader.GetString()!, out var member)
         |                ? member
         |                : throw LinkMLCheck.Unexpected(typeof(T).Name, reader.GetString()!, _members.Keys);
         |
         |    public override void Write(Utf8JsonWriter writer, T value, JsonSerializerOptions options) =>
         |        writer.WriteStringValue(
         |            _texts.TryGetValue(value, out var text)
         |                ? text
         |                : throw new JsonException($"{value} is not a member of {typeof(T).Name}"));
         |}
         |""".stripMargin,
    ),
    Helper(
      "LinkMLDict",
      """|/// <summary>
         |/// Reads and writes a dict of objects by their key slot. Loading fills in the key slot from the
         |/// dict key, and dumping leaves it out. A null entry is an object with just the key. With a
         |/// <paramref name="valueKey"/>, an entry can be just the value of that slot.
         |/// </summary>
         |internal abstract class LinkMLDict<T, TKey>(string key, bool quotedKey, string? valueKey)
         |    : JsonConverter<IReadOnlyDictionary<string, T>>
         |    where T : class
         |{
         |    public override IReadOnlyDictionary<string, T> Read(
         |        ref Utf8JsonReader reader, global::System.Type type, JsonSerializerOptions options)
         |    {
         |        if (reader.TokenType != JsonTokenType.StartObject)
         |        {
         |            throw new JsonException("expected an object of objects by key");
         |        }
         |        var items = new Dictionary<string, T>();
         |        while (reader.Read() && reader.TokenType == JsonTokenType.PropertyName)
         |        {
         |            var name = reader.GetString()!;
         |            reader.Read();
         |            var fields = WithKey(name, JsonElement.ParseValue(ref reader));
         |            items[name] = (T)fields.Deserialize(options.GetTypeInfo(typeof(T)))!;
         |        }
         |        return items;
         |    }
         |
         |    private JsonObject WithKey(string name, JsonElement entry)
         |    {
         |        var fields = entry.ValueKind switch
         |        {
         |            JsonValueKind.Object => JsonObject.Create(entry)!,
         |            JsonValueKind.Null => new JsonObject(),
         |            JsonValueKind.Array when valueKey is not null =>
         |                new JsonObject { [valueKey] = JsonArray.Create(entry) },
         |            _ when valueKey is not null => new JsonObject { [valueKey] = JsonValue.Create(entry) },
         |            _ => throw new JsonException($"expected an object for \"{name}\""),
         |        };
         |        try
         |        {
         |            if (fields.TryGetPropertyValue(key, out var own) && (own is null || !IsKey(name, own.ToString())))
         |            {
         |                throw new JsonException($"the entry \"{name}\" has another {key}");
         |            }
         |            fields[key] = Key(name);
         |        }
         |        catch (global::System.ArgumentException e)
         |        {
         |            throw new JsonException($"the entry \"{name}\" has a key twice", e);
         |        }
         |        return fields;
         |    }
         |
         |    private JsonNode? Key(string text) => quotedKey ? text : JsonNode.Parse(text);
         |
         |    /// <summary>Returns whether a value of the key slot is the dict key, like 1 and 1.0.</summary>
         |    private bool IsKey(string name, string own) => name == own
         |        || EqualityComparer<TKey>.Default.Equals(Key(name).Deserialize<TKey>(), Key(own).Deserialize<TKey>());
         |
         |    public override void Write(
         |        Utf8JsonWriter writer, IReadOnlyDictionary<string, T> value, JsonSerializerOptions options)
         |    {
         |        writer.WriteStartObject();
         |        foreach (var (name, item) in value)
         |        {
         |            var fields = JsonSerializer.SerializeToNode(item, options.GetTypeInfo(typeof(T)))!.AsObject();
         |            if (fields[key]?.ToString() is { } own && !IsKey(name, own))
         |            {
         |                throw new JsonException($"the entry \"{name}\" has another {key}: {own}");
         |            }
         |            fields.Remove(key);
         |            writer.WritePropertyName(name);
         |            var bare = valueKey is not null && fields.Count == 1 ? fields[valueKey] : null;
         |            (bare is null or JsonObject ? fields : bare).WriteTo(writer, options);
         |        }
         |        writer.WriteEndObject();
         |    }
         |}
         |""".stripMargin,
    ),
    Helper(
      "LinkMLList",
      """|/// <summary>Reads and writes a list without nulls.</summary>
         |internal class LinkMLList<T> : JsonConverter<IReadOnlyList<T>>
         |{
         |    public override IReadOnlyList<T> Read(
         |        ref Utf8JsonReader reader, global::System.Type type, JsonSerializerOptions options)
         |    {
         |        if (reader.TokenType != JsonTokenType.StartArray)
         |        {
         |            throw new JsonException("expected a list");
         |        }
         |        var items = new List<T>();
         |        while (reader.Read() && reader.TokenType != JsonTokenType.EndArray)
         |        {
         |            items.Add(ReadItem(ref reader, options) ?? throw new JsonException("an item is null"));
         |        }
         |        return items;
         |    }
         |
         |    public override void Write(
         |        Utf8JsonWriter writer, IReadOnlyList<T> value, JsonSerializerOptions options)
         |    {
         |        writer.WriteStartArray();
         |        foreach (var item in value)
         |        {
         |            WriteItem(writer, item, options);
         |        }
         |        writer.WriteEndArray();
         |    }
         |
         |    protected virtual T? ReadItem(ref Utf8JsonReader reader, JsonSerializerOptions options) =>
         |        (T?)JsonSerializer.Deserialize(ref reader, options.GetTypeInfo(typeof(T)));
         |
         |    protected virtual void WriteItem(
         |        Utf8JsonWriter writer, T item, JsonSerializerOptions options) =>
         |        JsonSerializer.Serialize(writer, item, options.GetTypeInfo(typeof(T)));
         |}
         |
         |/// <summary>Reads and writes a list with the converter of its items.</summary>
         |internal sealed class LinkMLList<T, TConverter> : LinkMLList<T>
         |    where TConverter : JsonConverter<T>, new()
         |{
         |    private static readonly TConverter Converter = new();
         |
         |    protected override T? ReadItem(ref Utf8JsonReader reader, JsonSerializerOptions options) =>
         |        Converter.Read(ref reader, typeof(T), options);
         |
         |    protected override void WriteItem(
         |        Utf8JsonWriter writer, T item, JsonSerializerOptions options) =>
         |        Converter.Write(writer, item, options);
         |}
         |""".stripMargin,
    ),
    Helper(
      "LinkMLDateTime",
      """|/// <summary>
         |/// Reads a date and time with an offset. The .NET converter would use the machine's time zone
         |/// when the offset is missing.
         |/// </summary>
         |internal sealed class LinkMLDateTime : JsonConverter<global::System.DateTimeOffset>
         |{
         |    public override global::System.DateTimeOffset Read(
         |        ref Utf8JsonReader reader, global::System.Type type, JsonSerializerOptions options) =>
         |        reader.TokenType == JsonTokenType.String && LinkMLCheck.IsDateTime(reader.GetString()!)
         |            && reader.TryGetDateTimeOffset(out var value)
         |            ? value
         |            : throw new JsonException("expected a date and time with an offset");
         |
         |    public override void Write(
         |        Utf8JsonWriter writer,
         |        global::System.DateTimeOffset value,
         |        JsonSerializerOptions options) => writer.WriteStringValue(value);
         |}
         |""".stripMargin,
    ),
  )

  private val checks: Seq[Helper] = Seq(
    Helper(
      "That",
      """|internal static void That(bool condition, string key, string message)
         |{
         |    if (!condition)
         |    {
         |        throw new JsonException($"{key}: {message}");
         |    }
         |}
         |""".stripMargin,
    ),
    Helper(
      "Unexpected",
      """|internal static JsonException Unexpected(string what, string text, ICollection<string> expected)
         |{
         |    var some = string.Join(", ", expected.Take(10)) + (expected.Count > 10 ? ", ..." : "");
         |    return new($"{what} is \"{text}\", but must be one of: {some}");
         |}
         |""".stripMargin,
    ),
    Helper(
      "NotNull",
      """|internal static void NotNull(object? value, string key) =>
         |    That(value is not null, key, "must not be null");
         |""".stripMargin,
    ),
    Helper(
      "NoNulls",
      """|internal static void NoNulls(IEnumerable<object?>? items, string key, bool required = false)
         |{
         |    That(!required || items is not null, key, "must not be null");
         |    That(items is null || items.All(i => i is not null), key, "must not contain null");
         |}
         |""".stripMargin,
    ),
    Helper(
      "Length",
      """|/// <summary>The length in code points, as JSON Schema counts it.</summary>
         |internal static int Length(string text) => text.EnumerateRunes().Count();
         |""".stripMargin,
    ),
    Helper(
      "IsString",
      """|internal static bool IsString(JsonElement value) => value.ValueKind == JsonValueKind.String;
         |""".stripMargin,
    ),
    Helper(
      "IsInteger",
      """|internal static bool IsInteger(JsonElement value) =>
         |    value.ValueKind == JsonValueKind.Number && value.TryGetInt64(out _);
         |""".stripMargin,
    ),
    Helper(
      "IsTexts",
      """|/// <summary>Whether a value is a string, or an object of strings by language.</summary>
         |internal static bool IsTexts(JsonElement value) =>
         |    IsString(value) || (value.ValueKind == JsonValueKind.Object
         |        && value.EnumerateObject().Any() && value.EnumerateObject().All(p => IsString(p.Value)));
         |""".stripMargin,
    ),
    Helper(
      "Texts",
      """|internal static IEnumerable<string> Texts(JsonElement value) => IsString(value)
         |    ? [value.GetString()!]
         |    : value.EnumerateObject().Select(p => p.Value.GetString()!);
         |""".stripMargin,
    ),
    Helper(
      "Loads",
      """|internal static bool Loads<T>(JsonElement value)
         |{
         |    try
         |    {
         |        return value.Deserialize<T>() is not null;
         |    }
         |    catch (JsonException)
         |    {
         |        return false;
         |    }
         |}
         |""".stripMargin,
    ),
    Helper("IsDateTime", temporal("IsDateTime", "DateTime", dateTime)),
    Helper("IsDate", temporal("IsDate", "Date", date)),
    Helper("IsTime", temporal("IsTime", "Time", time)),
  )

  // As in RFC 3339
  private def date: String = "[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])"
  private def time: String =
    """([01][0-9]|2[0-3]):[0-5][0-9]:([0-5][0-9]|60)(\.[0-9]+)?""" +
      "([Zz]|[+-]([01][0-9]|2[0-3]):[0-5][0-9])"
  private def dateTime: String = s"$date[Tt]$time"

  private def temporal(name: String, field: String, pattern: String): String =
    s"""|private static readonly Regex $field = new(
        |    @"\\A$pattern\\z", RegexOptions.CultureInvariant);
        |
        |internal static bool $name(string text) => $field.IsMatch(text);
        |
        |internal static bool $name(JsonElement value) =>
        |    value.ValueKind == JsonValueKind.String && $name(value.GetString()!);
        |""".stripMargin
}
