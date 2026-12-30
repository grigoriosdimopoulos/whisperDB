#!/usr/bin/env bash
# Fetches the pinned third-party sources and the small bundled models.
# Everything is pinned (git commit or SHA-256), so a build today and a build in
# a year use exactly the same inputs.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
THIRD_PARTY="$ROOT/third_party"
ASSETS="$ROOT/app/src/main/assets/models"
mkdir -p "$THIRD_PARTY" "$ASSETS"

fetch_git() { # name url commit
  local dir="$THIRD_PARTY/$1" url="$2" commit="$3"
  if [ "$(git -C "$dir" rev-parse HEAD 2>/dev/null || true)" = "$commit" ] && [ -e "$dir/.git" ]; then
    echo "ok      $1 @ ${commit:0:10}"
    return
  fi
  echo "fetch   $1 @ ${commit:0:10}"
  rm -rf "$dir"
  git init -q "$dir"
  git -C "$dir" remote add origin "$url"
  local n
  for n in 1 2 3 4; do
    if GIT_LFS_SKIP_SMUDGE=1 git -C "$dir" fetch -q --depth 1 origin "$commit"; then break; fi
    [ "$n" = 4 ] && { echo "could not fetch $1" >&2; exit 1; }
    sleep $((n * 4))
  done
  git -C "$dir" -c advice.detachedHead=false checkout -q FETCH_HEAD
}

# Changes one fetched source. There is one patch for each at most: whatever else was changed there is undone first.
patch_git() { # name patch
  local dir="$THIRD_PARTY/$1" patch="$ROOT/scripts/patches/$2"
  if git -C "$dir" apply --reverse --check "$patch" 2>/dev/null; then
    echo "ok      $1 with $2"
    return
  fi
  echo "patch   $1 with $2"
  git -C "$dir" checkout -q -- .
  git -C "$dir" apply "$patch"
}

fetch_file() { # target url sha256
  local out="$1" url="$2" sha="$3"
  if [ -f "$out" ] && echo "$sha  $out" | sha256sum -c --status; then
    echo "ok      $(basename "$out")"
    return
  fi
  echo "fetch   $(basename "$out")"
  curl -fsSL --retry 4 --retry-delay 4 --retry-all-errors -o "$out.part" "$url"
  if ! echo "$sha  $out.part" | sha256sum -c --status; then
    echo "checksum mismatch for $url" >&2
    sha256sum "$out.part" >&2
    rm -f "$out.part"
    exit 1
  fi
  mv "$out.part" "$out"
}

# --- native engines -----------------------------------------------------------
# llama.cpp b13710 (its ggml is shared with whisper.cpp), whisper.cpp v1.9.6
fetch_git llama.cpp      https://github.com/ggml-org/llama.cpp        5090ef2882aa8c665218b633b840ef48afd186c0
patch_git llama.cpp      ggml-threads-give-way.patch
fetch_git whisper.cpp    https://github.com/ggml-org/whisper.cpp      96ec4d9823e9d0211944172da35f9f29134af990
fetch_git OpenCL-Headers https://github.com/KhronosGroup/OpenCL-Headers 7bb4d0f409b4f8087e1a978f67f508d6fe9f2e7f

# --- small bundled models -----------------------------------------------------
HF=https://huggingface.co
# Silero VAD v6.2 in ggml format (MIT): finds where there is speech.
fetch_file "$ASSETS/silero-vad.bin" \
  "$HF/ggml-org/whisper-vad/resolve/9ffd54a1e1ee413ddf265af9913beaf518d1639b/ggml-silero-v6.2.0.bin" \
  2aa269b785eeb53a82983a20501ddf7c1d9c48e33ab63a41391ac6c9f7fb6987
# pyannote segmentation 3.0, int8 ONNX (MIT): finds who speaks when, in 10 s windows.
fetch_file "$ASSETS/speaker-segmentation.onnx" \
  "$HF/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/9403a6902bb58e3d5ae8c7e77c3422de279db2e0/model.int8.onnx" \
  d582f4b4c6b48205de7e0643c57df0df5615a3c176189be3fc461e9d18827b5d
# WeSpeaker CAM++ LM, trained on VoxCeleb (Apache-2.0): voice print of a speaker.
fetch_file "$ASSETS/speaker-embedding.onnx" \
  "$HF/Wespeaker/wespeaker-voxceleb-campplus-LM/resolve/c5e01c6fcffcce160861e7e79782828320192b5c/voxceleb_CAM%2B%2B_LM.onnx" \
  1068e4ac3a76bb9c769e6816ef30bf89363f6e966f1d938210cb8ed4038f8e93

echo "Dependencies ready."
