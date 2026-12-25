// Package linkml validates LinkML schemas and generates code from them, with the ohi LinkML shared
// library. There is no JVM, and no process per schema.
//
// Load a schema once, then run as many generators on it as you like:
//
//	schema, err := linkml.LoadFile("model.yaml", nil)
//	if err != nil {
//		return err
//	}
//	defer schema.Close()
//	jsonSchema, err := schema.JsonSchema(nil)
//	shacl, err := schema.Shacl(&linkml.ShaclGeneratorOptions{Open: linkml.Ptr(true)})
//
// Options are pointers to structs, and nil means the defaults. In the structs, a field without a
// value also means the default.
//
// All functions and methods can be called from several goroutines at once. The calls into the
// library run one at a time.
//
// See https://linkml.ohi.dev/docs/go-bindings/ for more.
package linkml

import (
	"encoding/json"
	"errors"
	"fmt"
	"runtime"
	"sync/atomic"
)

// Ptr returns a pointer to a value, for the optional fields of the options.
func Ptr[T any](value T) *T { return &value }

// Severity is the severity of an issue in a validation report.
type Severity string

const (
	SeverityFatal   Severity = "FATAL"
	SeverityError   Severity = "ERROR"
	SeverityWarning Severity = "WARNING"
)

// Issue is one problem in a schema, as the JSON object of an issue in model/validation-report.yaml.
type Issue map[string]any

// Severity returns the severity of the issue.
func (issue Issue) Severity() Severity {
	return Severity(issue.text("severity"))
}

// Message returns the text that describes the issue. It is empty for a schema that was loaded with
// [LoadOptions.OmitMessages].
func (issue Issue) Message() string {
	return issue.text("message")
}

func (issue Issue) text(key string) string {
	text, _ := issue[key].(string)
	return text
}

// Report is what linting a schema found, as the JSON object of a SchemaValidationReport in
// model/validation-report.yaml.
type Report map[string]any

// Issues returns the issues in the report that have one of the severities, or all issues if there
// are no arguments.
func (report Report) Issues(severities ...Severity) []Issue {
	all, _ := report["issues"].([]any)
	var issues []Issue
	for _, item := range all {
		object, _ := item.(map[string]any)
		issue := Issue(object)
		matches := len(severities) == 0
		for _, severity := range severities {
			matches = matches || issue.Severity() == severity
		}
		if matches {
			issues = append(issues, issue)
		}
	}
	return issues
}

// LoadError is the error for a schema with problems that stop it from loading.
type LoadError struct {
	// Report has the problems.
	Report Report
}

func (err *LoadError) Error() string {
	if issues := err.Report.Issues(); len(issues) > 0 && issues[0].Message() != "" {
		return "could not load the schema: " + issues[0].Message()
	}
	return "could not load the schema, and the report doesn't have the reason"
}

// ConversionError is the error for a schema that can't be written in a format, or a document that
// can't be imported as a schema, for a reason that you can fix.
type ConversionError struct {
	Issue Issue
}

func (err *ConversionError) Error() string {
	for _, key := range []string{"message", "reason"} {
		if text := err.Issue.text(key); text != "" {
			return text
		}
	}
	return "the conversion failed"
}

// LoadOptions has the options for loading a schema. Not all of them work with every function.
type LoadOptions struct {
	// OmitMessages leaves out the message and details of each issue in the report.
	OmitMessages bool
	// ImportMap is the location to load each import from, such as "deps/units/" for
	// "https://example.org/units/". Keys are full URIs, paths or CURIEs. CURIE imports and CURIE
	// keys are expanded with the prefixes of the schema that has the import before they are
	// matched. A key that ends with "/", "#" or, for a CURIE, ":" matches every import that starts
	// with it. A relative location is relative to the current directory, or for [LoadPath] a key of
	// Imports.
	ImportMap map[string]string
	// Imports is the YAML text of schemas by their location. These schemas are not read from disk.
	//
	// For [LoadFile], locations are written as in ImportMap. For [LoadString], they are file names,
	// and must include everything that the schema imports unless BaseDir is set. For [LoadPath],
	// they are import paths as seen from the root schema, and include the root.
	Imports map[string]string
	// BaseDir is the directory that [LoadString] reads the relative imports of the schema from.
	// Schemas that are not in Imports are then read from disk, and the keys of Imports are
	// locations as for [LoadFile]. The other functions return an error if it is set.
	BaseDir string
}

