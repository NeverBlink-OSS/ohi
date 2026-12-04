#!/usr/bin/env bash
# Run from the repository root with Java available. Takes about eleven minutes. Mill makes the
# virtualenv for check-production.py, with the ohi-sdk release of `cli.production.baseline`.
# Fails when api.ohi.dev stops working for the clients of the baseline release, or serves a
# search hit or publication that does not match the contract schemas in model/ohi/v2.
set -euo pipefail

baseline=$(./mill --no-server --ticker false show cli.production.baseline | tr -d '"')

temporary=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/ohi-production.XXXXXX")
trap 'rm -rf "$temporary"' EXIT

bash cli/contract/schemas.sh model/ohi/v2 "$temporary"

# Without LINKML_SCALA_MODIFY_PROFILE the installer offers to put the temporary directory on the PATH.
LINKML_SCALA_VERSION="v$baseline" LINKML_SCALA_INSTALL_DIR="$temporary" LINKML_SCALA_MODIFY_PROFILE=no \
  bash cli/install.sh
./mill --no-server cli.production.check "$temporary/ohi" "$temporary"
