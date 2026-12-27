#!/usr/bin/env python3
"""Builds the Greek word graphs that the speech engine consults while it writes.

    scripts/build-lexicon.py <dictionary-el folder> <el_full.txt> [output folder]

Two lists go in, and each becomes a file of its own because their licences differ:

  el-words.bin   the spelling dictionary el_GR ("elspell"), all inflected forms.
                 npm package dictionary-el 4.0.0, GPL-2.0 or LGPL-2.1 or MPL-1.1.
  el-spoken.bin  words of film subtitles that the dictionary lacks: names, slang,
                 foreign words. github.com/hermitdave/FrequencyWords,
                 content/2018/el/el_full.txt, CC-BY-SA 4.0.

The format is described in app/src/main/cpp/core/lexicon.h.
"""
import bisect
import pathlib
import re
import struct
import sys
import unicodedata

# The same row of letters as in app/src/main/cpp/core/letters.cpp.
ALPHABET = "αάβγδεέζηήθιίϊΐκλμνξοόπρσςτυύϋΰφχψωώabcdefghijklmnopqrstuvwxyz"
CODE = {c: i + 1 for i, c in enumerate(ALPHABET)}
PLAIN = {"ά": "α", "έ": "ε", "ή": "η", "ί": "ι", "ό": "ο", "ύ": "υ", "ώ": "ω", "ΐ": "ϊ", "ΰ": "ϋ"}
GREEK = re.compile("^[α-ωάέήίόύώϊϋΐΰ]+$")

# How often a word must appear in the subtitles to count as a word, and how
# often when it has the letters of a dictionary word with another accent.
COMMON = 40
COMMON_OTHER_ACCENT = 400

# A word that is this many times rarer than the longer words that begin with it
# is usually one that somebody did not finish: "ανθρώ...".
UNFINISHED = 20


def normal(word):
    return unicodedata.normalize("NFC", word).lower()


def bare(word):
    """Without accents and dots."""
    return "".join(c for c in unicodedata.normalize("NFD", word) if not unicodedata.combining(c))


def syllables(word):
    word, n, i = bare(word), 0, 0
    while i < len(word):
        if word[i] in "αεηιουω":
            n += 1
            if word[i:i + 2] in ("αι", "ει", "οι", "υι", "ου", "αυ", "ευ", "ηυ"):
                i += 1
        i += 1
    return n


VOICED = set("αάεέηήιίοόυύωώϊΐϋΰβγδζλμνρ")
DIGRAPHS = {"ει": "i", "οι": "i", "υι": "i", "αι": "e", "ου": "u"}


def sound(word):
    """The same key for spellings that are read the same way, with the place of the stress."""
    accents = [c in PLAIN for c in word]
    word = "".join(PLAIN.get(c, c) for c in word)
    out, stress, i = [], -1, 0

    def vowel(symbol, begin, end):
        nonlocal stress
        if stress < 0 and any(accents[begin:end]):
            stress = len(out)
        out.append(symbol)

    while i < len(word):
        pair = word[i:i + 2]
        # An accent on the first of the two letters keeps them apart (ρολόι).
        if pair in DIGRAPHS and not accents[i]:
            vowel(DIGRAPHS[pair], i, i + 2)
            i += 2
        elif pair in ("αυ", "ευ", "ηυ") and not accents[i]:
            vowel({"α": "a", "ε": "e", "η": "i"}[pair[0]], i, i + 2)
            out.append("v" if word[i + 2:i + 3] in VOICED else "f")
            i += 2
        elif pair in ("γγ", "γκ", "μπ", "ντ"):
            out.append({"γγ": "g", "γκ": "g", "μπ": "b", "ντ": "d"}[pair])
            i += 2
        else:
            c = word[i]
            if c in "ηιυϊϋ":
                vowel("i", i, i + 1)
            elif c in "εα":
                vowel({"ε": "e", "α": "a"}[c], i, i + 1)
            elif c in "οω":
                vowel("o", i, i + 1)
            else:
                c = "σ" if c == "ς" else c
                if not (out and out[-1] == c and word[i - 1] in (word[i], "σ")):
                    out.append(c)
            i += 1
    return "".join(out), stress


