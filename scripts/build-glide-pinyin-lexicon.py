#!/usr/bin/env python3
"""Generate a compact frequency-ranked Mandarin Pinyin lexicon for glide typing.

Usage:
    python3 scripts/build-glide-pinyin-lexicon.py \
        /path/to/songyan_pinyin.dict.yaml \
        core/keyboard/src/main/resources/glide_pinyin_lexicon.txt

Aggregates clean-room GPL-3.0-only Songyan Pinyin entries by space-separated
syllable sequence (1..4 syllables, 2..20 ASCII letters) and writes the top 20,000
entries sorted by descending aggregated weight as `syl1 syl2\\tweight`. Keeping
syllable boundaries allows the runtime to encode the single shared lexicon into
Full Pinyin as well as Songyan's Xiaohe, Ziranma, and Microsoft double-pinyin
schemes without duplicating dictionary assets.
"""

import pathlib
import sys

MAX_WORDS = 20000


def main() -> int:
    if len(sys.argv) != 3:
        sys.stderr.write("Usage: build-glide-pinyin-lexicon.py <songyan_pinyin.dict.yaml> <output.txt>\n")
        return 2
    src = pathlib.Path(sys.argv[1])
    dst = pathlib.Path(sys.argv[2])
    in_body = False
    weights: dict[str, int] = {}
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
            syllables = parts[1].strip().lower().split()
            if not (1 <= len(syllables) <= 4):
                continue
            joined = "".join(syllables)
            if not (2 <= len(joined) <= 20):
                continue
            if not all("a" <= ch <= "z" for ch in joined):
                continue
            key = " ".join(syllables)
            try:
                weight = int(parts[2])
            except ValueError:
                continue
            if weight <= 0:
                continue
            weights[key] = weights.get(key, 0) + weight

    ranked = sorted(weights.items(), key=lambda item: (-item[1], item[0]))[:MAX_WORDS]
    dst.parent.mkdir(parents=True, exist_ok=True)
    with dst.open("w", encoding="utf-8") as out:
        for py, weight in ranked:
            out.write(f"{py}\t{weight}\n")
    print(f"Wrote {len(ranked)} entries to {dst} ({dst.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
