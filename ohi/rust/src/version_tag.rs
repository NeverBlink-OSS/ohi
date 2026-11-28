//! Which release `namespace/name@version` asks for. Revisions of a version are named
//! `{original}-revision-{id}`:
//!
//! - `1.0`: the latest revision of 1.0, or 1.0 if it has none
//! - `1.0-revision-2026-12-31`: exactly that revision
//! - `1.0-no-revision`: 1.0 without its revisions

const REVISION_SEPARATOR: &str = "-revision-";
const NO_REVISION_SUFFIX: &str = "-no-revision";

#[derive(Debug, PartialEq)]
pub(crate) struct VersionTag<'a> {
    /// The version as first published.
    pub original: &'a str,
    /// The exact version, or `None` for the latest revision of `original`.
    pub exact: Option<&'a str>,
}

pub(crate) fn parse_version_tag(version: &str) -> VersionTag<'_> {
    if let Some(original) = version.strip_suffix(NO_REVISION_SUFFIX).filter(|o| !o.is_empty()) {
        return VersionTag { original, exact: Some(original) };
    }
    match version.find(REVISION_SEPARATOR) {
        Some(at) if at > 0 => VersionTag { original: &version[..at], exact: Some(version) },
        _ => VersionTag { original: version, exact: None },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tag<'a>(original: &'a str, exact: Option<&'a str>) -> VersionTag<'a> {
        VersionTag { original, exact }
    }

    #[test]
    fn a_version_requests_its_latest_revision() {
        assert_eq!(parse_version_tag("1.0"), tag("1.0", None));
    }

    #[test]
    fn a_revision_requests_exactly_that_revision() {
        assert_eq!(parse_version_tag("1.0-revision-2026-12-31"), tag("1.0", Some("1.0-revision-2026-12-31")));
    }

    #[test]
    fn no_revision_requests_the_version_without_its_revisions() {
        assert_eq!(parse_version_tag("1.0-no-revision"), tag("1.0", Some("1.0")));
    }

    #[test]
    fn a_version_that_is_only_a_suffix_is_kept_as_it_is() {
        assert_eq!(parse_version_tag("-no-revision"), tag("-no-revision", None));
        assert_eq!(parse_version_tag("-revision-1"), tag("-revision-1", None));
    }
}
