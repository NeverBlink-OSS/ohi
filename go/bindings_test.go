package linkml_test

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"testing"

	"github.com/NeverBlink-OSS/ohi-go/linkml"
)

// These tests check the bindings, not the generators: that every call reaches the library, and
// that results and errors come back. `./mill-native nativelib.native.goTest` runs them.

// yaml is a small schema with a body, which can use the types of linkml:types.
func yaml(name, body string) string {
	imports := "imports:\n  - linkml:types\n"
	if strings.Contains(body, "imports:") {
		imports = ""
	}
	return fmt.Sprintf(
		"id: https://example.org/%s\nname: %s\n%sdefault_range: string\n%s", name, name, imports, body,
	)
}

var person = yaml("person", `
classes:
  Person:
    tree_root: true
    attributes:
      name:
        required: true
      pet:
        range: Animal
  Animal:
    attributes:
      species:
`)

var shapes = yaml("shapes", `
classes:
  Square:
    attributes:
      side:
`)

// drawing is a schema that imports another one.
func drawing(imported string) string {
	return yaml("root", `
prefixes:
  shapes: https://example.org/shapes/
imports:
  - linkml:types
  - `+imported+`
classes:
  Drawing:
    attributes:
      shape:
        range: Square
`)
}

const ossie = `version: 0.3.0.dev0
name: flights
ontology:
  - concept: Airport
    type: EntityType
    identify_by: [code]
    relationships:
      - name: code
        roles: [{concept: String}]
        multiplicity: OneToOne
        verbalizes: ['{Airport} is identified by {String}']
`

const owl = `<https://example.org/Person> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Class> .
<https://example.org/name> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#DatatypeProperty> .
<https://example.org/name> <http://www.w3.org/2000/01/rdf-schema#domain> <https://example.org/Person> .
<https://example.org/name> <http://www.w3.org/2000/01/rdf-schema#range> <http://www.w3.org/2001/XMLSchema#string> .
<https://example.org/name> <http://www.w3.org/2002/07/owl#propertyChainAxiom> _:list .
`

// must returns a value, or stops the test.
func must[T any](value T, err error) func(*testing.T) T {
	return func(t *testing.T) T {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		return value
	}
}

func load(t *testing.T, schema string) *linkml.Schema {
	t.Helper()
	loaded := must(linkml.LoadString(schema, nil))(t)
	t.Cleanup(func() { loaded.Close() })
	return loaded
}

func contains(t *testing.T, text string, parts ...string) {
	t.Helper()
	for _, part := range parts {
		if !strings.Contains(text, part) {
			t.Errorf("%q is not in %.2000s", part, text)
		}
	}
}

// loadReport returns the report of a schema that did not load.
func loadReport(t *testing.T, schema *linkml.Schema, err error) linkml.Report {
	t.Helper()
	var failure *linkml.LoadError
	if !errors.As(err, &failure) {
		t.Fatalf("expected a LoadError, got %v, %v", schema, err)
	}
	return failure.Report
}

func text(t *testing.T, value any) string {
	t.Helper()
	return string(must(json.Marshal(value))(t))
}

// Loading

func TestLoadString(t *testing.T) {
	schema := load(t, person)
	if fatal := schema.Report().Issues(linkml.SeverityFatal); len(fatal) != 0 {
		t.Error(fatal)
	}
	contains(t, must(schema.JsonSchema(nil))(t), "Person")
}

func TestLoadFile(t *testing.T) {
	repo := os.Getenv("LINKML_SCALA_REPO")
	if repo == "" {
		repo = ".."
	}
	path := must(filepath.Abs(filepath.Join(repo, "tests/resources/models/basic/model.yaml")))(t)
	schema := must(linkml.LoadFile(path, nil))(t)
	defer schema.Close()
	contains(t, must(schema.JsonSchema(nil))(t), "SomeClass")
	if id := schema.Report()["validation_run_id"]; id != path {
		t.Errorf("the report is of %v", id)
	}
}

func TestMissingFile(t *testing.T) {
	schema, err := linkml.LoadFile("no-such-schema.yaml", nil)
	if err == nil {
		t.Fatal(schema)
	}
	contains(t, err.Error(), "no-such-schema.yaml")
}

func TestLoadStringResolvesImportsFromTheMap(t *testing.T) {
	for _, name := range []string{"shapes.yaml", "shapes"} {
		options := &linkml.LoadOptions{Imports: map[string]string{name: shapes}}
		schema := must(linkml.LoadString(drawing("shapes"), options))(t)
		contains(t, must(schema.JsonSchema(nil))(t), "Drawing", "Square")
		schema.Close()
	}
}

