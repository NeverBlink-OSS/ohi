use std::fs;
use std::path::{Path, PathBuf};

use ohi::{
    decode_lock, encode_lock, read_lock, write_lock, ArtifactSelection, Lock, LockError, LockErrorCode, LockException,
    LockOperation, LockedFile,
};
use serde_json::{json, Value};

const HASH_A: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
const HASH_B: &str = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";

fn example(revision: i64) -> Value {
    let path = format!("{}/../examples/selection.lock.json", env!("CARGO_MANIFEST_DIR"));
    let mut data: Value = serde_json::from_str(&fs::read_to_string(path).unwrap()).unwrap();
    if revision == 2 {
        data["format_version"] = json!(2);
        data["files"][0]["sha256"] = json!(HASH_A);
        data["files"][1]["sha256"] = json!(HASH_B);
    }
    data
}

fn assert_error<T: std::fmt::Debug>(
    result: Result<T, LockException>,
    code: LockErrorCode,
    operation: LockOperation,
    path: Option<&Path>,
) -> LockException {
    let failure = result.unwrap_err();
    let LockError { code: actual, operation: actual_operation, message, path: actual_path } = &failure.error;
    assert_eq!(*actual, code, "{message}");
    assert_eq!(*actual_operation, operation);
    assert_eq!(actual_path.as_deref(), path.map(|p| p.to_str().unwrap()));
    assert!(!message.trim().is_empty());
    assert_eq!(failure.to_string(), *message);
    failure
}

fn reject_with(data: &Value, code: LockErrorCode) {
    assert_error(decode_lock(&data.to_string()), code, LockOperation::Decode, None);
}

fn reject(data: &Value) {
    reject_with(data, LockErrorCode::InvalidLock);
}

fn json_of(text: &str) -> Value {
    serde_json::from_str(text).unwrap()
}

#[test]
fn decodes_and_encodes_exact_records_in_supplied_order() {
    for revision in [1, 2] {
        let lock = decode_lock(&example(revision).to_string()).unwrap();
        assert_eq!(lock.files[0].format, "owl-turtle");
        let selection: ArtifactSelection = serde_json::from_value(example(revision)["selections"][0].clone()).unwrap();
        assert_eq!(lock.selections, [selection.into()]);
        assert_eq!(json_of(&encode_lock(&lock).unwrap()), example(revision));
    }
}

#[test]
fn encodes_a_lock_made_in_code() {
    let selection = ArtifactSelection { base_url: "urn:pub".into(), url: "urn:file".into() };
    let file =
        LockedFile { base_url: "urn:pub".into(), url: "urn:file".into(), format: "owl-turtle".into(), sha256: None };
    let lock = Lock { format_version: 1, selections: vec![selection.into()], files: vec![file] };
    assert_eq!(
        encode_lock(&lock).unwrap(),
        r#"{"files":[{"base_url":"urn:pub","format":"owl-turtle","url":"urn:file"}],"format_version":1,"selections":[{"base_url":"urn:pub","url":"urn:file"}]}"#
    );
}

