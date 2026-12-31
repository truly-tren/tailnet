#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

"${ROOT_DIR}/scripts/build-helper.sh" "${@}"

GRADLE_BIN="gradle"
if [[ -x "${ROOT_DIR}/gradlew" ]]; then
  GRADLE_BIN="${ROOT_DIR}/gradlew"
elif ! command -v gradle >/dev/null 2>&1; then
  echo "Error: neither ./gradlew nor system 'gradle' found" >&2
  exit 1
fi

echo "==> Building tailnet-core tests and Fabric JAR (26.4.1)..."
"${GRADLE_BIN}" :tailnet-core:test :fabric-26.4.1:build

echo "==> Build complete:"
ls -lh "${ROOT_DIR}/fabric-26.4.1/build/libs/"*.jar