func TestLoadPathWithAnImportCycle(t *testing.T) {
	other := yaml("other", `
imports:
  - linkml:types
  - root
classes:
  Square:
    attributes:
      side:
`)
	schema := must(linkml.LoadPath("root.yaml", &linkml.LoadOptions{
		Imports: map[string]string{"root.yaml": drawing("other"), "other.yaml": other},
	}))(t)
	defer schema.Close()
	contains(t, must(schema.JsonSchema(nil))(t), "Drawing")
}

func TestBaseDirOnlyWorksWithLoadString(t *testing.T) {
	options := &linkml.LoadOptions{BaseDir: t.TempDir()}
	for _, load := range []func(string, *linkml.LoadOptions) (*linkml.Schema, error){
		linkml.LoadFile, linkml.LoadPath,
	} {
		if schema, err := load("root.yaml", options); err == nil {
			t.Error(schema)
		} else {
			contains(t, err.Error(), "BaseDir only works with LoadString")
		}
	}
}

func TestMissingImport(t *testing.T) {
	schema, err := linkml.LoadString(drawing("nowhere"), nil)
	contains(t, text(t, loadReport(t, schema, err)), "nowhere")
}

func TestImportMap(t *testing.T) {
	for key, location := range map[string]string{
		"https://example.org/shapes/core": "deps/core.yaml",
		"shapes:core":                     "deps/core.yaml",
		"shapes:":                         "deps",
	} {
		schema := must(linkml.LoadPath("root.yaml", &linkml.LoadOptions{
			Imports: map[string]string{
				"root.yaml": drawing("shapes:core"), "deps/core.yaml": shapes,
			},
			ImportMap: map[string]string{key: location},
		}))(t)
		contains(t, must(schema.JsonSchema(nil))(t), "Square")
		schema.Close()
	}
}

func TestLoadFileWithImportsFromMemory(t *testing.T) {
	dir := t.TempDir()
	root := filepath.Join(dir, "root.yaml")
	if err := os.WriteFile(root, []byte(drawing("core")), 0o600); err != nil {
		t.Fatal(err)
	}
	schema, err := linkml.LoadFile(root, nil)
	loadReport(t, schema, err)
	schema = must(linkml.LoadFile(root, &linkml.LoadOptions{
		Imports: map[string]string{filepath.Join(dir, "core.yaml"): shapes},
	}))(t)
	defer schema.Close()
	contains(t, must(schema.JsonSchema(nil))(t), "Square")
}

func TestBaseDir(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "core.yaml"), []byte(shapes), 0o600); err != nil {
		t.Fatal(err)
	}
	schema, err := linkml.LoadString(drawing("core"), nil)
	loadReport(t, schema, err)
	schema = must(linkml.LoadString(drawing("core"), &linkml.LoadOptions{BaseDir: dir}))(t)
	defer schema.Close()
	contains(t, must(schema.JsonSchema(nil))(t), "Square")
}

func TestFatalProblems(t *testing.T) {
	schema, err := linkml.LoadString(yaml("broken", `
classes:
  Thing:
    attributes:
      x:
        range: NoSuchThing
`), nil)
	report := loadReport(t, schema, err)
	issues := report.Issues()
	if len(issues) == 0 || len(report.Issues(linkml.SeverityFatal)) != len(issues) {
		t.Errorf("issues: %v", issues)
	}
	contains(t, err.Error(), "could not load the schema: ", "NoSuchThing")
}

func TestInvalidYAML(t *testing.T) {
	schema, err := linkml.LoadString("this: is: not: a: schema:", nil)
	loadReport(t, schema, err)
}

func TestNULCharacter(t *testing.T) {
	if schema, err := linkml.LoadString("id: \x00", nil); err == nil {
		t.Error(schema)
	} else {
		contains(t, err.Error(), "NUL")
	}
}

// Importers

func TestLoadOssie(t *testing.T) {
	schema := must(linkml.LoadOssie(ossie, nil))(t)
	defer schema.Close()
	want := map[string]any{"warnings": []any{}, "report": map[string]any{"warnings": []any{}}}
	if got := schema.NotImported(); !reflect.DeepEqual(got, want) {
		t.Errorf("not imported: %v", got)
	}
	contains(t, must(schema.Ossie(nil))(t), "concept: Airport")
	contains(t, must(schema.Serialize(nil))(t), "- linkml:types")
	options := &linkml.SerializeOptions{Format: linkml.JsonOutputFormatJson}
	var serialized map[string]any
	if err := json.Unmarshal([]byte(must(schema.Serialize(options))(t)), &serialized); err != nil {
		t.Fatal(err)
	}
	if serialized["name"] != "flights" {
		t.Errorf("name: %v", serialized["name"])
	}
}

