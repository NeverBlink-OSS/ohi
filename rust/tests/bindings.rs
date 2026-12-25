//! Tests of the Rust bindings, mostly ported from `python/test_bindings.py`.
//!
//! Run them with `./mill nativelib.native.rustTest`, which builds the shared library first, or with
//! `LINKML_SCALA_LIB` pointing at a library you already have. From outside the repository, set
//! `LINKML_SCALA_REPO` to it, for the test models.
//!
//! These check the binding, not the generators: that every call reaches the library and comes back
//! with plausible output, and that failures come back as errors.

use std::collections::BTreeMap;
use std::path::PathBuf;
use std::thread;

use ohi_linkml::{
    load_file, load_ossie, load_owl, load_path, load_string, Error, JsonOutputFormat, LoadOptions,
    OssieImporterOptions, OwlImporterOptions, RdfFormat, Schema, Severity,
};
use serde_json::{json, Value};

/// A minimal schema with `body`, which may use the types of `linkml:types`.
fn schema(name: &str, body: &str) -> String {
    let imports = if body.contains("imports:") {
        ""
    } else {
        "imports:\n  - linkml:types\n"
    };
    format!("id: https://example.org/{name}\nname: {name}\n{imports}default_range: string\n{body}")
}

fn person() -> String {
    schema(
        "person",
        "
classes:
  Person:
    tree_root: true
    attributes:
      name:
        range: string
        required: true
      pet:
        range: Animal
  Animal:
    attributes:
      species:
        range: string
",
    )
}

/// Imports `shapes:core`, which is neither on disk nor built in.
fn shapes_root() -> String {
    schema(
        "root",
        "
prefixes:
  shapes: https://example.org/shapes/
imports:
  - linkml:types
  - shapes:core
classes:
  Drawing:
    attributes:
      shape:
        range: Square
",
    )
}

fn shapes() -> String {
    schema(
        "shapes",
        "
classes:
  Square:
    attributes:
      side:
        range: string
",
    )
}

/// `range: NoSuchThing` names nothing, which is fatal.
fn broken() -> String {
    schema(
        "broken",
        "
classes:
  Thing:
    attributes:
      x:
        range: NoSuchThing
",
    )
}

const OSSIE: &str = "version: 0.3.0.dev0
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
";

const OWL: &str = "\
<https://example.org/Person> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Class> .
<https://example.org/name> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#DatatypeProperty> .
<https://example.org/name> <http://www.w3.org/2000/01/rdf-schema#domain> <https://example.org/Person> .
<https://example.org/name> <http://www.w3.org/2000/01/rdf-schema#range> <http://www.w3.org/2001/XMLSchema#string> .
<https://example.org/name> <http://www.w3.org/2002/07/owl#propertyChainAxiom> _:list .
";

fn load(text: &str) -> Schema {
    load_string(text, &LoadOptions::default()).unwrap()
}

fn imports(entries: &[(&str, &str)]) -> BTreeMap<String, String> {
    entries
        .iter()
        .map(|(k, v)| (k.to_string(), v.to_string()))
        .collect()
}

fn load_error(result: ohi_linkml::Result<Schema>) -> Value {
    match result {
        Err(Error::SchemaLoad(report)) => report,
        other => panic!("expected a SchemaLoad error, got {other:?}"),
    }
}

fn parsed(text: &str) -> Value {
    serde_json::from_str(text).unwrap()
}

// Loading

#[test]
fn load_string_works() {
    let loaded = load(&person());
    assert!(loaded.issues(Some(Severity::Fatal)).is_empty());
    assert!(loaded
        .json_schema(&Default::default())
        .unwrap()
        .contains("Person"));
}

#[test]
fn load_file_records_the_path() {
    let repo = std::env::var_os("LINKML_SCALA_REPO").map_or_else(
        || PathBuf::from(env!("CARGO_MANIFEST_DIR")).join(".."),
        PathBuf::from,
    );
    let model = repo
        .join("tests/resources/models/basic/model.yaml")
        .canonicalize()
        .unwrap();
    let loaded = load_file(&model, &LoadOptions::default()).unwrap();
    assert!(loaded
        .json_schema(&Default::default())
        .unwrap()
        .contains("SomeClass"));
    assert_eq!(
        model.to_str().unwrap(),
        loaded.report()["validation_run_id"]
    );
}

