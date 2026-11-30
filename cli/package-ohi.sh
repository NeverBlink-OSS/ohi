#!/usr/bin/env bash
# Run from the repository root. Stage SDK metadata and license without changing the checkout.
# Arguments: python|npm|cargo, output directory, optional release version.
# For cargo, the crate goes to <output>/ohi-sdk/, ready for `cargo publish`.
set -euo pipefail

kind=$1
mkdir -p "$2"
destination=$(cd "$2" && pwd)
version=${3:-}
temporary=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/ohi-package.XXXXXX")
trap 'rm -rf "$temporary"' EXIT

case "$kind" in
  python)
    cp -R ohi/python "$temporary/package"
    cp LICENSE "$temporary/package/LICENSE"
    python - "$temporary/package/pyproject.toml" "$version" <<'PY'
import json
from pathlib import Path
import sys

path = Path(sys.argv[1])
text = path.read_text()
if sys.argv[2]:
    old = 'version = "0.0.0"'
    if text.count(old) != 1:
        raise SystemExit("Expected one development version in pyproject.toml.")
    text = text.replace(old, f"version = {json.dumps(sys.argv[2])}", 1)
path.write_text(text)
PY
    python -m build --outdir "$destination" "$temporary/package"
    ;;
  npm)
    mkdir "$temporary/package"
    cp ohi/typescript/package.json ohi/typescript/README.md "$temporary/package/"
    cp -R ohi/typescript/dist "$temporary/package/dist"
    cp LICENSE "$temporary/package/LICENSE"
    (
      cd "$temporary/package"
      if [ -n "$version" ]; then
        npm version "$version" --no-git-tag-version --ignore-scripts
      fi
      npm pack --pack-destination "$destination"
    )
    ;;
  cargo)
    mkdir "$destination/ohi-sdk"
    cp -R ohi/rust/Cargo.toml ohi/rust/Cargo.lock ohi/rust/README.md ohi/rust/src "$destination/ohi-sdk/"
    cp LICENSE "$destination/ohi-sdk/LICENSE"
    if [ -n "$version" ]; then
      manifest="$destination/ohi-sdk/Cargo.toml"
      if [ "$(grep -c '^version = "0.0.0"$' "$manifest")" != 1 ]; then
        echo "Expected one development version in Cargo.toml." >&2
        exit 1
      fi
      sed "s/^version = \"0.0.0\"$/version = \"$version\"/" "$manifest" > "$temporary/Cargo.toml"
      mv "$temporary/Cargo.toml" "$manifest"
    fi
    # Also builds the crate, so it fails if a file is missing
    cargo package --manifest-path "$destination/ohi-sdk/Cargo.toml"
    ;;
  *)
    echo "Expected package kind python, npm or cargo, received '$kind'." >&2
    exit 1
    ;;
esac
