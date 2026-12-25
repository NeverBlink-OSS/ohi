package eu.neverblink.linkml.generator.go

import scala.collection.mutable

/** The Go functions that the generated code calls. A file has only the ones that it uses. */
private[go] enum GoRuntime(val name: String, val imports: Seq[String], val code: String) {
  case Object
      extends GoRuntime(
        "linkmlObject",
        Seq("encoding/json", "fmt", "maps", "slices"),
        """|// linkmlObject is a JSON object that is being loaded. It keeps the first error.
           |type linkmlObject struct {
           |	fields map[string]json.RawMessage
           |	err    error
           |}
           |
           |func linkmlParse(data []byte) *linkmlObject {
           |	object := &linkmlObject{}
           |	object.err = json.Unmarshal(data, &object.fields)
           |	if object.err == nil && object.fields == nil {
           |		object.err = fmt.Errorf("expected an object, got null")
           |	}
           |	return object
           |}
           |
           |// linkmlField loads the value of a key. A null value counts as a missing one.
           |func linkmlField[T any](object *linkmlObject, key string, required bool, to *T, load func([]byte) (T, error)) {
           |	data := object.fields[key]
           |	delete(object.fields, key)
           |	if object.err != nil {
           |		return
           |	}
           |	if data == nil || string(data) == "null" {
           |		if required {
           |			object.err = fmt.Errorf("%s: missing a value", key)
           |		}
           |		return
           |	}
           |	value, err := load(data)
           |	if err != nil {
           |		object.err = fmt.Errorf("%s: %w", key, err)
           |		return
           |	}
           |	*to = value
           |}
           |
           |// done returns the first error, or an error if there are keys that were not loaded.
           |func (object *linkmlObject) done() error {
           |	if object.err != nil || len(object.fields) == 0 {
           |		return object.err
           |	}
           |	return fmt.Errorf("unknown key %q", slices.Min(slices.Collect(maps.Keys(object.fields))))
           |}
           |""".stripMargin,
      )

  case Value
      extends GoRuntime(
        "linkmlValue",
        Seq("bytes", "encoding/json", "fmt"),
        """|// linkmlValue loads one value. Numbers in a value of type any are loaded as json.Number.
           |func linkmlValue[T any](data []byte) (T, error) {
           |	var value T
           |	if string(data) == "null" {
           |		return value, fmt.Errorf("expected a value, got null")
           |	}
           |	var err error
           |	switch to := any(&value).(type) {
           |	case json.Unmarshaler:
           |		err = to.UnmarshalJSON(data)
           |	case *any:
           |		decoder := json.NewDecoder(bytes.NewReader(data))
           |		decoder.UseNumber()
           |		err = decoder.Decode(to)
           |	default:
           |		err = json.Unmarshal(data, to)
           |	}
           |	return value, err
           |}
           |""".stripMargin,
      )

  case Pointer
      extends GoRuntime(
        "linkmlPointer",
        Nil,
        """|// linkmlPointer loads a value and returns a pointer to it.
           |func linkmlPointer[T any](load func([]byte) (T, error)) func([]byte) (*T, error) {
           |	return func(data []byte) (*T, error) {
           |		value, err := load(data)
           |		return &value, err
           |	}
           |}
           |""".stripMargin,
      )

  case List
      extends GoRuntime(
        "linkmlList",
        Seq("encoding/json", "fmt"),
        """|// linkmlList loads a list.
           |func linkmlList[T any](load func([]byte) (T, error)) func([]byte) ([]T, error) {
           |	return func(data []byte) ([]T, error) {
           |		var items []json.RawMessage
           |		if err := json.Unmarshal(data, &items); err != nil {
           |			return nil, err
           |		}
           |		if items == nil {
           |			return nil, fmt.Errorf("expected a list, got null")
           |		}
           |		values := make([]T, len(items))
           |		for i, item := range items {
           |			value, err := load(item)
           |			if err != nil {
           |				return nil, fmt.Errorf("item %d: %w", i, err)
           |			}
           |			values[i] = value
           |		}
           |		return values, nil
           |	}
           |}
           |""".stripMargin,
      )

  case Decimal
      extends GoRuntime(
        "linkmlDecimal",
        Seq("encoding/json", "fmt"),
        """|// linkmlDecimal loads a number and keeps all of its digits. A json.Number would also accept a
           |// number in quotes.
           |func linkmlDecimal(data []byte) (json.Number, error) {
           |	var value json.Number
           |	if data[0] == '"' || string(data) == "null" {
           |		return value, fmt.Errorf("expected a number, got %.100s", data)
           |	}
           |	err := json.Unmarshal(data, &value)
           |	return value, err
           |}
           |""".stripMargin,
      )

  case Enum
      extends GoRuntime(
        "linkmlEnum",
        Seq("encoding/json", "fmt", "slices"),
        """|// linkmlEnum loads a string that must be one of the values.
           |func linkmlEnum[T ~string](data []byte, to *T, values ...T) error {
           |	var text *string
           |	if err := json.Unmarshal(data, &text); err != nil {
           |		return err
           |	}
           |	if text == nil || !slices.Contains(values, T(*text)) {
           |		return fmt.Errorf("%.100s is not a value of %T", data, *to)
           |	}
           |	*to = T(*text)
           |	return nil
           |}
           |""".stripMargin,
      )

  case Designator
      extends GoRuntime(
        "linkmlDesignator",
        Seq("encoding/json", "fmt"),
        """|// linkmlDesignator returns the type designator of an object.
           |func linkmlDesignator(data []byte, key string) (string, error) {
           |	var fields map[string]json.RawMessage
           |	if err := json.Unmarshal(data, &fields); err != nil {
           |		return "", err
           |	}
           |	var value *string
           |	if err := json.Unmarshal(fields[key], &value); err != nil || value == nil {
           |		return "", fmt.Errorf("%s: expected a string that gives the type", key)
           |	}
           |	return *value, nil
           |}
           |""".stripMargin,
      )

  case Type
      extends GoRuntime(
        "linkmlType",
        Seq("fmt", "slices"),
        """|// linkmlType checks a type designator, and sets a missing one.
           |func linkmlType(key string, to *string, values ...string) error {
           |	if *to == "" {
           |		*to = values[len(values)-1]
           |	}
           |	if !slices.Contains(values, *to) {
           |		return fmt.Errorf("%s: %q is not one of %q", key, *to, values)
           |	}
           |	return nil
           |}
           |""".stripMargin,
      )

  case Default
      extends GoRuntime(
        "linkmlDefault",
        Nil,
        """|// linkmlDefault sets a value that was left out.
           |func linkmlDefault[T any](to **T, value T) {
           |	if *to == nil {
           |		*to = &value
           |	}
           |}
           |""".stripMargin,
      )

  case LoadDict
      extends GoRuntime(
        "linkmlLoadDict",
        Seq("encoding/json", "fmt"),
        """|// linkmlLoadDict loads a dict of objects by their key slot, and sets the key slot of each object.
           |// A null entry is an object with only the key. If there is a value slot, an entry can also be
           |// just the value of that slot.
           |func linkmlLoadDict[T any](data []byte, key string, quoted bool, value string, load func([]byte) (T, error)) (map[string]T, error) {
           |	var entries map[string]json.RawMessage
           |	if err := json.Unmarshal(data, &entries); err != nil {
           |		return nil, err
           |	}
           |	if entries == nil {
           |		return nil, fmt.Errorf("expected an object, got null")
           |	}
           |	values := make(map[string]T, len(entries))
           |	for name, entry := range entries {
           |		loaded, err := linkmlLoadEntry(name, entry, key, quoted, value, load)
           |		if err != nil {
           |			return nil, fmt.Errorf("entry %q: %w", name, err)
           |		}
           |		values[name] = loaded
           |	}
           |	return values, nil
           |}
           |
           |func linkmlLoadEntry[T any](name string, entry []byte, key string, quoted bool, value string, load func([]byte) (T, error)) (T, error) {
           |	var none T
           |	fields := map[string]json.RawMessage{}
           |	switch {
           |	case string(entry) == "null":
           |	case value != "" && entry[0] != '{':
           |		fields[value] = entry
           |	default:
           |		if err := json.Unmarshal(entry, &fields); err != nil {
           |			return none, err
           |		}
           |	}
           |	id := []byte(name)
           |	if quoted {
           |		id, _ = json.Marshal(name)
           |	}
           |	if own, ok := fields[key]; ok {
           |		text := string(own)
           |		if quoted && json.Unmarshal(own, &text) != nil || text != name {
           |			return none, fmt.Errorf("%s is %.100s, but must be the key of the entry", key, own)
           |		}
           |	}
           |	fields[key] = id
           |	object, err := json.Marshal(fields)
           |	if err != nil {
           |		return none, err
           |	}
           |	return load(object)
           |}
           |""".stripMargin,
      )

  case DumpDict
      extends GoRuntime(
        "linkmlDumpDict",
        Seq("encoding/json"),
        """|// linkmlDumpDict writes a dict without the key slot of each object. An object with only the value
           |// slot is written as that value.
           |func linkmlDumpDict[T any](values map[string]T, key string, value string) ([]byte, error) {
           |	entries := make(map[string]any, len(values))
           |	for name, object := range values {
           |		data, err := json.Marshal(object)
           |		if err != nil {
           |			return nil, err
           |		}
           |		var fields map[string]json.RawMessage
           |		if err := json.Unmarshal(data, &fields); err != nil {
           |			return nil, err
           |		}
           |		delete(fields, key)
           |		entries[name] = fields
           |		if bare, ok := fields[value]; ok && len(fields) == 1 && value != "" && bare[0] != '{' {
           |			entries[name] = bare
           |		}
           |	}
           |	return json.Marshal(entries)
           |}
           |""".stripMargin,
      )
}

private[go] object GoRuntime {

  /** The functions that one file uses. */
  final class Used {
    private val used = mutable.HashSet.empty[GoRuntime]

    /** Adds a function to the file and returns its name. */
    def apply(function: GoRuntime): String = {
      used += function
      function.name
    }

    def functions: Seq[GoRuntime] = GoRuntime.values.toSeq.filter(used)
  }
}
