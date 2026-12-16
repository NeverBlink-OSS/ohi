use ohi::{decode_publication, ArtifactOrigin, Format, Publication};
use serde_json::{json, Value};

pub fn example(name: &str) -> Value {
    let path = format!("{}/../examples/{name}-package.json", env!("CARGO_MANIFEST_DIR"));
    serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap()
}

fn decode(data: &Value) -> Publication {
    decode_publication(&data.to_string()).unwrap()
}

fn reject(data: &Value) {
    assert!(decode_publication(&data.to_string()).is_err(), "accepted {data}");
}

fn bases(publication: &Publication) -> Vec<&str> {
    publication.dependencies.iter().map(|d| d.base_url.as_str()).collect()
}

/// Sorted field names, including those of nested objects.
fn fields(value: &Value) -> Vec<String> {
    let mut names = Vec::new();
    if let Value::Object(object) = value {
        for (key, value) in object {
            names.push(key.clone());
            let first = value.as_array().and_then(|list| list.first()).unwrap_or(value);
            names.extend(fields(first).into_iter().map(|field| format!("{key}.{field}")));
        }
    }
    names.sort();
    names
}

#[test]
fn keeps_every_field_that_the_model_declares() {
    let complete = example("complete");
    let decoded = serde_json::to_value(decode(&complete)).unwrap();
    assert_eq!(fields(&decoded), fields(&complete));
}

#[test]
fn maps_publication_fields() {
    let publication = decode(&example("sensors"));
    assert_eq!(publication.schema_version, 2);
    assert_eq!(publication.base_url, "https://example.org/packages/sensors/1.0.0/");
    assert_eq!(publication.version, "1.0.0");
    assert_eq!(publication.namespace, "example");
    assert_eq!(publication.name, "sensors");
    assert_eq!(publication.title, "Sensors");
    assert_eq!(publication.published_at, "2026-10-13T12:30:00Z");
    assert_eq!(publication.publisher, "Example Project");
    assert_eq!(publication.publishers[0].name, "Example Project");
    assert_eq!(publication.licenses, ["Apache-2.0"]);
    assert_eq!(publication.namespace_iri.as_deref(), Some("https://example.org/sensors#"));
    assert_eq!(publication.preferred_prefix.as_deref(), Some("sensors"));
    assert_eq!(publication.description, "Sensors and their observations.");
    assert_eq!(publication.keywords, ["sensors", "observations"]);
    let first = &publication.artifacts[0];
    assert_eq!(first.format, Format::OwlTurtle);
    assert_eq!(first.origin, ArtifactOrigin::Upstream);
    assert_eq!(first.url, "https://example.org/packages/sensors/1.0.0/sensors.ttl");
    assert_eq!(first.roots, ["https://example.org/packages/sensors/1.0.0/sensors.ttl"]);
    assert_eq!(first.size_bytes, 42);
    assert_eq!(first.sha256, "0123456789abcdef".repeat(4));
    assert_eq!(publication.artifacts[1].format, Format::LinkmlYaml);
    assert_eq!(publication.artifacts[1].origin, ArtifactOrigin::Generated);
    assert_eq!(bases(&publication), ["https://example.org/packages/units/2.0.0/"]);
}

#[test]
fn maps_licenses_with_their_files_and_copyright_files() {
    let publication = decode(&example("complete"));
    let license = "https://example.org/packages/sensors/1.0.0-revision-2026-12-01/LICENSE";
    let notice = "https://example.org/packages/sensors/1.0.0-revision-2026-12-01/NOTICE";
    let licensing = publication.licensing.unwrap();
    let pairs: Vec<_> = licensing.iter().map(|l| (l.name.as_str(), l.url.as_str())).collect();
    assert_eq!(pairs, [("Apache-2.0", license), ("CC-BY-4.0", license)]);
    assert_eq!(publication.copyright_files.unwrap(), [notice]);
    assert_eq!(publication.licenses, ["Apache-2.0", "CC-BY-4.0"]);
    assert_eq!(publication.license_files.unwrap(), [license, notice]);
}

#[test]
fn accepts_a_publication_without_licensing_and_copyright_files() {
    let publication = decode(&example("sensors"));
    assert!(publication.licensing.is_none());
    assert!(publication.copyright_files.is_none());
    assert_eq!(publication.licenses, ["Apache-2.0"]);
}

#[test]
fn requires_license_name_and_url() {
    for field in ["name", "url"] {
        let mut data = example("complete");
        data["licensing"][0].as_object_mut().unwrap().remove(field);
        reject(&data);
    }
}

#[test]
fn accepts_no_dependencies_and_empty_keywords() {
    let publication = decode(&example("units"));
    assert_eq!(publication.base_url, "https://example.org/packages/units/2.0.0/");
    assert!(publication.dependencies.is_empty());
    assert!(publication.keywords.is_empty());
    assert_eq!(publication.namespace_iri, None);
    assert_eq!(publication.preferred_prefix, None);
}

#[test]
fn requires_publication_fields() {
    for field in [
        "namespace",
        "keywords",
        "dependencies",
        "title",
        "published_at",
        "licenses",
        "authors",
        "publisher",
        "publishers",
        "original_sources",
        "artifacts",
    ] {
        let mut data = example("sensors");
        data.as_object_mut().unwrap().remove(field);
        reject(&data);
        data[field] = Value::Null;
        reject(&data);
    }
}

