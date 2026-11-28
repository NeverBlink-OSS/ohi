//! Validate locks and read and write them as JSON.

use std::collections::HashSet;
use std::error::Error;
use std::fmt;
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

use serde::Serialize;
use serde_json::{Map, Value};

use crate::publication::require_lists;
use crate::{ArtifactSelectionOrSubtype, Lock, LockError, LockErrorCode, LockOperation, LockedFile};

const LOCK_FIELDS: &[&str] = &["files", "format_version", "selections"];
const SELECTION_FIELDS: &[&str] = &["base_url", "url"];
const FILE_FIELDS: &[&str] = &["base_url", "format", "sha256", "url"];

/// A lock error. `error` is the serializable record.
#[derive(Debug)]
pub struct LockException {
    pub error: LockError,
    source: Option<Box<dyn Error + Send + Sync>>,
}

impl fmt::Display for LockException {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.error.message)
    }
}

impl Error for LockException {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        self.source.as_deref().map(|source| source as &(dyn Error + 'static))
    }
}

fn failure(
    code: LockErrorCode,
    operation: &LockOperation,
    message: String,
    path: Option<&str>,
    source: Option<Box<dyn Error + Send + Sync>>,
) -> LockException {
    let error = LockError { code, operation: *operation, message, path: path.map(str::to_owned) };
    LockException { error, source }
}

/// The JSON form of a lock. Not the generated model, because that leaves out empty lists.
#[derive(Serialize)]
struct LockJson<'a> {
    files: &'a [LockedFile],
    format_version: i64,
    selections: &'a [ArtifactSelectionOrSubtype],
}

fn pair(selection: &ArtifactSelectionOrSubtype) -> (&str, &str) {
    match selection {
        ArtifactSelectionOrSubtype::ArtifactSelection(s) => (&s.base_url, &s.url),
        ArtifactSelectionOrSubtype::LockedFile(f) => (&f.base_url, &f.url),
    }
}

/// Checks the revision first, then the record, then the rules about hashes and pairs.
fn checked(data: Value, operation: &LockOperation, path: Option<&str>) -> Result<Lock, LockException> {
    if let Some(version) = data.get("format_version").filter(|v| v.is_i64() || v.is_u64()) {
        if version != 1 && version != 2 {
            return Err(failure(
                LockErrorCode::UnsupportedVersion,
                operation,
                format!("Lock revision {version} is unsupported. Supply revision 1 or 2."),
                path,
                None,
            ));
        }
    }
    let invalid = |message: String| {
        failure(
            LockErrorCode::InvalidLock,
            operation,
            format!("Invalid lock: {message}. Correct the supplied record."),
            path,
            None,
        )
    };
    let object = data.as_object().ok_or_else(|| invalid("a lock must be a JSON object".into()))?;
    known_fields(object, LOCK_FIELDS).map_err(invalid)?;
    require_lists(object, &["selections", "files"]).map_err(|e| invalid(e.to_string()))?;
    for (key, fields) in [("selections", SELECTION_FIELDS), ("files", FILE_FIELDS)] {
        for record in object[key].as_array().into_iter().flatten() {
            let record = record.as_object().ok_or_else(|| invalid(format!("each of {key} must be an object")))?;
            known_fields(record, fields).map_err(invalid)?;
        }
    }
    // In revision 1, a null hash counts as a hash
    let hashed = object["files"].as_array().into_iter().flatten().any(|file| file.get("sha256").is_some());
    let lock: Lock = serde_json::from_value(data).map_err(|e| invalid(e.to_string()))?;
    if lock.format_version == 1 && hashed {
        return Err(invalid("revision 1 files must omit sha256".into()));
    }
    if lock.format_version == 2 && lock.files.iter().any(|file| file.sha256.is_none()) {
        return Err(invalid("revision 2 files must include sha256".into()));
    }
    let mut selections = HashSet::new();
    if !lock.selections.iter().all(|selection| selections.insert(pair(selection))) {
        return Err(invalid("each selection pair must occur once".into()));
    }
    let mut files = HashSet::new();
    if !lock.files.iter().all(|file| files.insert((file.base_url.as_str(), file.url.as_str()))) {
        return Err(invalid("each file pair must occur once, regardless of format".into()));
    }
    if !selections.is_subset(&files) {
        return Err(invalid("each selection must have a file with the same base_url and url".into()));
    }
    Ok(lock)
}

/// Rejects unknown fields, which the generated model would ignore.
fn known_fields(object: &Map<String, Value>, fields: &[&str]) -> Result<(), String> {
    match object.keys().find(|key| !fields.contains(&key.as_str())) {
        Some(key) => Err(format!("unknown field {key}")),
        None => Ok(()),
    }
}