#[test]
fn load_string_resolves_imports_from_the_map() {
    let root = shapes_root().replace("shapes:core", "shapes");
    for key in ["shapes.yaml", "shapes"] {
        let options = LoadOptions {
            imports: imports(&[(key, &shapes())]),
            ..Default::default()
        };
        let loaded = load_string(&root, &options).unwrap();
        let generated = loaded.json_schema(&Default::default()).unwrap();
        assert!(
            generated.contains("Drawing") && generated.contains("Square"),
            "{key}"
        );
    }
}

#[test]
fn load_path_survives_an_import_cycle_through_the_root() {
    let root = shapes_root().replace("shapes:core", "other");
    let other = schema(
        "other",
        "
imports:
  - linkml:types
  - root
classes:
  Square:
    attributes:
      side:
        range: string
",
    );
    let options = LoadOptions {
        imports: imports(&[("root.yaml", &root), ("other.yaml", &other)]),
        ..Default::default()
    };
    let loaded = load_path("root.yaml", &options).unwrap();
    assert!(loaded.issues(Some(Severity::Fatal)).is_empty());
    assert!(loaded
        .json_schema(&Default::default())
        .unwrap()
        .contains("Drawing"));
}

#[test]
fn a_missing_import_is_reported() {
    let root = shapes_root().replace("shapes:core", "nowhere");
    let report = load_error(load_string(&root, &LoadOptions::default()));
    assert!(report.to_string().contains("nowhere"));
}

#[test]
fn import_map_loads_a_curie_import_from_another_location() {
    let files = imports(&[("root.yaml", &shapes_root()), ("deps/core.yaml", &shapes())]);
    for (key, location) in [
        ("https://example.org/shapes/core", "deps/core.yaml"),
        ("shapes:core", "deps/core.yaml"),
        ("shapes:", "deps"),
    ] {
        let options = LoadOptions {
            imports: files.clone(),
            import_map: imports(&[(key, location)]),
            ..Default::default()
        };
        let loaded = load_path("root.yaml", &options).unwrap();
        assert!(
            loaded
                .json_schema(&Default::default())
                .unwrap()
                .contains("Square"),
            "{key}"
        );
    }
}

#[test]
fn load_file_reads_the_given_imports_instead_of_the_disk() {
    let dir = tempfile::tempdir().unwrap();
    let root = dir.path().join("root.yaml");
    std::fs::write(&root, shapes_root().replace("shapes:core", "core")).unwrap();
    load_error(load_file(&root, &LoadOptions::default()));
    let core = dir.path().join("core.yaml");
    let options = LoadOptions {
        imports: imports(&[(core.to_str().unwrap(), &shapes())]),
        ..Default::default()
    };
    let loaded = load_file(&root, &options).unwrap();
    assert!(loaded
        .json_schema(&Default::default())
        .unwrap()
        .contains("Square"));
}

#[test]
fn load_string_reads_imports_from_base_dir() {
    let dir = tempfile::tempdir().unwrap();
    std::fs::write(dir.path().join("core.yaml"), shapes()).unwrap();
    let root = shapes_root().replace("shapes:core", "core");
    load_error(load_string(&root, &LoadOptions::default()));
    let options = LoadOptions {
        base_dir: Some(dir.path().to_path_buf()),
        ..Default::default()
    };
    let loaded = load_string(&root, &options).unwrap();
    assert!(loaded
        .json_schema(&Default::default())
        .unwrap()
        .contains("Square"));
}

#[test]
fn fatal_problems_fail_with_a_report() {
    let report = load_error(load_string(&broken(), &LoadOptions::default()));
    let issues = report["issues"].as_array().unwrap();
    assert!(issues.iter().all(|issue| issue["severity"] == "FATAL"));
    assert!(report.to_string().contains("NoSuchThing"));
    let message = Error::SchemaLoad(report).to_string();
    assert!(
        message.starts_with("Could not load the schema: "),
        "{message}"
    );
}

#[test]
fn unparseable_yaml_fails() {
    load_error(load_string(
        "this: is: not: a: schema:",
        &LoadOptions::default(),
    ));
}

// Importers

