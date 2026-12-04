//! Finds the ohi LinkML shared library, and tells the crate where it is.
//!
//! The library is the one `LINKML_SCALA_LIB` points at, a file or the directory containing it.
//! Otherwise, with the `download` feature, it is the library of the release in
//! `library-release.txt`, downloaded from GitHub and checked against the SHA-256 in
//! `checksums.txt`.
//!
//! The crate gets its path as `OHI_LINKML_LIB`, and a copy goes next to the binaries in the target
//! directory, so a binary can be shipped with the library beside it.

use std::env;
use std::fs;
use std::path::{Path, PathBuf};

fn main() {
    println!("cargo:rerun-if-env-changed=LINKML_SCALA_LIB");
    println!("cargo:rerun-if-changed=checksums.txt");
    println!("cargo:rerun-if-changed=library-release.txt");

    let out = PathBuf::from(env::var_os("OUT_DIR").expect("cargo sets OUT_DIR"));
    let library = match env::var_os("LINKML_SCALA_LIB") {
        Some(given) => Some(given_library(Path::new(&given))),
        None => download::library(&out),
    };
    let Some(library) = library else { return };

    // OUT_DIR is <profile>/build/<package>-<hash>/out, or <profile>/build/<package>/<hash>/out
    // with the newer layout of the build directory
    let build = out
        .ancestors()
        .find(|dir| dir.file_name().is_some_and(|name| name == "build"));
    if let Some(profile) = build.and_then(Path::parent) {
        let copy = profile.join(library_name());
        if copy != library {
            if let Err(error) = fs::copy(&library, &copy) {
                println!(
                    "cargo:warning=Could not copy {} to {}: {error}",
                    library.display(),
                    copy.display()
                );
            }
        }
    }
    println!("cargo:rustc-env=OHI_LINKML_LIB={}", library.display());
}

/// The library `LINKML_SCALA_LIB` points at.
fn given_library(given: &Path) -> PathBuf {
    let library = if given.is_dir() {
        given.join(library_name())
    } else {
        given.to_path_buf()
    };
    if !library.is_file() {
        panic!(
            "LINKML_SCALA_LIB points at {}, which is not a file",
            library.display()
        );
    }
    println!("cargo:rerun-if-changed={}", library.display());
    fs::canonicalize(&library).unwrap_or(library)
}

/// The file name of the library on the target.
fn library_name() -> &'static str {
    match env::var("CARGO_CFG_TARGET_OS").as_deref() {
        Ok("macos") => "libohi_linkml.dylib",
        Ok("windows") => "libohi_linkml.dll",
        _ => "libohi_linkml.so",
    }
}

#[cfg(not(feature = "download"))]
mod download {
    use std::path::{Path, PathBuf};

    pub fn library(_out: &Path) -> Option<PathBuf> {
        None
    }
}

#[cfg(feature = "download")]
mod download {
    use std::env;
    use std::fs;
    use std::io::{Cursor, Read};
    use std::path::{Path, PathBuf};

    use sha2::{Digest, Sha256};

    use super::library_name;

    const RELEASES: &str = "https://github.com/NeverBlink-OSS/ohi/releases/download";

    /// The library of this release, downloaded into `out` unless it is there already. None, with a
    /// warning, if there is none to download.
    pub fn library(out: &Path) -> Option<PathBuf> {
        // docs.rs builds without network access, and needs no library to document the crate.
        if env::var_os("DOCS_RS").is_some() {
            return None;
        }
        let Some(platform) = platform() else {
            warn("There is no released ohi LinkML library for this target");
            return None;
        };
        let archive = if platform.starts_with("windows-") {
            format!("ohi-linkml-lib-{platform}.zip")
        } else {
            format!("ohi-linkml-lib-{platform}.tar.gz")
        };
        let Some(expected) = checksum(&archive) else {
            warn("This is not a released crate, so there is no library to download");
            return None;
        };

        let library = out.join(library_name());
        let marker = out.join("library.sha256");
        if library.is_file() && fs::read_to_string(&marker).ok().as_deref() == Some(&expected) {
            return Some(library);
        }

        let release = manifest_file("library-release.txt")
            .expect("`./mill rust.crate` writes library-release.txt with checksums.txt");
        let url = format!("{RELEASES}/{}/{archive}", release.trim());
        let bytes = fetch(&url).unwrap_or_else(|error| {
            panic!("Could not download the ohi LinkML library from {url}: {error}{HINT}")
        });
        let actual = format!("{:x}", Sha256::digest(&bytes));
        if actual != expected {
            panic!("{url} has SHA-256 {actual}, but checksums.txt says {expected}{HINT}");
        }
        let contents = if archive.ends_with(".zip") {
            unzip(&bytes)
        } else {
            untar(&bytes)
        }
        .unwrap_or_else(|error| panic!("Could not read {archive}: {error}"));
        fs::write(&library, contents).expect("could not write the library to OUT_DIR");
        fs::write(&marker, &expected).expect("could not write to OUT_DIR");
        Some(library)
    }

