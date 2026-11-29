//! Loading the shared library, and calling into it.
//!
//! Scala Native cannot take calls from a thread it did not create, except from the thread that
//! loaded the library (scala-native#4951). So one worker thread loads the library and makes every
//! call, and the other threads hand it their calls through a channel.

use std::env;
use std::ffi::{c_char, c_int, c_longlong, CStr, CString};
use std::panic::{self, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::ptr;
use std::sync::{mpsc, OnceLock};
use std::thread;

use libloading::Library;
use serde_json::Value;

use crate::Error;

/// Bumped in lockstep with `LinkMlNativeApi.abiVersion` on the Scala side.
const EXPECTED_ABI_VERSION: c_int = 5;

/// The stack of the worker. `linkml_init_threads` assumes 8 MiB, and the Rust default is 2 MiB.
const STACK_SIZE: usize = 16 * 1024 * 1024;

#[cfg(target_os = "macos")]
const LIBRARY_NAME: &str = "libohi_linkml.dylib";
#[cfg(target_os = "windows")]
const LIBRARY_NAME: &str = "libohi_linkml.dll";
#[cfg(not(any(target_os = "macos", target_os = "windows")))]
const LIBRARY_NAME: &str = "libohi_linkml.so";

type Out = *mut *mut c_char;
type Job = Box<dyn FnOnce(&Api) + Send>;

/// Where to look for the library, best guess first.
fn candidates() -> Vec<PathBuf> {
    let mut found = Vec::new();
    if let Some(given) = env::var_os("LINKML_SCALA_LIB") {
        let path = PathBuf::from(given);
        found.push(if path.is_dir() {
            path.join(LIBRARY_NAME)
        } else {
            path
        });
    }
    if let Some(dir) = env::current_exe()
        .ok()
        .and_then(|exe| exe.parent().map(Path::to_path_buf))
    {
        found.push(dir.join(LIBRARY_NAME));
    }
    if let Some(built) = option_env!("OHI_LINKML_LIB") {
        found.push(PathBuf::from(built));
    }
    found
}

/// The library this process loads, or has loaded.
///
/// That is the one `LINKML_SCALA_LIB` points at, as a file or the directory holding it. Otherwise
/// the one next to the executable, and otherwise the one the build found.
pub fn library_path() -> crate::Result<PathBuf> {
    if let Some(Ok(runtime)) = RUNTIME.get() {
        return Ok(runtime.path.clone());
    }
    let candidates = candidates();
    if let Some(found) = candidates.iter().find(|c| c.is_file()) {
        return Ok(found.clone());
    }
    let listed: Vec<String> = candidates
        .iter()
        .map(|c| format!("\n  {}", c.display()))
        .collect();
    Err(Error::LibraryNotFound(format!(
        "Could not find {LIBRARY_NAME}. Looked in:{}\nSet LINKML_SCALA_LIB to the library, or to \
         the directory holding it.",
        listed.concat()
    )))
}

static RUNTIME: OnceLock<Result<Runtime, Error>> = OnceLock::new();

/// The process-wide runtime, started on first use.
pub(crate) fn runtime() -> crate::Result<&'static Runtime> {
    RUNTIME
        .get_or_init(|| library_path().and_then(Runtime::start))
        .as_ref()
        .map_err(Clone::clone)
}

/// The loaded library, and the worker thread that makes every call into it.
pub(crate) struct Runtime {
    jobs: mpsc::Sender<Job>,
    path: PathBuf,
}

impl Runtime {
    fn start(path: PathBuf) -> crate::Result<Runtime> {
        let (jobs, queue) = mpsc::channel::<Job>();
        let (ready, started) = mpsc::sync_channel(1);
        let library = path.clone();
        thread::Builder::new()
            .name("linkml-scala".to_owned())
            .stack_size(STACK_SIZE)
            .spawn(move || {
                let api = match Api::load(&library) {
                    Ok(api) => api,
                    Err(error) => {
                        let _ = ready.send(Err(error));
                        return;
                    }
                };
                let _ = ready.send(Ok(()));
                for job in queue {
                    // A panic is reported to the caller by the dropped reply channel.
                    let _ = panic::catch_unwind(AssertUnwindSafe(|| job(&api)));
                }
            })
            .map_err(|error| {
                Error::LinkMl(format!("Could not start the worker thread: {error}"))
            })?;
        started
            .recv()
            .unwrap_or_else(|_| Err(Error::LinkMl("The worker thread stopped".to_owned())))?;
        Ok(Runtime { jobs, path })
    }

