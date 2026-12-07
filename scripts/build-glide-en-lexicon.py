#!/usr/bin/env python3
"""Generate a compact frequency-ranked English lexicon for glide typing.

Usage:
    python3 scripts/build-glide-en-lexicon.py \
        /path/to/songyan-pinyin/schema/dicts/songyan_en.dict.yaml \
        core/keyboard/src/main/resources/glide_en_lexicon.txt

The source dictionary is Apache-2.0 (Google AOSP LatinIME wordlist + Songyan
technical supplement). Output keeps the top 12,000 pure-ASCII-letter words
(length 2..20) sorted by descending weight as `word\\tweight`.
"""

import pathlib
import sys

MAX_WORDS = 12000


def main() -> int:
    if len(sys.argv) != 3:
        sys.stderr.write("Usage: build-glide-en-lexicon.py <songyan_en.dict.yaml> <output.txt>\n")
        return 2
    src = pathlib.Path(sys.argv[1])
    dst = pathlib.Path(sys.argv[2])
    in_body = False
    best: dict[str, tuple[str, int]] = {}
    with src.open("r", encoding="utf-8") as fh:
        for raw in fh:
            line = raw.strip()
            if not in_body:
                if line == "...":
                    in_body = True
                continue
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 3:
                continue
            word = parts[0].strip()
            if not (2 <= len(word) <= 20):
                continue
            if not all("a" <= ch.lower() <= "z" for ch in word):
                continue
            try:
                weight = int(parts[2])
            except ValueError:
                continue
            key = word.lower()
            prev = best.get(key)
            if prev is None or weight > prev[1]:
                # Keep natural mixed casing (e.g. iPhone) or lowercase for ordinary words.
                has_internal_upper = any(c.isupper() for c in word[1:])
                is_acronym = len(word) <= 5 and word.isupper()
                display = word if (has_internal_upper or is_acronym) else key
                best[key] = (display, weight)

    ranked = sorted(best.values(), key=lambda item: (-item[1], item[0]))[:MAX_WORDS]
    dst.parent.mkdir(parents=True, exist_ok=True)
    with dst.open("w", encoding="utf-8") as out:
        for word, weight in ranked:
            out.write(f"{word}\t{weight}\n")
    print(f"Wrote {len(ranked)} entries to {dst} ({dst.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
