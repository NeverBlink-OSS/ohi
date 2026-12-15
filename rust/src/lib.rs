//! Rust bindings for ohi LinkML: schema validation and code generation, from the ohi LinkML
//! shared library. No JVM, and no process per schema.
//!
//! Load a schema once, then run as many generators over it as you like:
//!
//! ```no_run
//! # fn main() -> ohi_linkml::Result<()> {
//! let schema = ohi_linkml::load_file("model.yaml", &Default::default())?;
//! println!("{}", schema.json_schema(&Default::default())?);
//! let shacl = schema.shacl(&ohi_linkml::ShaclGeneratorOptions {
//!     open: true,
//!     ..Default::default()
//! })?;
//! # Ok(())
//! # }
//! ```
//!
//! The build downloads the library of this release from GitHub, unless `LINKML_SCALA_LIB`
//! points at one. See <https://linkml.ohi.dev/docs/rust-bindings/> for more.
//!
//! Every function here can be called from any thread. The calls into the library run one at a
//! time, on the stack of the calling thread. Very deep `is_a` chains can need more than the 2 MiB
//! of a spawned thread, and running out crashes the process.

use std::collections::BTreeMap;
use std::ffi::CString;
use std::fmt;
use std::path::{Path, PathBuf};

use serde::de::DeserializeOwned;
use serde::Serialize;
use serde_json::{json, Value};

mod generated;
/// The options of the generators and importers, and the types they use, made by the Rust
/// generator of ohi LinkML from `model/converter`.
#[rustfmt::skip]
#[allow(clippy::all)]
pub mod options;
mod runtime;

pub use generated::*;
pub use runtime::library_path;

pub type Result<T, E = Error> = std::result::Result<T, E>;

/// What went wrong in a call into the library.
#[derive(Clone, Debug)]
#[non_exhaustive]
pub enum Error {
    /// The shared library could not be found on this machine.
    LibraryNotFound(String),
    /// The library rejected a call, or failed while handling it.
    LinkMl(String),
    /// A schema could not be written, or an ontology could not be imported as a schema, for a
    /// reason you can fix, such as a URI that would be read back as a CURIE with another meaning.
    ///
    /// Holds the `SchemaConversionError` issue that says why, in the same shape as the issues of a
    /// validation report.
    SchemaConversion(Value),
    /// Fatal problems stopped a schema from loading. Holds the validation report that says what
    /// they were, in the same shape as [`Schema::report`].
    SchemaLoad(Value),
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::LibraryNotFound(message) | Error::LinkMl(message) => f.write_str(message),
            Error::SchemaConversion(issue) => {
                let message = issue["message"].as_str().or(issue["reason"].as_str());
                f.write_str(message.unwrap_or("The conversion failed"))
            }
            Error::SchemaLoad(report) => match report["issues"][0]["message"].as_str() {
                Some(first) => write!(f, "Could not load the schema: {first}"),
                None => {
                    f.write_str("Could not load the schema, and the report says nothing about why")
                }
            },
        }
    }
}

impl std::error::Error for Error {}

/// The severity of an issue in a validation report.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Severity {
    Fatal,
    Error,
    Warning,
}

impl Severity {
    /// The severity as the report writes it, such as `FATAL`.
    pub fn as_str(self) -> &'static str {
        match self {
            Severity::Fatal => "FATAL",
            Severity::Error => "ERROR",
            Severity::Warning => "WARNING",
        }
    }
}

/// How to load a schema.
#[derive(Clone, Debug, PartialEq)]
pub struct LoadOptions {
    /// Fill in each issue's human-readable `message` and `details`.
    pub infer_messages: bool,
    /// Import to the location to load it from, such as `https://example.org/units/` to
    /// `deps/units/`. Keys are full URIs, paths or CURIEs. CURIE imports and CURIE keys are expanded
    /// with the prefixes of the schema that contains the import before they are matched. A key that
    /// ends with `/`, `#` or, for a CURIE, `:` matches every import that starts with it. A relative
    /// location is relative to the current directory, or a key of `imports` for [`load_path`].
    pub import_map: BTreeMap<String, String>,
    /// Location to YAML text, for the schemas to read from memory instead of from disk.
    ///
    /// For [`load_file`], locations are written as in `import_map`. For [`load_string`], they are
    /// file names, and cover everything the schema imports unless `base_dir` is set. For
    /// [`load_path`], they are import paths as seen from the root schema, and include the root.
    pub imports: BTreeMap<String, String>,
    /// For [`load_string`]: the directory to read the schema's relative imports from. Then the
    /// schemas that are not in `imports` are read from disk, and the keys of `imports` are
    /// locations as for [`load_file`].
    pub base_dir: Option<PathBuf>,
}

