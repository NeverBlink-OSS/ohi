#!/usr/bin/env bash
# Run from the repository root. Build and exercise both native CLI executables, with the
# `checkNativeImage` commands of the two modules.
set -euo pipefail

mill=./mill
if [ "${RUNNER_OS:-$(uname -s)}" = Windows ]; then
  mill=./mill.bat
fi

"$mill" --no-server cli.jvm.checkNativeImage
"$mill" --no-server cli.ohi.jvm.checkNativeImage
