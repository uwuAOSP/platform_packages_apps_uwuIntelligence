#!/bin/bash
#
# SPDX-FileCopyrightText: The uwuAOSP Project
# SPDX-License-Identifier: Apache-2.0
#

# Run before Soong scans asset_dirs. Keep the compressed parts and temporary
# files outside assets so they are never packaged alongside the models.
(
    set -euo pipefail
    export LC_ALL=C
    cd "$(dirname "${BASH_SOURCE[0]}")"

    restore_model() {
        local target="$1" expected="$2" archive="voice/models/${1##*/}.gz"
        if [[ -f "$target" ]] && printf '%s  %s\n' "$expected" "$target" | sha256sum -c --status; then
            return 0
        fi

        echo "uwuAssistant: restoring $target"
        tmp=$(mktemp .voice-model.XXXXXXXX)
        trap 'rm -f -- "$tmp"' EXIT
        if ! cat "$archive".part[0-9][0-9] | gzip -dc > "$tmp" ||
            ! printf '%s  %s\n' "$expected" "$tmp" | sha256sum -c --status; then
            echo "uwuAssistant: missing or damaged parts for $target in voice/models" >&2
            exit 1
        fi
        chmod 0644 "$tmp"
        mv -f -- "$tmp" "$target"
        trap - EXIT
    }

    restore_model assets/melo/model.onnx bf30582eb1b012250a35b1a4a80e7dfbcf8485e7bb9de0d95efbbeef0e4ad86d
    restore_model assets/zipformer/encoder.int8.onnx 5ac51e27981bb4dab01bb9be4958453ba50c3b61c063ddda0eab23fd3671aa4f
)
