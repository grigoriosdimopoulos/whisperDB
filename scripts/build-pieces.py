#!/usr/bin/env python3
"""Writes down how the model files look that the app suggests, piece by piece.

    scripts/build-pieces.py <file> [<file> ...] > app/src/main/assets/pieces.txt

One line for every file: its name as its page calls it, its size, and the first eight bytes
of the SHA-256 of every 16 MiB of it. With them the app finds out whether a download is
damaged, and where: see app/src/main/java/com/whisperlm/app/ml/models/Fingerprint.kt.
"""
import hashlib
import pathlib
import sys

PIECE = 1 << 24

for path in map(pathlib.Path, sys.argv[1:]):
    with path.open("rb") as file:
        marks = [hashlib.sha256(piece).hexdigest()[:16] for piece in iter(lambda: file.read(PIECE), b"")]
    print(path.name, path.stat().st_size, "".join(marks))
