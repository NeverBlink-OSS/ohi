#!/usr/bin/env bash
#
# Lay out the neverblink-linkml crate of a release, ready for `cargo publish`.
#
# Usage: rust/package.sh <version> <SHA256SUMS> <out-dir> [library-version]
#
#   version          e.g. 0.13.2 (no leading v)
#   SHA256SUMS       the checksums of the release whose library archives build.rs downloads
#   out-dir          the crate goes to <out-dir>/neverblink-linkml/
#   library-version  the release of those archives, if not <version>, e.g. for a pre-release
#
# Also runs `cargo package`, which builds the crate, so it downloads and checks the libraries of
# the release for this machine. They must be published first.

set -euo pipefail

if [ "$#" -lt 3 ] || [ "$#" -gt 4 ]; then
  sed -n '2,13p' "$0" >&2
  exit 2
fi

version="$1"
sums="$2"
library_version="${4:-$1}"
mkdir -p "$3"
crate="$(cd "$3" && pwd)/neverblink-linkml"
repo_root="$(cd "$(dirname "$0")/.." && pwd)"

rm -rf "$crate"
mkdir "$crate"
cp -R "$repo_root/rust/Cargo.toml" "$repo_root/rust/Cargo.lock" "$repo_root/rust/README.md" \
  "$repo_root/rust/build.rs" "$repo_root/rust/src" "$crate/"
cp "$repo_root/LICENSE" "$crate/LICENSE"

manifest="$crate/Cargo.toml"
if [ "$(grep -c '^version = "0.0.0"$' "$manifest")" != 1 ]; then
  echo "Expected one development version in Cargo.toml." >&2
  exit 1
fi
sed -i.bak "s/^version = \"0.0.0\"$/version = \"$version\"/" "$manifest"
rm "$manifest.bak"

grep ' \*\?ohi-linkml-lib-' "$sums" >"$crate/checksums.txt" || {
  echo "No library archives in $sums." >&2
  exit 1
}
echo "v$library_version" >"$crate/library-release.txt"

# The library must come from the release, not from the environment.
env -u LINKML_SCALA_LIB cargo package --manifest-path "$manifest" --allow-dirty