#[test]
fn preserves_required_empty_arrays() {
    for revision in [1, 2] {
        let text = format!(r#"{{"format_version":{revision},"selections":[],"files":[]}}"#);
        let lock = decode_lock(&text).unwrap();
        assert!(lock.selections.is_empty());
        assert_eq!(json_of(&encode_lock(&lock).unwrap()), json_of(&text));
    }
}

#[test]
fn rejects_revision_one_hashes_including_null_and_revision_two_without_them() {
    let mut one = example(1);
    one["files"][1]["sha256"] = json!(HASH_A);
    reject(&one);
    let mut one_null = example(1);
    one_null["files"][1]["sha256"] = Value::Null;
    reject(&one_null);
    let mut two = example(2);
    two["files"][1].as_object_mut().unwrap().remove("sha256");
    reject(&two);
    let mut two_null = example(2);
    two_null["files"][1]["sha256"] = Value::Null;
    reject(&two_null);
}

#[test]
fn rejects_malformed_json_a_leading_bom_and_trailing_data() {
    for text in ["{".to_owned(), format!("\u{feff}{}", example(1)), format!("{} {{}}", example(1))] {
        assert_error(decode_lock(&text), LockErrorCode::InvalidLock, LockOperation::Decode, None);
    }
}

#[test]
fn rejects_a_nonobject_root() {
    for text in ["[]", "null"] {
        assert_error(decode_lock(text), LockErrorCode::InvalidLock, LockOperation::Decode, None);
    }
}

#[test]
fn rejects_missing_null_or_scalar_collections() {
    for field in ["selections", "files"] {
        let mut missing = example(1);
        missing.as_object_mut().unwrap().remove(field);
        reject(&missing);
        for value in [Value::Null, json!({}), json!("x")] {
            let mut data = example(1);
            data[field] = value;
            reject(&data);
        }
    }
}

#[test]
fn rejects_unknown_properties_at_each_record_level() {
    let mut root = example(1);
    root["future"] = json!(true);
    reject(&root);
    for scope in ["selections", "files"] {
        let mut data = example(1);
        data[scope][0]["future"] = json!(true);
        reject(&data);
    }
}

#[test]
fn keeps_a_format_this_version_does_not_know() {
    let mut data = example(1);
    data["files"][0]["format"] = json!("future-format");
    assert_eq!(decode_lock(&data.to_string()).unwrap().files[0].format, "future-format");
}

#[test]
fn reports_an_unsupported_revision_before_missing_fields() {
    reject_with(&json!({"format_version": 3}), LockErrorCode::UnsupportedVersion);
}

#[test]
fn rejects_a_missing_boolean_or_fractional_revision() {
    let mut data = example(1);
    data.as_object_mut().unwrap().remove("format_version");
    reject(&data);
    for value in [json!(true), json!(1.0), json!("1")] {
        data["format_version"] = value;
        reject(&data);
    }
}

#[test]
fn rejects_duplicate_pairs() {
    let mut selections = example(1);
    let first = selections["selections"][0].clone();
    selections["selections"].as_array_mut().unwrap().push(first);
    reject(&selections);
    let mut files = example(1);
    let mut first = files["files"][0].clone();
    first["format"] = json!("rdfs-turtle");
    files["files"].as_array_mut().unwrap().push(first);
    reject(&files);
}

#[test]
fn requires_a_file_matching_both_selection_fields() {
    for field in ["base_url", "url"] {
        let mut data = example(1);
        data["files"][0][field] = json!("urn:other");
        reject(&data);
    }
}

#[test]
fn preserves_distinct_exact_pairs_and_order() {
    let pairs = [
        ["https://Example.org/pub", "https://example.org/f%2F"],
        ["https://example.org/pub", "https://example.org/f%2f"],
        ["urn:pub", "urn:z"],
        ["urn:pub", "urn:a"],
    ];
    let data = json!({
        "format_version": 1,
        "selections": pairs.map(|[base_url, url]| json!({"base_url": base_url, "url": url})),
        "files": pairs.map(|[base_url, url]| json!({"base_url": base_url, "url": url, "format": "owl-turtle"})),
    });
    let lock = decode_lock(&data.to_string()).unwrap();
    let decoded: Vec<[&str; 2]> = lock.files.iter().map(|f| [f.base_url.as_str(), f.url.as_str()]).collect();
    assert_eq!(decoded, pairs);
    assert_eq!(json_of(&encode_lock(&lock).unwrap()), data);
}

#[test]
fn encode_rejects_an_invalid_lock() {
    let mut duplicate = decode_lock(&example(1).to_string()).unwrap();
    duplicate.files.push(duplicate.files[0].clone());
    assert_error(encode_lock(&duplicate), LockErrorCode::InvalidLock, LockOperation::Encode, None);

    let unsupported = Lock { format_version: 3, selections: vec![], files: vec![] };
    assert_error(encode_lock(&unsupported), LockErrorCode::UnsupportedVersion, LockOperation::Encode, None);

    let mut hashed = decode_lock(&example(1).to_string()).unwrap();
    hashed.files[1].sha256 = Some(HASH_A.into());
    assert_error(encode_lock(&hashed), LockErrorCode::InvalidLock, LockOperation::Encode, None);

    // A full file record is not a valid selection, as in the other SDKs
    let mut file_as_selection = decode_lock(&example(1).to_string()).unwrap();
    file_as_selection.selections = vec![file_as_selection.files[0].clone().into()];
    assert_error(encode_lock(&file_as_selection), LockErrorCode::InvalidLock, LockOperation::Encode, None);
}

// Files

fn directory() -> tempfile::TempDir {
    tempfile::tempdir().unwrap()
}

fn path(directory: &tempfile::TempDir) -> PathBuf {
    directory.path().join("chosen.lock.json")
}

fn entries(directory: &tempfile::TempDir) -> Vec<String> {
    let mut names: Vec<String> =
        fs::read_dir(directory.path()).unwrap().map(|e| e.unwrap().file_name().into_string().unwrap()).collect();
    names.sort();
    names
}

#[test]
fn writes_complete_utf8_json_without_bom_and_reads_it_back() {
    let directory = directory();
    let path = path(&directory);
    write_lock(&path, &decode_lock(&example(1).to_string()).unwrap()).unwrap();
    let content = fs::read(&path).unwrap();
    assert_ne!(content[0], 0xEF);
    assert_eq!(serde_json::from_slice::<Value>(&content).unwrap(), example(1));
    assert_eq!(json_of(&encode_lock(&read_lock(&path).unwrap()).unwrap()), example(1));
    assert_eq!(entries(&directory), ["chosen.lock.json"]);
}

#[test]
fn replaces_existing_bytes_as_a_whole() {
    let directory = directory();
    let path = path(&directory);
    fs::write(&path, "old invalid bytes".repeat(100)).unwrap();
    let text = r#"{"format_version":1,"selections":[],"files":[]}"#;
    write_lock(&path, &decode_lock(text).unwrap()).unwrap();
    assert_eq!(json_of(&fs::read_to_string(&path).unwrap()), json_of(text));
    assert_eq!(entries(&directory), ["chosen.lock.json"]);
}

#[test]
fn read_does_not_change_the_file() {
    let directory = directory();
    let path = path(&directory);
    let content = fs::read(format!("{}/../examples/selection.lock.json", env!("CARGO_MANIFEST_DIR"))).unwrap();
    fs::write(&path, &content).unwrap();
    assert_eq!(json_of(&encode_lock(&read_lock(&path).unwrap()).unwrap()), example(1));
    assert_eq!(fs::read(&path).unwrap(), content);
}

#[test]
fn rejects_invalid_encodings() {
    let directory = directory();
    let path = path(&directory);
    let text = r#"{"format_version": 1, "selections": [], "files": []}"#;
    let utf16: Vec<u8> = text.encode_utf16().flat_map(u16::to_be_bytes).collect();
    for content in [vec![0xFF], [&[0xEF, 0xBB, 0xBF][..], text.as_bytes()].concat(), utf16] {
        fs::write(&path, &content).unwrap();
        assert_error(read_lock(&path), LockErrorCode::InvalidLock, LockOperation::Read, Some(&path));
        assert_eq!(fs::read(&path).unwrap(), content);
    }
}

#[test]
fn reports_a_missing_file_with_the_supplied_path_and_cause() {
    let directory = directory();
    let supplied = directory.path().join(".").join("missing.lock.json");
    let failure = assert_error(read_lock(&supplied), LockErrorCode::StorageError, LockOperation::Read, Some(&supplied));
    let cause = std::error::Error::source(&failure).unwrap().downcast_ref::<std::io::Error>().unwrap();
    assert_eq!(cause.kind(), std::io::ErrorKind::NotFound);
}

#[test]
fn read_reports_an_unsupported_revision() {
    let directory = directory();
    let path = path(&directory);
    fs::write(&path, r#"{"format_version": 3}"#).unwrap();
    assert_error(read_lock(&path), LockErrorCode::UnsupportedVersion, LockOperation::Read, Some(&path));
}

#[test]
fn checks_before_writing_anything() {
    let directory = directory();
    let path = path(&directory);
    fs::write(&path, "previous bytes").unwrap();
    let mut lock = decode_lock(&example(1).to_string()).unwrap();
    lock.format_version = 2;
    assert_error(write_lock(&path, &lock), LockErrorCode::InvalidLock, LockOperation::Write, Some(&path));
    assert_eq!(fs::read_to_string(&path).unwrap(), "previous bytes");
    assert_eq!(entries(&directory), ["chosen.lock.json"]);

    let unsupported = Lock { format_version: 3, selections: vec![], files: vec![] };
    let absent = directory.path().join("absent").join("lock.json");
    assert_error(
        write_lock(&absent, &unsupported),
        LockErrorCode::UnsupportedVersion,
        LockOperation::Write,
        Some(&absent),
    );
}

#[test]
fn refuses_an_absent_parent_without_creating_directories() {
    let directory = directory();
    let absent = directory.path().join("absent").join("lock.json");
    let lock = decode_lock(&example(1).to_string()).unwrap();
    assert_error(write_lock(&absent, &lock), LockErrorCode::StorageError, LockOperation::Write, Some(&absent));
    assert!(entries(&directory).is_empty());
}

#[cfg(unix)]
#[test]
fn replaces_a_symbolic_link_without_changing_its_target() {
    let directory = directory();
    let path = path(&directory);
    let referent = directory.path().join("referent.json");
    fs::write(&referent, "referent bytes").unwrap();
    std::os::unix::fs::symlink(&referent, &path).unwrap();
    write_lock(&path, &decode_lock(&example(1).to_string()).unwrap()).unwrap();
    assert!(!fs::symlink_metadata(&path).unwrap().file_type().is_symlink());
    assert_eq!(fs::read_to_string(&referent).unwrap(), "referent bytes");
    assert!(fs::read_to_string(&path).unwrap().starts_with('{'));
    assert_eq!(read_lock(&path).unwrap().files[0].sha256, None);
}