impl Default for LoadOptions {
    fn default() -> Self {
        LoadOptions {
            infer_messages: true,
            import_map: BTreeMap::new(),
            imports: BTreeMap::new(),
            base_dir: None,
        }
    }
}

impl LoadOptions {
    fn json(&self, read_files: bool) -> Result<Option<CString>> {
        let mut options = json!({ "infer_messages": self.infer_messages });
        if !self.import_map.is_empty() {
            options["import_map"] = json!(self.import_map);
        }
        if let Some(base_dir) = &self.base_dir {
            options["read_files"] = json!(true);
            options["base_dir"] = json!(path_text(base_dir)?);
        } else if read_files {
            options["read_files"] = json!(true);
        }
        options_json(&options)
    }

    fn c_imports(&self) -> Result<Vec<(CString, CString)>> {
        self.imports
            .iter()
            .map(|(name, body)| Ok((c_string(name)?, c_string(body)?)))
            .collect()
    }
}

/// Load a schema from the file system, reading its `imports` from disk too, apart from those in
/// [`LoadOptions::imports`].
///
/// Imports resolve exactly as they do for the CLI: relative ones against the importing schema's
/// directory, and `linkml:` ones against the metamodel built into the library.
pub fn load_file(path: impl AsRef<Path>, options: &LoadOptions) -> Result<Schema> {
    let runtime = runtime::runtime()?;
    let path = c_string(path_text(path.as_ref())?)?;
    let (handle, report) = if options.imports.is_empty() {
        runtime.load_file(path, options.json(false)?)?
    } else {
        runtime.load_string(Some(path), None, options.c_imports()?, options.json(true)?)?
    };
    Schema::new(handle, report, None)
}

/// Load a schema from YAML text, resolving its imports against [`LoadOptions::imports`].
///
/// The schema itself has no path, so an import that imports the root back by file name cannot be
/// matched to it, and loads a second copy. Use [`load_path`] when the root takes part in an
/// import cycle.
pub fn load_string(schema: &str, options: &LoadOptions) -> Result<Schema> {
    let runtime = runtime::runtime()?;
    let (handle, report) = runtime.load_string(
        None,
        Some(c_string(schema)?),
        options.c_imports()?,
        options.json(false)?,
    )?;
    Schema::new(handle, report, None)
}

/// Load a schema from [`LoadOptions::imports`], by its path there.
///
/// Unlike [`load_string`], the root schema is read through the map under its own path, so cyclic
/// imports involving the root resolve back to it. The `.yaml` and `.yml` extensions are optional
/// and interchangeable, and each imported schema is loaded only once, even when it is reached
/// through different relative paths.
pub fn load_path(path: &str, options: &LoadOptions) -> Result<Schema> {
    let runtime = runtime::runtime()?;
    let (handle, report) = runtime.load_string(
        Some(c_string(path)?),
        None,
        options.c_imports()?,
        options.json(false)?,
    )?;
    Schema::new(handle, report, None)
}

/// Version and build metadata of the library, as a `BuildInfo` of `model/build-info.yaml`.
///
/// `linkml_scala_version` is the version of the library, which can differ from this crate's when
/// `LINKML_SCALA_LIB` points at a library you built yourself.
pub fn build_info() -> Result<Value> {
    runtime::runtime()?.build_info()
}

/// Call a loader, such as `linkml_load_owl`, with the options of its importer except `ignored`.
pub(crate) fn load_imported<O: Serialize>(
    function: &'static str,
    document: &str,
    options: &O,
    ignored: &[&str],
) -> Result<Schema> {
    let mut options = serde_json::to_value(options)
        .map_err(|error| Error::LinkMl(format!("Could not write the options: {error}")))?;
    if let Some(fields) = options.as_object_mut() {
        ignored.iter().for_each(|key| _ = fields.remove(*key));
    }
    let (handle, report, not_imported) = runtime::runtime()?.load_imported(
        function,
        c_string(document)?,
        options_json(&options)?,
    )?;
    Schema::new(handle, report, Some(not_imported))
}

/// A loaded LinkML schema, with its imports resolved.
///
/// Parsing a schema is the expensive part, so the library holds on to the parsed schema, and every
/// generator reuses it. Dropping the `Schema` releases it.
pub struct Schema {
    handle: i64,
    report: Value,
    not_imported: Option<Value>,
}