    const HINT: &str = "\nTo use a library you already have, set LINKML_SCALA_LIB to its path.";

    fn warn(why: &str) {
        println!(
            "cargo:warning={why}. Set LINKML_SCALA_LIB to the library at build or run time, or \
             the crate fails when it first calls into it."
        );
    }

    /// The platform part of the archive's name, as in `NativeLibArchive` in mill-build.
    fn platform() -> Option<&'static str> {
        let os = env::var("CARGO_CFG_TARGET_OS").ok()?;
        let arch = env::var("CARGO_CFG_TARGET_ARCH").ok()?;
        let target_env = env::var("CARGO_CFG_TARGET_ENV").unwrap_or_default();
        Some(match (os.as_str(), arch.as_str()) {
            // The library links against glibc
            ("linux", "x86_64") if target_env == "gnu" => "linux-x86_64",
            ("linux", "aarch64") if target_env == "gnu" => "linux-arm64",
            ("macos", "x86_64") => "macos-x86_64",
            ("macos", "aarch64") => "macos-arm64",
            ("windows", "x86_64") => "windows-x86_64",
            ("windows", "aarch64") => "windows-arm64",
            _ => return None,
        })
    }

    /// The SHA-256 of `archive` in `checksums.txt`, which has the format of `sha256sum`.
    fn checksum(archive: &str) -> Option<String> {
        let text = manifest_file("checksums.txt")?;
        text.lines().find_map(|line| {
            let (hash, name) = line.split_once(char::is_whitespace)?;
            (name.trim_start().trim_start_matches('*') == archive).then(|| hash.to_lowercase())
        })
    }

    /// A file next to `Cargo.toml`, which `./mill rust.crate` writes.
    fn manifest_file(name: &str) -> Option<String> {
        let path = Path::new(&env::var_os("CARGO_MANIFEST_DIR")?).join(name);
        fs::read_to_string(path).ok()
    }

    fn fetch(url: &str) -> Result<Vec<u8>, ureq::Error> {
        ureq::get(url)
            .call()?
            .body_mut()
            .with_config()
            .limit(256 * 1024 * 1024)
            .read_to_vec()
    }

    fn untar(bytes: &[u8]) -> std::io::Result<Vec<u8>> {
        let mut archive = tar::Archive::new(flate2::read::GzDecoder::new(bytes));
        for entry in archive.entries()? {
            let mut entry = entry?;
            if entry
                .path()?
                .file_name()
                .is_some_and(|name| name == library_name())
            {
                let mut contents = Vec::new();
                entry.read_to_end(&mut contents)?;
                return Ok(contents);
            }
        }
        Err(std::io::Error::other(format!(
            "it has no {}",
            library_name()
        )))
    }

    fn unzip(bytes: &[u8]) -> std::io::Result<Vec<u8>> {
        let mut archive = zip::ZipArchive::new(Cursor::new(bytes))?;
        for index in 0..archive.len() {
            let mut entry = archive.by_index(index)?;
            if entry.name()?.rsplit('/').next() == Some(library_name()) {
                let mut contents = Vec::new();
                entry.read_to_end(&mut contents)?;
                return Ok(contents);
            }
        }
        Err(std::io::Error::other(format!(
            "it has no {}",
            library_name()
        )))
    }
}
