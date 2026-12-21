#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
HELPER_DIR="${ROOT_DIR}/tailnet-helper"
DIST_DIR="${HELPER_DIR}/dist"

HOST_ONLY=0
if [[ "${1:-}" == "--host-only" ]]; then
  HOST_ONLY=1
fi

command -v go >/dev/null 2>&1 || { echo "Error: 'go' is not installed (Arch: sudo pacman -S go)" >&2; exit 1; }
command -v gzip >/dev/null 2>&1 || { echo "Error: 'gzip' is not installed" >&2; exit 1; }
command -v sha256sum >/dev/null 2>&1 || { echo "Error: 'sha256sum' is not installed" >&2; exit 1; }

mkdir -p "${DIST_DIR}"
rm -f "${DIST_DIR}"/*.gz "${DIST_DIR}/manifest.sha256"

cd "${HELPER_DIR}"

# Ensure go.sum and tailscale.com match the installed Go toolchain cleanly.
if [[ ! -f go.sum ]]; then
  echo "==> Resolving tailscale.com/tsnet dependencies..."
  go mod tidy
fi

if [[ "${HOST_ONLY}" -eq 1 ]]; then
  HOST_OS="$(go env GOOS)"
  HOST_ARCH="$(go env GOARCH)"
  TARGETS=("${HOST_OS}/${HOST_ARCH}")
  echo "==> Building host-only helper target: ${TARGETS[0]}"
else
  TARGETS=(
    "linux/amd64"
    "linux/arm64"
    "windows/amd64"
    "windows/arm64"
    "darwin/amd64"
    "darwin/arm64"
  )
  echo "==> Cross-compiling static tailnet-helper binaries for 6 targets..."
fi

MANIFEST="${DIST_DIR}/manifest.sha256"
: > "${MANIFEST}"

for target in "${TARGETS[@]}"; do
  GOOS="${target%/*}"
  GOARCH="${target#*/}"
  EXT=""
  if [[ "${GOOS}" == "windows" ]]; then
    EXT=".exe"
  fi
  BIN_NAME="tailnet-helper-${GOOS}-${GOARCH}${EXT}"
  OUT_BIN="${DIST_DIR}/${BIN_NAME}"

  echo "  -> ${GOOS}/${GOARCH}"
  CGO_ENABLED=0 GOOS="${GOOS}" GOARCH="${GOARCH}" \
    go build -trimpath -ldflags="-s -w" -o "${OUT_BIN}" .

  # Record SHA-256 of the uncompressed binary for extraction verification.
  RAW_SUM="$(sha256sum "${OUT_BIN}" | awk '{print $1}')"
  echo "${BIN_NAME}=${RAW_SUM}" >> "${MANIFEST}"

  gzip -9 -f "${OUT_BIN}"
done

echo "==> Done. Compressed helpers written to ${DIST_DIR}:"
ls -lh "${DIST_DIR}"