#[test]
fn requires_artifact_roots_despite_publication_roots() {
    let mut data = example("sensors");
    let roots = data["artifacts"][0].as_object_mut().unwrap().remove("roots").unwrap();
    data["roots"] = roots;
    reject(&data);
}

#[test]
fn requires_dependency_base_despite_file_metadata() {
    let mut data = example("sensors");
    data["dependencies"][0] = json!({"url": "https://example.org/units.ttl"});
    reject(&data);
}

#[test]
fn requires_artifact_size_and_digest() {
    for field in ["size_bytes", "sha256"] {
        let mut data = example("sensors");
        data["artifacts"][0].as_object_mut().unwrap().remove(field);
        reject(&data);
    }
}

#[test]
fn rejects_nonobject_records() {
    assert!(decode_publication("[]").is_err());
    let mut data = example("sensors");
    data["artifacts"][0] = Value::Null;
    reject(&data);
    let mut data = example("sensors");
    data["dependencies"][0] = json!("units");
    reject(&data);
}

#[test]
fn rejects_scalar_keywords() {
    let mut data = example("sensors");
    data["keywords"] = json!("sensors");
    reject(&data);
}

#[test]
fn ignores_fields_and_artifacts_added_later() {
    assert_eq!(decode(&example("future")), decode(&example("sensors")));
}

#[test]
fn rejects_a_publication_with_only_new_formats_and_origins() {
    let mut data = example("sensors");
    data["artifacts"][0]["format"] = json!("owl-jsonld");
    data["artifacts"][1]["origin"] = json!("MIRRORED");
    let error = decode_publication(&data.to_string()).unwrap_err();
    assert_eq!(error.to_string(), "publication has no artifacts that this SDK version supports");
}

#[test]
fn rejects_a_non_text_format_or_origin() {
    for field in ["format", "origin"] {
        let mut data = example("sensors");
        data["artifacts"][0][field] = json!(1);
        reject(&data);
    }
}

#[test]
fn keeps_the_text_of_a_timestamp() {
    let mut data = example("sensors");
    data["published_at"] = json!("2026-10-13T12:30:00.123456789+02:00");
    assert_eq!(decode(&data).published_at, "2026-10-13T12:30:00.123456789+02:00");
}

#[test]
fn preserves_opaque_version() {
    let mut data = example("sensors");
    data["version"] = json!(" release + amendment ");
    assert_eq!(decode(&data).version, " release + amendment ");
}

#[test]
fn requires_namespace_iri_for_a_preferred_prefix() {
    let mut data = example("sensors");
    data.as_object_mut().unwrap().remove("namespace_iri");
    reject(&data);
}

#[test]
fn discards_extras_at_each_record_level() {
    let mut data = example("sensors");
    data["package"] = json!("obsolete");
    data["roots"] = json!(["obsolete"]);
    data["artifacts"][0]["dependencies"] = json!("obsolete");
    data["dependencies"][0]["url"] = json!("obsolete");
    let publication = decode(&data);
    assert_eq!(publication, decode(&example("sensors")));
}

#[test]
fn accepts_http_references_and_other_uri_schemes_as_spelled() {
    let data = example("sensors");
    let local = decode_publication(&data.to_string().replace("https://example.org", "http://localhost:8080")).unwrap();
    assert_eq!(local.base_url, "http://localhost:8080/packages/sensors/1.0.0/");
    assert_eq!(bases(&local), ["http://localhost:8080/packages/units/2.0.0/"]);
    for base in ["urn:ohi:sensors:1", "https://Example.org/publication?revision=1#entry"] {
        let mut data = example("sensors");
        data["base_url"] = json!(base);
        assert_eq!(decode(&data).base_url, base);
    }
}

#[test]
fn rejects_duplicate_artifact_urls() {
    let mut data = example("sensors");
    data["artifacts"][1]["url"] = data["artifacts"][0]["url"].clone();
    reject(&data);
}

#[test]
fn accepts_repeated_artifact_formats() {
    let mut data = example("sensors");
    data["artifacts"][1]["format"] = json!("owl-turtle");
    assert_eq!(decode(&data).artifacts[1].format, Format::OwlTurtle);
}

#[test]
fn rejects_duplicate_dependency_bases_and_self_dependency() {
    let mut data = example("sensors");
    data["dependencies"]
        .as_array_mut()
        .unwrap()
        .push(json!({"base_url": "https://example.org/packages/units/2.0.0/", "url": "ignored"}));
    reject(&data);
    let mut data = example("sensors");
    data["dependencies"][0]["base_url"] = json!("https://example.org/packages/sensors/1.0.0/");
    reject(&data);
}

#[test]
fn preserves_dependency_identity_order_and_roots() {
    let mut data = example("sensors");
    data["dependencies"] =
        json!([{"base_url": "https://example.org/units"}, {"base_url": "https://Example.org/units"}]);
    let roots = ["https://example.org/b.ttl", "https://example.org/a.ttl", "https://example.org/b.ttl"];
    data["artifacts"][0]["roots"] = json!(roots);
    let publication = decode(&data);
    assert_eq!(bases(&publication), ["https://example.org/units", "https://Example.org/units"]);
    assert_eq!(publication.artifacts[0].roots, roots);
}

#[test]
fn rejects_malformed_json_a_leading_bom_and_trailing_data() {
    let data = example("sensors");
    assert!(decode_publication("{").is_err());
    assert!(decode_publication(&format!("\u{feff}{data}")).is_err());
    assert!(decode_publication(&format!("{data} {{}}")).is_err());
}
