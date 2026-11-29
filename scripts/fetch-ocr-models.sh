#!/usr/bin/env bash
set -euo pipefail

assets_dir=$(cd "$(dirname "$0")/../app/src/main/assets" && pwd)
cd "$assets_dir"
mkdir -p models
source='https://lab.ndl.go.jp/dataset/ndlocr-lite/onnx/v2'
while read -r checksum path; do
    if printf '%s  %s\n' "$checksum" "$path" | sha256sum --check --status; then
        continue
    fi
    if [[ "$path" != models/*.onnx ]]; then
        printf 'Invalid content for %s\n' "$path" >&2
        exit 1
    fi
    temporary=$(mktemp "$path.XXXXXXXX")
    trap 'rm -f "$temporary"' EXIT
    curl -fLSs --retry 2 --max-time 180 "$source/${path##*/}" -o "$temporary"
    printf '%s  %s\n' "$checksum" "$temporary" | sha256sum --check --status
    mv -- "$temporary" "$path"
    trap - EXIT
done < ocr-models.sha256
sha256sum --check ocr-models.sha256