    /// Run `work` on the worker, and return its result here.
    fn call<R: Send + 'static>(
        &self,
        work: impl FnOnce(&Api) -> crate::Result<R> + Send + 'static,
    ) -> crate::Result<R> {
        let (reply, result) = mpsc::sync_channel(1);
        self.jobs
            .send(Box::new(move |api| {
                let _ = reply.send(work(api));
            }))
            .map_err(|_| Error::LinkMl("The worker thread stopped".to_owned()))?;
        result.recv().unwrap_or_else(|_| {
            Err(Error::LinkMl(
                "The call into the library panicked".to_owned(),
            ))
        })
    }

    pub(crate) fn build_info(&self) -> crate::Result<Value> {
        self.call(|api| {
            let mut error = ptr::null_mut();
            let result = unsafe { (api.build_info)(&mut error) };
            let message = api.take(error);
            let text = api.take(result).ok_or_else(|| {
                Error::LinkMl(message.unwrap_or_else(|| "linkml_build_info failed".to_owned()))
            })?;
            parse(&text)
        })
    }

    /// Load a schema from the file system. Returns its handle, 0 if it had fatal problems, and
    /// the validation report.
    pub(crate) fn load_file(
        &self,
        path: CString,
        options: Option<CString>,
    ) -> crate::Result<(i64, Value)> {
        self.call(move |api| {
            let (mut report, mut error) = (ptr::null_mut(), ptr::null_mut());
            let handle =
                unsafe { (api.load_file)(path.as_ptr(), opt(&options), &mut report, &mut error) };
            api.loaded(handle, report, error)
        })
    }

    /// Load a schema from memory, resolving imports against `imports`: the root by its `path`
    /// in `imports`, or from `schema`.
    pub(crate) fn load_string(
        &self,
        path: Option<CString>,
        schema: Option<CString>,
        imports: Vec<(CString, CString)>,
        options: Option<CString>,
    ) -> crate::Result<(i64, Value)> {
        self.call(move |api| {
            let names: Vec<*const c_char> = imports.iter().map(|(name, _)| name.as_ptr()).collect();
            let bodies: Vec<*const c_char> =
                imports.iter().map(|(_, body)| body.as_ptr()).collect();
            let count = c_int::try_from(imports.len())
                .map_err(|_| Error::LinkMl("Too many imports".to_owned()))?;
            let (mut report, mut error) = (ptr::null_mut(), ptr::null_mut());
            let handle = unsafe {
                (api.load_string)(
                    opt(&path),
                    opt(&schema),
                    if count == 0 {
                        ptr::null()
                    } else {
                        names.as_ptr()
                    },
                    if count == 0 {
                        ptr::null()
                    } else {
                        bodies.as_ptr()
                    },
                    count,
                    opt(&options),
                    &mut report,
                    &mut error,
                )
            };
            api.loaded(handle, report, error)
        })
    }

    /// Call a loader, such as `linkml_load_owl`: import a document and load the schema it
    /// describes. Returns the handle, the validation report and what could not be imported.
    pub(crate) fn load_imported(
        &self,
        function: &'static str,
        document: CString,
        options: Option<CString>,
    ) -> crate::Result<(i64, Value, Value)> {
        self.call(move |api| {
            let load: LoadImported = api.symbol(function)?;
            let (mut not_imported, mut report, mut error) =
                (ptr::null_mut(), ptr::null_mut(), ptr::null_mut());
            let handle = unsafe {
                load(
                    document.as_ptr(),
                    opt(&options),
                    &mut not_imported,
                    &mut report,
                    &mut error,
                )
            };
            // Take all three, so none leaks whichever way the call went.
            let message = api.take(error);
            let report = api.take(report);
            let not_imported = api.take(not_imported);
            if let Some(message) = message {
                return Err(failure(message));
            }
            Ok((
                handle,
                parse_or_empty(report)?,
                parse_or_empty(not_imported)?,
            ))
        })
    }

    /// Call a function taking a handle and options, such as a generator, and return its document.
    pub(crate) fn document(
        &self,
        function: &'static str,
        handle: i64,
        options: Option<CString>,
    ) -> crate::Result<String> {
        self.call(move |api| {
            let generate: Document = api.symbol(function)?;
            let mut error = ptr::null_mut();
            let result = unsafe { generate(handle, opt(&options), &mut error) };
            // Take both, so neither leaks whichever way the call went.
            let message = api.take(error);
            match api.take(result) {
                Some(text) => Ok(text),
                None => Err(failure(
                    message.unwrap_or_else(|| format!("{function} failed")),
                )),
            }
        })
    }

    /// Release a schema handle. Releasing one that is already gone does nothing.
    pub(crate) fn close(&self, handle: i64) -> crate::Result<()> {
        self.call(move |api| {
            (api.close)(handle);
            Ok(())
        })
    }
}