#[test]
fn loads_an_ossie_ontology() {
    let loaded = load_ossie(OSSIE, &Default::default()).unwrap();
    assert_eq!(
        Some(&json!({"warnings": [], "report": {"warnings": []}})),
        loaded.not_imported()
    );
    assert!(loaded.issues(Some(Severity::Error)).is_empty());
    assert!(loaded
        .ossie(&Default::default())
        .unwrap()
        .contains("concept: Airport"));
    assert!(loaded
        .serialize(&Default::default())
        .unwrap()
        .contains("- linkml:types"));
    let options = ohi_linkml::SerializeOptions {
        format: JsonOutputFormat::Json,
        ..Default::default()
    };
    assert_eq!(
        "flights",
        parsed(&loaded.serialize(&options).unwrap())["name"]
    );
}

#[test]
fn loads_an_owl_ontology() {
    let options = OwlImporterOptions {
        input_format: RdfFormat::Nt,
        ..Default::default()
    };
    let loaded = load_owl(OWL, &options).unwrap();
    let not_imported = loaded.not_imported().unwrap();
    assert!(!not_imported["warnings"].as_array().unwrap().is_empty());
    assert!(!not_imported["report"]["warnings"]
        .as_array()
        .unwrap()
        .is_empty());
    assert!(loaded
        .shacl(&Default::default())
        .unwrap()
        .contains("sh:path"));
}

#[test]
fn loads_the_mapped_imports_it_was_given() {
    let ontology = format!(
        "{OWL}\
<https://example.org/onto> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Ontology> .
<https://example.org/onto> <http://www.w3.org/2002/07/owl#imports> <https://other.example.com/onto> .
<https://example.org/Person> <http://www.w3.org/2000/01/rdf-schema#subClassOf> <https://other.example.com/Agent> .
"
    );
    let imported = "id: https://other.example.com/schema
name: other
prefixes:
  other: https://other.example.com/
default_prefix: other
classes:
  Agent:
";
    // Read with serde, which also fills in the defaults of the fields the JSON leaves out
    let options: OwlImporterOptions = serde_json::from_value(json!({
        "config": {"imports": {"https://other.example.com/onto": "other.yaml"}},
        "schemas": {"other.yaml": imported},
    }))
    .unwrap();
    assert_eq!(RdfFormat::Ttl, options.input_format);
    let loaded = load_owl(&ontology, &options).unwrap();
    assert!(loaded
        .serialize(&Default::default())
        .unwrap()
        .contains("is_a: Agent"));
}

#[test]
fn a_document_that_is_not_an_ontology_is_a_conversion_error() {
    match load_ossie("- not\n- an ontology\n", &OssieImporterOptions::default()) {
        Err(Error::SchemaConversion(issue)) => {
            assert!(issue["reason"]
                .as_str()
                .unwrap()
                .contains("Not a readable Ossie ontology"))
        }
        other => panic!("expected a conversion error, got {other:?}"),
    }
}

#[test]
fn a_schema_loaded_from_linkml_has_nothing_not_imported() {
    let text = load_ossie(OSSIE, &Default::default())
        .unwrap()
        .serialize(&Default::default())
        .unwrap();
    assert_eq!(None, load(&text).not_imported());
}

// Build info

#[test]
fn build_info_describes_the_library() {
    let info = ohi_linkml::build_info().unwrap();
    assert!(!info["linkml_scala_version"].as_str().unwrap().is_empty());
    assert!(info["scala_version"].as_str().unwrap().starts_with("3."));
    assert_eq!("SCALA_NATIVE", info["platform"]);
    assert_eq!(8, info["abi_version"]);
}

// Generators

#[test]
fn json_schema() {
    let loaded = load(&person());
    let generated = parsed(&loaded.json_schema(&Default::default()).unwrap());
    assert_eq!("#/$defs/Person", generated["$ref"]);
    assert!(generated["$defs"].get("Animal").is_some());
    let open = ohi_linkml::JsonSchemaGeneratorOptions {
        open: true,
        ..Default::default()
    };
    assert_eq!(
        true,
        parsed(&loaded.json_schema(&open).unwrap())["$defs"]["Person"]["additionalProperties"]
    );
    let rooted = ohi_linkml::JsonSchemaGeneratorOptions {
        tree_root: Some("Animal".to_owned()),
        ..Default::default()
    };
    assert_eq!(
        "#/$defs/Animal",
        parsed(&loaded.json_schema(&rooted).unwrap())["$ref"]
    );
}

