#!/usr/bin/env bash
set -euo pipefail

SHERPA_VERSION="2.0.4"
AAR_NAME="sherpa-onnx-${SHERPA_VERSION}.aar"
AAR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/${AAR_NAME}"
DEST_DIR="app/libs"
DEST_FILE="${DEST_DIR}/${AAR_NAME}"

mkdir -p "${DEST_DIR}"

if [[ -f "${DEST_FILE}" && -s "${DEST_FILE}" ]]; then
    echo "Already present: ${DEST_FILE}"
    exit 0
fi

echo "Downloading ${AAR_NAME} from v${SHERPA_VERSION}..."
curl -fL --retry 3 --retry-delay 2 -o "${DEST_FILE}.part" "${AAR_URL}"
mv "${DEST_FILE}.part" "${DEST_FILE}"
ls -lh "${DEST_FILE}"
echo "Done."