def dictionary(folder):
    lines = (pathlib.Path(folder) / "index.dic").read_text(encoding="utf-8").split("\n")[1:]
    words = {normal(line.split("/")[0].strip()) for line in lines}
    return {w for w in words if GREEK.match(w) and not w.endswith("σ")}


def spoken(path, known):
    counts = {}
    with open(path, encoding="utf-8") as lines:
        for line in lines:
            word, count = line.rsplit(" ", 1)
            word = normal(word)
            if GREEK.match(word):
                counts[word] = counts.get(word, 0) + int(count)
    letters = {bare(w) for w in known}
    sounds = {sound(w) for w in known}
    out = set()
    for word, count in counts.items():
        accents = sum(c in PLAIN for c in word)
        if count < COMMON or word in known or word.endswith("σ"):
            continue
        if accents > 1 or (accents == 0 and syllables(word) > 1):
            continue  # a word without its accent is a typing mistake
        if bare(word) in letters and count < COMMON_OTHER_ACCENT:
            continue  # so is one with the accent in the wrong place, unless it is common
        if sound(word) in sounds:
            continue  # a wrong spelling of a word in the dictionary
        out.add(word)
    everything = sorted(known | out)
    return {word for word in out if not unfinished(word, counts, everything, known)}


def unfinished(word, counts, everything, known):
    if syllables(word) < 2 or word + "ε" in known:  # the short form of an imperative: "άνοιξ' το"
        return False
    longer, i = 0, bisect.bisect_right(everything, word)
    while i < len(everything) and everything[i].startswith(word):
        longer += counts.get(everything[i], 0) if len(everything[i]) > len(word) + 1 else 0
        i += 1
    return longer >= UNFINISHED * counts[word]


def graph(words):
    """The smallest graph that holds exactly these words. A node is a row of edges."""
    nodes, known = [()], {(): 0}

    def seal(node):
        key = tuple(node)
        if key not in known:
            known[key] = len(nodes)
            nodes.append(key)
        return known[key]

    stack, ends, last = [[]], [False], b""

    def close(depth):
        while len(stack) - 1 > depth:
            node, end = stack.pop(), ends.pop()
            stack[-1].append((last[len(stack) - 1], end, seal(node)))

    for word in sorted(bytes(CODE[c] for c in w) for w in words):
        shared = 0
        while shared < min(len(word), len(last)) and word[shared] == last[shared]:
            shared += 1
        close(shared)
        for _ in word[shared:]:
            stack.append([])
            ends.append(False)
        ends[-1] = True
        last = word
    close(0)
    start = seal(stack[0])

    place, at = [0] * len(nodes), 1
    for i, node in enumerate(nodes):
        if node:
            place[i] = at
            at += len(node)
    edges = [0x80 | place[start] << 8]
    for node in nodes:
        for i, (letter, end, child) in enumerate(node):
            edges.append(letter | end << 6 | (i == len(node) - 1) << 7 | place[child] << 8)
    return edges


def write(path, words):
    edges = graph(words)
    path.write_bytes(b"MNW1" + struct.pack("<I", len(edges)) + struct.pack(f"<{len(edges)}I", *edges))
    print(f"{path.name}: {len(words)} words, {len(edges)} edges, {path.stat().st_size} bytes")


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    out = pathlib.Path(sys.argv[3] if len(sys.argv) > 3 else
                       pathlib.Path(__file__).parent.parent / "app/src/main/assets/lexicon")
    out.mkdir(parents=True, exist_ok=True)
    known = dictionary(sys.argv[1])
    write(out / "el-words.bin", known)
    write(out / "el-spoken.bin", spoken(sys.argv[2], known))


if __name__ == "__main__":
    main()