#[test]
fn shacl_and_rdfs() {
    let loaded = load(&person());
    let turtle = loaded.shacl(&Default::default()).unwrap();
    assert!(turtle.contains("a sh:NodeShape") && turtle.contains("sh:closed true"));
    let nt = ohi_linkml::ShaclGeneratorOptions {
        format: RdfFormat::Nt,
        open: true,
        ..Default::default()
    };
    let triples = loaded.shacl(&nt).unwrap();
    assert!(triples.lines().all(|line| line.ends_with('.')));
    assert!(!triples.contains("shacl#closed> \"true\""));
    assert!(loaded
        .rdfs(&Default::default())
        .unwrap()
        .contains("a rdfs:Class"));
}

#[test]
fn jsonld_context() {
    let loaded = load(&person());
    let context = loaded.jsonld_context(&Default::default()).unwrap();
    assert!(context.contains("\"@version\": 1.1") && context.contains("\"name\""));
}

#[test]
fn jsonld_context_with_warnings() {
    let loaded = load(&schema(
        "warns",
        "
classes:
  Thing:
    tree_root: true
    attributes:
      dropped:
        alias: \"nope:dropped\"
",
    ));
    let generated = loaded
        .jsonld_context_with_warnings(&Default::default())
        .unwrap();
    assert_eq!(
        generated.document,
        loaded.jsonld_context(&Default::default()).unwrap()
    );
    assert_eq!(generated.warnings.len(), 1);
    assert_eq!(generated.warnings[0].kind, "Key that isn't a valid term");
    assert_eq!(
        generated.warnings[0].places,
        vec!["Thing.dropped ('nope:dropped')"]
    );
}

#[test]
fn every_other_generator() {
    let loaded = load(&person());
    assert!(loaded
        .linkml(&Default::default())
        .unwrap()
        .contains("attributes:"));
    assert!(loaded
        .graphql(&Default::default())
        .unwrap()
        .contains("type Person"));
    assert!(loaded
        .typescript(&Default::default())
        .unwrap()
        .contains("export interface Person {"));
    assert!(loaded
        .pydantic(&Default::default())
        .unwrap()
        .contains("class Person(LinkMLModel):"));
    assert!(loaded
        .kotlin(&Default::default())
        .unwrap()
        .contains("data class Person("));
    assert!(loaded
        .go(&Default::default())
        .unwrap()
        .contains("type Person struct {"));
    assert!(loaded
        .owl(&Default::default())
        .unwrap()
        .contains("a owl:Class"));
    assert!(loaded
        .er_diagram(&Default::default())
        .unwrap()
        .contains("string? species"));
    assert!(loaded
        .ossie(&Default::default())
        .unwrap()
        .contains("concept: Person"));
    assert!(loaded
        .translation(&Default::default())
        .unwrap()
        .contains("Person"));
    assert!(loaded
        .docs(&Default::default())
        .unwrap()
        .contains_key("index.md"));
    assert!(loaded
        .okf(&Default::default())
        .unwrap()
        .contains_key("classes/person.md"));
    let stats = loaded.stats(&Default::default()).unwrap();
    assert_eq!(2, stats["elements"]["classes"]["count"]);
}

#[test]
fn generators_with_several_files() {
    let loaded = load(&person());
    let frictionless = loaded.frictionless(&Default::default()).unwrap();
    assert!(parsed(&frictionless["datapackage.json"])
        .get("resources")
        .is_some());
    let scala = ohi_linkml::ScalaGeneratorOptions {
        package: "com.example.model".to_owned(),
        ..Default::default()
    };
    assert!(loaded.scala(&scala).unwrap()["Person.scala"].contains("package com.example.model"));
    let java = ohi_linkml::JavaGeneratorOptions {
        package: Some("com.example.model".to_owned()),
        ..Default::default()
    };
    assert!(loaded.java(&java).unwrap()["Person.java"].contains("public class Person {"));
    let rust = ohi_linkml::RustGeneratorOptions {
        crate_name: Some("people".to_owned()),
        serde: true,
        ..Default::default()
    };
    assert!(loaded.rust(&rust).unwrap()["src/lib.rs"].contains("pub struct Person {"));
}