fn decode(text: &str, operation: LockOperation, path: Option<&str>) -> Result<Lock, LockException> {
    let data: Value = serde_json::from_str(text).map_err(|e| {
        failure(
            LockErrorCode::InvalidLock,
            &operation,
            format!("Invalid lock JSON: {e}. Supply UTF-8 JSON without a BOM."),
            path,
            Some(e.into()),
        )
    })?;
    checked(data, &operation, path)
}

fn encode(lock: &Lock, operation: LockOperation, path: Option<&str>) -> Result<String, LockException> {
    let json = LockJson { files: &lock.files, format_version: lock.format_version, selections: &lock.selections };
    let invalid = |e: serde_json::Error| {
        failure(
            LockErrorCode::InvalidLock,
            &operation,
            format!("Invalid lock: {e}. Correct the supplied record."),
            path,
            Some(e.into()),
        )
    };
    checked(serde_json::to_value(&json).map_err(invalid)?, &operation, path)?;
    serde_json::to_string(&json).map_err(invalid)
}

/// Validates and decodes lock JSON. Doesn't check or fetch the URLs.
///
/// Fails for invalid records or unsupported revisions.
pub fn decode_lock(text: &str) -> Result<Lock, LockException> {
    decode(text, LockOperation::Decode, None)
}

/// Validates a lock and encodes it as JSON, keeping the record order.
///
/// Fails for invalid records or unsupported revisions.
pub fn encode_lock(lock: &Lock) -> Result<String, LockException> {
    encode(lock, LockOperation::Encode, None)
}

/// Reads and validates a lock file: UTF-8 JSON without a BOM.
///
/// Fails if the file can't be read, or for invalid records or unsupported revisions.
pub fn read_lock(path: impl AsRef<Path>) -> Result<Lock, LockException> {
    let path = path.as_ref();
    let supplied = path.to_string_lossy();
    let bytes = fs::read(path).map_err(|e| {
        failure(
            LockErrorCode::StorageError,
            &LockOperation::Read,
            format!("Cannot read lock: {e}. Check the path and permissions."),
            Some(&supplied),
            Some(e.into()),
        )
    })?;
    let text = String::from_utf8(bytes).map_err(|e| {
        failure(
            LockErrorCode::InvalidLock,
            &LockOperation::Read,
            "Invalid lock encoding. Supply UTF-8 JSON without a BOM.".into(),
            Some(&supplied),
            Some(e.into()),
        )
    })?;
    decode(&text, LockOperation::Read, Some(&supplied))
}

/// Validates the lock before writing anything, then replaces the file in one step. The parent
/// directory must exist, and a symbolic link at the path is replaced, not followed. If writing
/// fails, the previous file stays as it was.
pub fn write_lock(path: impl AsRef<Path>, lock: &Lock) -> Result<(), LockException> {
    let path = path.as_ref();
    let supplied = path.to_string_lossy();
    let content = encode(lock, LockOperation::Write, Some(&supplied))?;
    let mut staged = None;
    let result = (|| {
        let (file, name) = create_staged(path)?;
        staged = Some(name.clone());
        write_staged(file, content.as_bytes())?;
        fs::rename(&name, path)
    })();
    result.map_err(|e| {
        let mut cleanup = String::new();
        if let Some(name) = staged {
            if fs::remove_file(&name).is_err() && name.exists() {
                cleanup = format!(" Remove temporary file {} if it remains.", name.display());
            }
        }
        failure(
            LockErrorCode::StorageError,
            &LockOperation::Write,
            format!("Cannot replace lock: {e}. Check the path, permissions and atomic replacement support.{cleanup}"),
            Some(&supplied),
            Some(e.into()),
        )
    })
}

/// Creates a new temporary file next to the destination.
fn create_staged(destination: &Path) -> io::Result<(fs::File, PathBuf)> {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let name = destination
        .file_name()
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "the path has no file name"))?;
    let parent = destination.parent().filter(|p| !p.as_os_str().is_empty()).unwrap_or(Path::new("."));
    loop {
        let nanos = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.subsec_nanos());
        let unique = format!("{}.{nanos}.{}", std::process::id(), COUNTER.fetch_add(1, Ordering::Relaxed));
        let staged = parent.join(format!(".{}.{unique}.tmp", name.to_string_lossy()));
        match OpenOptions::new().write(true).create_new(true).open(&staged) {
            Ok(file) => return Ok((file, staged)),
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    }
}

fn write_staged(mut file: fs::File, content: &[u8]) -> io::Result<()> {
    file.write_all(content)?;
    file.flush()
}
