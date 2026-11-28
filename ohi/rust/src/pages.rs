//! Links to pages on ohi.dev.

use crate::{Publication, SearchHit};

/// Identifies one release: a [`Publication`], a [`SearchHit`], or a `(namespace, name, version)`.
pub trait Release {
    fn namespace(&self) -> &str;
    fn name(&self) -> &str;
    fn version(&self) -> &str;
}

impl Release for Publication {
    fn namespace(&self) -> &str {
        &self.namespace
    }
    fn name(&self) -> &str {
        &self.name
    }
    fn version(&self) -> &str {
        &self.version
    }
}

impl Release for SearchHit {
    fn namespace(&self) -> &str {
        &self.namespace
    }
    fn name(&self) -> &str {
        &self.name
    }
    fn version(&self) -> &str {
        &self.version
    }
}

impl Release for (&str, &str, &str) {
    fn namespace(&self) -> &str {
        self.0
    }
    fn name(&self) -> &str {
        self.1
    }
    fn version(&self) -> &str {
        self.2
    }
}

/// The page of one release on ohi.dev, such as `https://ohi.dev/o/w3c/sosa@2017`.
pub fn ohi_release_page(release: &impl Release) -> String {
    format!(
        "https://ohi.dev/o/{}/{}@{}",
        uri_component(release.namespace()),
        uri_component(release.name()),
        uri_component(release.version())
    )
}

/// Percent-encodes like JavaScript's `encodeURIComponent`.
pub(crate) fn uri_component(value: &str) -> String {
    let mut encoded = String::with_capacity(value.len());
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || b"-_.!~*'()".contains(&byte) {
            encoded.push(byte as char);
        } else {
            encoded.push_str(&format!("%{byte:02X}"));
        }
    }
    encoded
}