func TestLoadOwl(t *testing.T) {
	schema := must(linkml.LoadOwl(owl, &linkml.OwlImporterOptions{InputFormat: linkml.RdfFormatNt}))(t)
	defer schema.Close()
	if warnings, _ := schema.NotImported()["warnings"].([]any); len(warnings) == 0 {
		t.Errorf("not imported: %v", schema.NotImported())
	}
	contains(t, must(schema.Shacl(nil))(t), "sh:path")
}

func TestDocumentThatIsNotAnOntology(t *testing.T) {
	schema, err := linkml.LoadOssie("- not\n- an ontology\n", nil)
	var failure *linkml.ConversionError
	if !errors.As(err, &failure) {
		t.Fatalf("expected a ConversionError, got %v, %v", schema, err)
	}
	contains(t, err.Error(), "Not a readable Ossie ontology")
}

func TestSchemaFromLinkMLHasNothingNotImported(t *testing.T) {
	if notImported := load(t, person).NotImported(); notImported != nil {
		t.Error(notImported)
	}
}

func TestBuildInfo(t *testing.T) {
	info := must(linkml.BuildInfo())(t)
	if info["platform"] != "SCALA_NATIVE" || info["linkml_scala_version"] == "" {
		t.Error(info)
	}
}

// Generators

func TestJsonSchemaOptions(t *testing.T) {
	schema := load(t, person)
	contains(t, must(schema.JsonSchema(nil))(t), `"$ref": "#/$defs/Person"`)
	contains(
		t,
		must(schema.JsonSchema(&linkml.JsonSchemaGeneratorOptions{
			Open: linkml.Ptr(true), TreeRoot: linkml.Ptr("Animal"),
		}))(t),
		`"$ref": "#/$defs/Animal"`, `"additionalProperties": true`,
	)
}

func TestEnumOption(t *testing.T) {
	schema := load(t, person)
	contains(t, must(schema.Shacl(nil))(t), "a sh:NodeShape", "sh:closed true")
	options := &linkml.ShaclGeneratorOptions{Format: linkml.RdfFormatNt}
	for _, line := range strings.Split(strings.TrimSpace(must(schema.Shacl(options))(t)), "\n") {
		if !strings.HasSuffix(line, ".") {
			t.Errorf("not N-Triples: %s", line)
		}
	}
}

func TestWarningsOfAGenerator(t *testing.T) {
	schema := load(t, yaml("warns", `
classes:
  Thing:
    tree_root: true
    attributes:
      dropped:
        alias: "nope:dropped"
`))
	generated := must(schema.JsonldContextWithWarnings(nil))(t)
	if document := must(schema.JsonldContext(nil))(t); generated.Document != document {
		t.Errorf("got %s, want %s", generated.Document, document)
	}
	want := []linkml.GeneratorWarning{
		{Kind: "Key that isn't a valid term", Places: []string{"Thing.dropped ('nope:dropped')"}},
	}
	if !reflect.DeepEqual(generated.Warnings, want) {
		t.Errorf("warnings: %+v", generated.Warnings)
	}
}

func TestEveryOtherGenerator(t *testing.T) {
	schema := load(t, person)
	contains(t, must(schema.Rdfs(nil))(t), "a rdfs:Class")
	contains(t, must(schema.Linkml(nil))(t), "attributes:")
	contains(t, must(schema.Graphql(nil))(t), "type Person")
	contains(t, must(schema.Typescript(nil))(t), "export interface Person {")
	contains(t, must(schema.Pydantic(nil))(t), "class Person(LinkMLModel):")
	contains(t, must(schema.Kotlin(nil))(t), "data class Person(")
	contains(t, must(schema.Go(nil))(t), "type Person struct {")
	contains(t, must(schema.Owl(nil))(t), "a owl:Class")
	contains(t, must(schema.ErDiagram(nil))(t), "string? species")
	contains(t, must(schema.Ossie(nil))(t), "concept: Person")
	contains(t, must(schema.Translation(nil))(t), "Person")
	contains(t, must(schema.Neo4jOntology(nil))(t), "Person")
	contains(t, text(t, must(schema.Stats(nil))(t)), `"classes":{"count":2`)
}