var errBaseDir = errors.New("LoadOptions.BaseDir only works with LoadString")

// json returns the options as the library reads them.
func (options *LoadOptions) json(readFiles bool) (*string, error) {
	fields := map[string]any{"infer_messages": !options.OmitMessages}
	if len(options.ImportMap) > 0 {
		fields["import_map"] = options.ImportMap
	}
	if options.BaseDir != "" {
		fields["base_dir"] = options.BaseDir
	}
	if readFiles || options.BaseDir != "" {
		fields["read_files"] = true
	}
	return optionsJSON(fields)
}

// LoadFile loads a schema from the file system. It also reads the imports from disk, except those
// in [LoadOptions.Imports].
//
// Imports resolve as in the ohi command line: relative ones from the directory of the schema that
// has the import, and "linkml:" ones from the metamodel in the library.
func LoadFile(path string, options *LoadOptions) (*Schema, error) {
	if options == nil {
		options = &LoadOptions{}
	}
	if options.BaseDir != "" {
		return nil, errBaseDir
	}
	if len(options.Imports) > 0 {
		return load(&path, nil, options, true)
	}
	text, err := options.json(false)
	if err != nil {
		return nil, err
	}
	out, err := call(func() result { return loadFile(path, text) }, path)
	if err != nil {
		return nil, err
	}
	return newSchema(out)
}

// LoadString loads a schema from YAML text, with the schemas in [LoadOptions.Imports] as its
// imports.
//
// The schema has no path. If one of its imports imports it back by file name, a second copy is
// loaded. Use [LoadPath] for such a schema.
func LoadString(schema string, options *LoadOptions) (*Schema, error) {
	return load(nil, &schema, options, false)
}

// LoadPath loads a schema from [LoadOptions.Imports], by its path there.
//
// Unlike with [LoadString], imports can import the root schema back. The ".yaml" and ".yml"
// extensions are optional and interchangeable, and each schema is loaded only once, even if it is
// imported with different relative paths.
func LoadPath(path string, options *LoadOptions) (*Schema, error) {
	if options != nil && options.BaseDir != "" {
		return nil, errBaseDir
	}
	return load(&path, nil, options, false)
}

func load(path, schema *string, options *LoadOptions, readFiles bool) (*Schema, error) {
	if options == nil {
		options = &LoadOptions{}
	}
	text, err := options.json(readFiles)
	if err != nil {
		return nil, err
	}
	names := make([]string, 0, len(options.Imports))
	bodies := make([]string, 0, len(options.Imports))
	for name, body := range options.Imports {
		names = append(names, name)
		bodies = append(bodies, body)
	}
	inputs := append(append([]string{}, names...), bodies...)
	for _, input := range []*string{path, schema} {
		if input != nil {
			inputs = append(inputs, *input)
		}
	}
	out, err := call(func() result { return loadString(path, schema, names, bodies, text) }, inputs...)
	if err != nil {
		return nil, err
	}
	return newSchema(out)
}

// loadImported calls a function that imports a document and loads the schema that it describes.
// The options named in ignored only affect the text of a schema, so they are left out.
func loadImported(function, document string, options any, ignored ...string) (*Schema, error) {
	text, err := optionsJSON(options)
	if err != nil {
		return nil, err
	}
	if text != nil {
		var fields map[string]json.RawMessage
		if err := json.Unmarshal([]byte(*text), &fields); err != nil {
			return nil, err
		}
		for _, name := range ignored {
			delete(fields, name)
		}
		if text, err = optionsJSON(fields); err != nil {
			return nil, err
		}
	}
	out, err := call(func() result { return loadDocument(function, document, text) }, document)
	if err != nil {
		return nil, err
	}
	schema, err := newSchema(out)
	if err != nil {
		return nil, err
	}
	schema.notImported = map[string]any{}
	if err := parse(function, out.extra, &schema.notImported); err != nil {
		schema.Close()
		return nil, err
	}
	return schema, nil
}

// BuildInfo returns the version of the library and how it was built, as the JSON object of a
// BuildInfo in model/build-info.yaml. The version is in "linkml_scala_version".
func BuildInfo() (map[string]any, error) {
	out, err := call(buildInfo)
	if err != nil {
		return nil, err
	}
	var info map[string]any
	err = parse("linkml_build_info", out.text, &info)
	return info, err
}