impl Schema {
    /// Wrap a load result. The library returns handle 0 when fatal problems stopped the schema
    /// from loading, and the report says what they were.
    fn new(handle: i64, report: Value, not_imported: Option<Value>) -> Result<Schema> {
        if handle == 0 {
            return Err(Error::SchemaLoad(report));
        }
        Ok(Schema {
            handle,
            report,
            not_imported,
        })
    }

    /// What linting the schema found while loading it, as a `SchemaValidationReport` of
    /// `model/validation-report.yaml`.
    ///
    /// Loading only fails on fatal problems, so a loaded schema can still have errors and warnings.
    pub fn report(&self) -> &Value {
        &self.report
    }

    /// What the importer could not import, for a schema from [`load_owl`], [`load_ossie`],
    /// [`load_neo4j_ontology`] or [`load_shacl`], as a `NotImported` of `model/converter`. None for
    /// a schema loaded from LinkML.
    pub fn not_imported(&self) -> Option<&Value> {
        self.not_imported.as_ref()
    }

    /// The issues of [`Schema::report`], or only those of one severity.
    pub fn issues(&self, severity: Option<Severity>) -> Vec<&Value> {
        let issues = self.report["issues"]
            .as_array()
            .map(Vec::as_slice)
            .unwrap_or_default();
        issues
            .iter()
            .filter(|issue| severity.is_none_or(|s| issue["severity"] == s.as_str()))
            .collect()
    }

    /// Lint the schema again, and return the report. The same as [`Schema::report`], so only worth
    /// calling for a report without messages.
    pub fn lint(&self, infer_messages: bool) -> Result<Value> {
        self.json("linkml_lint", &json!({ "infer_messages": infer_messages }))
    }

    /// The schema as it was loaded, without its imports merged in.
    pub fn serialize(&self, options: &SerializeOptions) -> Result<String> {
        self.document("linkml_serialize", options)
    }

    /// Call a function that returns a document, such as a generator, by its exported name.
    fn document<O: Serialize + ?Sized>(
        &self,
        function: &'static str,
        options: &O,
    ) -> Result<String> {
        runtime::runtime()?.document(function, self.handle, options_json(options)?)
    }

    /// Call a generator that also returns what it could not express, by its exported name.
    fn document_with_warnings<O: Serialize + ?Sized>(
        &self,
        function: &'static str,
        options: &O,
    ) -> Result<GeneratedDocument> {
        let (document, warnings) = runtime::runtime()?.document_with_warnings(
            function,
            self.handle,
            options_json(options)?,
        )?;
        let warnings = match warnings {
            Some(text) => serde_json::from_str(&text).map_err(|error| {
                Error::LinkMl(format!("{function} returned invalid warnings: {error}"))
            })?,
            None => Vec::new(),
        };
        Ok(GeneratedDocument { document, warnings })
    }

    /// Call a function whose result is JSON, and return it parsed.
    fn json<T: DeserializeOwned, O: Serialize + ?Sized>(
        &self,
        function: &'static str,
        options: &O,
    ) -> Result<T> {
        let text = self.document(function, options)?;
        serde_json::from_str(&text)
            .map_err(|error| Error::LinkMl(format!("{function} returned invalid JSON: {error}")))
    }
}

impl Drop for Schema {
    fn drop(&mut self) {
        if let Ok(runtime) = runtime::runtime() {
            let _ = runtime.close(self.handle);
        }
    }
}

impl fmt::Debug for Schema {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Schema")
            .field("handle", &self.handle)
            .field("issues", &self.issues(None).len())
            .finish()
    }
}

/// The options as JSON, or None for no options, which the library reads as the defaults.
fn options_json<O: Serialize + ?Sized>(options: &O) -> Result<Option<CString>> {
    let text = serde_json::to_string(options)
        .map_err(|error| Error::LinkMl(format!("Could not write the options: {error}")))?;
    if text == "null" || text == "{}" {
        return Ok(None);
    }
    c_string(&text).map(Some)
}

fn c_string(text: &str) -> Result<CString> {
    CString::new(text)
        .map_err(|_| Error::LinkMl("A text passed to the library has a NUL byte".to_owned()))
}

fn path_text(path: &Path) -> Result<&str> {
    path.to_str()
        .ok_or_else(|| Error::LinkMl(format!("{} is not valid UTF-8", path.display())))
}
