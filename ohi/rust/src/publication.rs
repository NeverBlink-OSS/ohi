//! Decode publication metadata without fetching its references.

use std::collections::HashSet;
use std::fmt;

use serde::de::DeserializeOwned;
use serde_json::{Map, Value};

use crate::{ArtifactOrigin, Format, Publication};

/// Required lists. The generated model would turn a missing list into an empty one.
const PUBLICATION_LISTS: &[&str] =
    &["artifacts", "authors", "dependencies", "keywords", "licenses", "original_sources", "publishers"];
const ARTIFACT_LISTS: &[&str] = &["roots"];

/// Invalid publication metadata or search response.
#[derive(Debug, Clone, PartialEq)]
pub struct InvalidMetadata(String);

impl InvalidMetadata {
    pub(crate) fn new(message: impl Into<String>) -> Self {
        InvalidMetadata(message.into())
    }
}

impl fmt::Display for InvalidMetadata {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for InvalidMetadata {}

impl From<serde_json::Error> for InvalidMetadata {
    fn from(error: serde_json::Error) -> Self {
        InvalidMetadata(error.to_string())
    }
}

/// Whether a value is a string that the enum `T` doesn't know, so newer than this SDK.
pub(crate) fn is_new<T: DeserializeOwned>(value: Option<&Value>) -> bool {
    matches!(value, Some(text @ Value::String(_)) if T::deserialize(text).is_err())
}

/// Checks that each of `keys` is an array in `object`.
pub(crate) fn require_lists(object: &Map<String, Value>, keys: &[&str]) -> Result<(), InvalidMetadata> {
    for key in keys {
        if !object.get(*key).is_some_and(Value::is_array) {
            return Err(InvalidMetadata::new(format!("{key} must be a list")));
        }
    }
    Ok(())
}

/// Decodes publication metadata. Drops unknown fields, and artifacts with a format or origin
/// newer than this SDK. `published_at` is kept as is, unchecked.
pub fn decode_publication(text: &str) -> Result<Publication, InvalidMetadata> {
    let mut data: Value = serde_json::from_str(text)?;
    let object = data.as_object_mut().ok_or_else(|| InvalidMetadata::new("a publication must be an object"))?;
    require_lists(object, PUBLICATION_LISTS)?;
    if let Some(Value::Array(artifacts)) = object.get_mut("artifacts") {
        let any = !artifacts.is_empty();
        artifacts.retain(|artifact| {
            !(is_new::<Format>(artifact.get("format")) || is_new::<ArtifactOrigin>(artifact.get("origin")))
        });
        if any && artifacts.is_empty() {
            return Err(InvalidMetadata::new("publication has no artifacts that this SDK version supports"));
        }
        for artifact in artifacts {
            let artifact = artifact.as_object().ok_or_else(|| InvalidMetadata::new("an artifact must be an object"))?;
            require_lists(artifact, ARTIFACT_LISTS)?;
        }
    }
    let publication: Publication = serde_json::from_value(data)?;
    if publication.preferred_prefix.is_some() && publication.namespace_iri.is_none() {
        return Err(InvalidMetadata::new("preferred_prefix requires namespace_iri"));
    }
    if !unique(publication.artifacts.iter().map(|artifact| &artifact.url)) {
        return Err(InvalidMetadata::new("artifacts must have unique URLs"));
    }
    if !unique(publication.dependencies.iter().map(|dependency| &dependency.base_url)) {
        return Err(InvalidMetadata::new("dependencies must have unique base_url values"));
    }
    if publication.dependencies.iter().any(|dependency| dependency.base_url == publication.base_url) {
        return Err(InvalidMetadata::new("dependencies must not contain the publication itself"));
    }
    Ok(publication)
}

fn unique<T: Eq + std::hash::Hash>(values: impl Iterator<Item = T>) -> bool {
    let mut seen = HashSet::new();
    values.into_iter().all(|value| seen.insert(value))
}