// Schema is a loaded LinkML schema, with its imports.
//
// Loading a schema takes the most time, so the library keeps the loaded schema and every generator
// uses it. Close releases it. A schema that is never closed is released some time after your code
// no longer uses it.
type Schema struct {
	handle      atomic.Int64
	release     runtime.Cleanup
	report      Report
	notImported map[string]any
}

// newSchema makes a schema of the result of loading one. The handle is 0 for a schema with fatal
// problems.
func newSchema(out result) (*Schema, error) {
	schema := &Schema{report: Report{}}
	if err := parse("loading", out.report, &schema.report); err != nil {
		if out.handle != 0 {
			release(out.handle)
		}
		return nil, err
	}
	if out.handle == 0 {
		return nil, &LoadError{Report: schema.report}
	}
	schema.handle.Store(out.handle)
	// In a goroutine, because a cleanup that waits for the library would block the others
	schema.release = runtime.AddCleanup(schema, func(handle int64) { go release(handle) }, out.handle)
	return schema, nil
}

// Close releases the schema. Closing it again does nothing. The error is always nil.
func (schema *Schema) Close() error {
	if handle := schema.handle.Swap(0); handle != 0 {
		schema.release.Stop()
		release(handle)
	}
	return nil
}

// Report returns what linting found when the schema was loaded. A schema with errors and warnings
// still loads: only fatal problems stop it.
func (schema *Schema) Report() Report { return schema.report }

// NotImported returns what could not be imported, for a schema from [LoadOwl], [LoadOssie],
// [LoadNeo4jOntology] or [LoadShacl], as the JSON object of a NotImported in model/converter. It
// returns nil for a schema loaded from LinkML.
func (schema *Schema) NotImported() map[string]any { return schema.notImported }

// Lint checks the schema again and returns the report, with messages. [Schema.Report] is the same,
// unless the schema was loaded with [LoadOptions.OmitMessages].
func (schema *Schema) Lint() (Report, error) {
	var report Report
	err := schema.json("linkml_lint", map[string]any{"infer_messages": true}, &report)
	return report, err
}

// Serialize returns the schema as it was loaded, as YAML or JSON, without its imports merged in.
func (schema *Schema) Serialize(options *SerializeOptions) (string, error) {
	return schema.document("linkml_serialize", options)
}

// document calls a function that returns a document, such as a generator.
func (schema *Schema) document(function string, options any) (string, error) {
	out, err := schema.generate(function, options, false)
	if err != nil {
		return "", err
	}
	return *out.text, nil
}

// documentWithWarnings calls a generator that also returns what it could not express.
func (schema *Schema) documentWithWarnings(function string, options any) (*GeneratedDocument, error) {
	out, err := schema.generate(function, options, true)
	if err != nil {
		return nil, err
	}
	generated := &GeneratedDocument{Document: *out.text}
	return generated, parse(function, out.extra, &generated.Warnings)
}

// json calls a function that returns JSON, and loads it.
func (schema *Schema) json(function string, options any, to any) error {
	text, err := schema.document(function, options)
	if err != nil {
		return err
	}
	return parse(function, &text, to)
}

func (schema *Schema) generate(function string, options any, warnings bool) (result, error) {
	text, err := optionsJSON(options)
	if err != nil {
		return result{}, err
	}
	handle := schema.handle.Load()
	if handle == 0 {
		return result{}, errors.New("the schema is closed")
	}
	out, err := call(func() result { return generate(function, handle, text, warnings) })
	// The schema must not be released before the call ends
	runtime.KeepAlive(schema)
	if err == nil && out.text == nil {
		err = fmt.Errorf("%s failed without a message", function)
	}
	return out, err
}

// optionsJSON returns options as JSON, or nil for the defaults.
func optionsJSON(options any) (*string, error) {
	data, err := json.Marshal(options)
	if err != nil {
		return nil, fmt.Errorf("invalid options: %w", err)
	}
	text := string(data)
	if text == "null" {
		return nil, nil
	}
	return &text, nil
}

// parse loads the JSON that a function returned. Without JSON, the value stays as it is.
func parse(function string, text *string, to any) error {
	if text == nil || *text == "" {
		return nil
	}
	if err := json.Unmarshal([]byte(*text), to); err != nil {
		return fmt.Errorf("%s returned invalid JSON: %w", function, err)
	}
	return nil
}