type Document = unsafe extern "C" fn(c_longlong, *const c_char, Out) -> *mut c_char;
type LoadImported = unsafe extern "C" fn(*const c_char, *const c_char, Out, Out, Out) -> c_longlong;

/// The library, and the functions that do not depend on a generator. Only used on the worker.
struct Api {
    library: Library,
    build_info: unsafe extern "C" fn(Out) -> *mut c_char,
    load_file: unsafe extern "C" fn(*const c_char, *const c_char, Out, Out) -> c_longlong,
    #[allow(clippy::type_complexity)]
    load_string: unsafe extern "C" fn(
        *const c_char,
        *const c_char,
        *const *const c_char,
        *const *const c_char,
        c_int,
        *const c_char,
        Out,
        Out,
    ) -> c_longlong,
    /// Safe: it takes any handle, and does nothing for one that is not open.
    close: extern "C" fn(c_longlong),
    free: unsafe extern "C" fn(*mut c_char),
}

impl Api {
    /// Load the library on this thread, and claim this thread for the calls into it.
    fn load(path: &Path) -> crate::Result<Api> {
        let library = unsafe { Library::new(path) }.map_err(|error| {
            Error::LinkMl(format!("Could not load {}: {error}", path.display()))
        })?;
        let api = Api {
            build_info: symbol(&library, "linkml_build_info")?,
            load_file: symbol(&library, "linkml_load_file")?,
            load_string: symbol(&library, "linkml_load_string")?,
            close: symbol(&library, "linkml_close")?,
            free: symbol(&library, "linkml_free")?,
            library,
        };

        // The library constructor recorded the stack bottom several frames below where the calls
        // arrive from. Record it again from here.
        let init_threads: extern "C" fn() -> c_int = api.symbol("linkml_init_threads")?;
        init_threads();
        let abi_version: extern "C" fn() -> c_int = api.symbol("linkml_abi_version")?;
        let version = abi_version();
        if version != EXPECTED_ABI_VERSION {
            return Err(Error::LinkMl(format!(
                "{} speaks ABI version {version}, but this crate expects {EXPECTED_ABI_VERSION}. \
                 Use the library of the same release as the crate.",
                path.display()
            )));
        }
        Ok(api)
    }

    fn symbol<T: Copy>(&self, name: &str) -> crate::Result<T> {
        symbol(&self.library, name)
    }

    /// Read a string the library allocated, and release it. None if the pointer is NULL.
    fn take(&self, pointer: *mut c_char) -> Option<String> {
        if pointer.is_null() {
            return None;
        }
        let text = unsafe { CStr::from_ptr(pointer) }
            .to_string_lossy()
            .into_owned();
        unsafe { (self.free)(pointer) };
        Some(text)
    }

    fn loaded(
        &self,
        handle: c_longlong,
        report: *mut c_char,
        error: *mut c_char,
    ) -> crate::Result<(i64, Value)> {
        let message = self.take(error);
        let report = self.take(report);
        if let Some(message) = message {
            return Err(Error::LinkMl(message));
        }
        Ok((handle, parse_or_empty(report)?))
    }
}

/// An exported function, by name. `T` must be its type, and a safe `extern "C" fn` only for a
/// function that takes no pointers.
fn symbol<T: Copy>(library: &Library, name: &str) -> crate::Result<T> {
    unsafe { library.get::<T>(name.as_bytes()) }
        .map(|symbol| *symbol)
        .map_err(|error| Error::LinkMl(format!("The library has no {name}: {error}")))
}

fn opt(text: &Option<CString>) -> *const c_char {
    text.as_ref().map_or(ptr::null(), |text| text.as_ptr())
}

fn parse(text: &str) -> crate::Result<Value> {
    serde_json::from_str(text)
        .map_err(|error| Error::LinkMl(format!("The library returned invalid JSON: {error}")))
}

fn parse_or_empty(text: Option<String>) -> crate::Result<Value> {
    match text {
        Some(text) if !text.is_empty() => parse(&text),
        _ => Ok(Value::Object(Default::default())),
    }
}

/// The error for a failure the library reported in `*error`.
///
/// A schema or ontology that can't be converted comes as a validation report in JSON, with one
/// `SchemaConversionError` issue. Anything else comes as a plain message.
fn failure(message: String) -> Error {
    if message.starts_with('{') {
        if let Ok(report) = serde_json::from_str::<Value>(&message) {
            if let Some(issue) = report["issues"].get(0) {
                if issue["issue_type"] == "SchemaConversionError" {
                    return Error::SchemaConversion(issue.clone());
                }
            }
        }
    }
    Error::LinkMl(message)
}