func TestGeneratorsWithSeveralFiles(t *testing.T) {
	schema := load(t, person)
	contains(t, must(schema.Frictionless(nil))(t)["datapackage.json"], "resources")
	contains(t, must(schema.Docs(nil))(t)["index.md"], "Person")
	contains(t, must(schema.Okf(nil))(t)["classes/person.md"], "Person")
	scala := &linkml.ScalaGeneratorOptions{Package: linkml.Ptr("com.example.model")}
	contains(t, must(schema.Scala(scala))(t)["Person.scala"], "package com.example.model")
	java := &linkml.JavaGeneratorOptions{Package: linkml.Ptr("com.example.model")}
	contains(t, must(schema.Java(java))(t)["Person.java"], "public class Person {")
	rust := &linkml.RustGeneratorOptions{CrateName: linkml.Ptr("people")}
	contains(t, must(schema.Rust(rust))(t)["src/lib.rs"], "pub struct Person {")
}

func TestInvalidOption(t *testing.T) {
	document, err := load(t, person).Go(&linkml.GoGeneratorOptions{Package: linkml.Ptr("a-b")})
	if err == nil {
		t.Fatal(document)
	}
	contains(t, err.Error(), "Invalid Go package name 'a-b'")
}

func TestLint(t *testing.T) {
	rootless := yaml("rootless", "\nclasses:\n  Thing:\n    attributes:\n      name:\n")
	schema := load(t, rootless)
	warnings := schema.Report().Issues(linkml.SeverityWarning)
	if len(warnings) == 0 || warnings[0].Message() == "" {
		t.Errorf("warnings: %v", warnings)
	}
	terse := must(linkml.LoadString(rootless, &linkml.LoadOptions{OmitMessages: true}))(t)
	defer terse.Close()
	issues := terse.Report().Issues()
	if len(issues) == 0 || issues[0].Message() != "" {
		t.Errorf("issues without messages: %v", issues)
	}
	if report := must(terse.Lint())(t); !reflect.DeepEqual(report, schema.Report()) {
		t.Errorf("got %v, want %v", report, schema.Report())
	}
}

// Closing

func TestClosedSchema(t *testing.T) {
	schema := must(linkml.LoadString(person, nil))(t)
	for range 2 {
		if err := schema.Close(); err != nil {
			t.Error(err)
		}
	}
	if _, err := schema.JsonSchema(nil); err == nil || err.Error() != "the schema is closed" {
		t.Error(err)
	}
}

// Text and goroutines

func TestManyGoroutines(t *testing.T) {
	want := must(load(t, person).JsonSchema(nil))(t)
	shared := load(t, person)
	var group sync.WaitGroup
	for range 50 {
		group.Add(1)
		go func() {
			defer group.Done()
			for range 10 {
				schema, err := linkml.LoadString(person, nil)
				if err != nil {
					t.Error(err)
					return
				}
				for _, s := range []*linkml.Schema{schema, shared} {
					if got, err := s.JsonSchema(nil); err != nil || got != want {
						t.Errorf("got %v, %s", err, got)
					}
				}
				schema.Close()
			}
		}()
	}
	group.Wait()
}

// The library also handles signals, and Go turns one into a panic for a nil pointer.
func TestPanicForANilPointer(t *testing.T) {
	schema := load(t, person)
	for range 10 {
		must(schema.Shacl(nil))(t)
		func() {
			defer func() {
				if recover() == nil {
					t.Error("no panic")
				}
			}()
			var options *linkml.LoadOptions
			t.Log(options.BaseDir)
		}()
	}
}

func TestTextThatIsNotASCII(t *testing.T) {
	schema := load(t, yaml("unicode", `
classes:
  Terrarium:
    tree_root: true
    attributes:
      wąż🐍:
        description: "grzegorz brzęczyszczykiewicz 🐍"
`))
	contains(t, must(schema.Linkml(nil))(t), "wąż🐍", "brzęczyszczykiewicz 🐍")
	contains(t, must(schema.JsonSchema(nil))(t), "wąż🐍")
}

func TestLargeDocument(t *testing.T) {
	const count = 1000
	var classes strings.Builder
	for i := range count {
		fmt.Fprintf(
			&classes, "  Class%d:\n    attributes:\n      a%d:\n      b%d:\n        range: Class%d\n",
			i, i, i, (i+1)%count,
		)
	}
	schema := load(t, yaml("big", "classes:\n"+classes.String()))
	document := must(schema.Shacl(&linkml.ShaclGeneratorOptions{Format: linkml.RdfFormatNt}))(t)
	if len(document) < 1_000_000 || !strings.HasSuffix(strings.TrimSpace(document), ".") {
		t.Errorf("%d bytes", len(document))
	}
}