#[test]
fn a_uri_that_can_not_be_written_is_a_conversion_error() {
    let root = schema(
        "root",
        "
prefixes:
  ex: https://example.org/
imports:
  - linkml:types
  - other
classes:
  Root:
    class_uri: ex:Root
",
    );
    let other = schema(
        "other",
        "
classes:
  Imported:
    class_uri: ex:Imported
",
    );
    let options = LoadOptions {
        imports: imports(&[("other.yaml", &other)]),
        ..Default::default()
    };
    let loaded = load_string(&root, &options).unwrap();
    match loaded.linkml(&Default::default()) {
        Err(Error::SchemaConversion(issue)) => {
            assert!(issue["reason"]
                .as_str()
                .unwrap()
                .contains("'ex:Imported' can't be written"))
        }
        other => panic!("expected a conversion error, got {other:?}"),
    }
}

// Lint

#[test]
fn warnings_do_not_stop_a_schema_from_loading() {
    let rootless = schema(
        "rootless",
        "
classes:
  Thing:
    attributes:
      name:
        range: string
",
    );
    let loaded = load(&rootless);
    let warnings = loaded.issues(Some(Severity::Warning));
    assert!(!warnings.is_empty());
    assert!(warnings
        .iter()
        .all(|warning| warning.get("message").is_some()));
    assert_eq!(loaded.report(), &loaded.lint(true).unwrap());
    let terse = load_string(
        &rootless,
        &LoadOptions {
            infer_messages: false,
            ..Default::default()
        },
    )
    .unwrap();
    let issues = terse.report()["issues"].as_array().unwrap();
    assert!(!issues.is_empty() && issues.iter().all(|issue| issue.get("message").is_none()));
}

// Runtime

#[test]
fn library_path_points_at_a_real_file() {
    assert!(ohi_linkml::library_path().unwrap().is_file());
}

#[test]
fn other_threads_can_call_in() {
    let results: Vec<String> = (0..8)
        .map(|_| {
            thread::spawn(|| {
                (0..10)
                    .map(|_| load(&person()).json_schema(&Default::default()).unwrap())
                    .collect::<Vec<_>>()
                    .concat()
            })
        })
        .collect::<Vec<_>>()
        .into_iter()
        .map(|handle| handle.join().unwrap())
        .collect();
    assert!(results.windows(2).all(|pair| pair[0] == pair[1]));
}

#[test]
fn a_schema_can_move_between_threads() {
    let loaded = load(&person());
    let generated = thread::spawn(move || loaded.graphql(&Default::default()).unwrap());
    assert!(generated.join().unwrap().contains("type Person"));
}

#[test]
fn non_ascii_survives_the_round_trip() {
    let unicode = schema(
        "unicode",
        "
classes:
  Terrarium:
    tree_root: true
    attributes:
      wąż🐍:
        description: \"grzegorz brzęczyszczykiewicz 🐍\"
        range: string
",
    );
    let loaded = load(&unicode);
    for generated in [
        loaded.linkml(&Default::default()).unwrap(),
        loaded.graphql(&Default::default()).unwrap(),
        loaded.typescript(&Default::default()).unwrap(),
        loaded.pydantic(&Default::default()).unwrap(),
        loaded.json_schema(&Default::default()).unwrap(),
    ] {
        assert!(
            generated.contains('🐍') && generated.contains("Terrarium"),
            "{generated}"
        );
    }
}

#[test]
fn a_large_output_comes_back_whole() {
    let count = 1000;
    let classes: String = (0..count)
        .map(|i| {
            format!(
                "  Class{i}:\n    attributes:\n      a{i}:\n        range: string\n      b{i}:\n        range: Class{}\n",
                (i + 1) % count
            )
        })
        .collect();
    let loaded = load(&schema("big", &format!("classes:\n{classes}")));
    let options = ohi_linkml::ShaclGeneratorOptions {
        format: RdfFormat::Nt,
        ..Default::default()
    };
    let generated = loaded.shacl(&options).unwrap();
    assert!(generated.len() > 1_000_000);
    assert!(generated.lines().all(|line| line.ends_with('.')));
}
