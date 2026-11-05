# FlickQ v2.38.1 — long Japanese word/compound support

v2.38.1 fixes candidate-generation coverage for long readings. v2.38.0 had a
small hand-written kana→kanji lexicon, so the 2.1T-token neural model could only
rerank candidates that the small dictionary had already generated.

v2.38.1 adds a pinned NAIST-JDIC-derived offline lexicon during the Termux build.
The source CSV is converted to a compact `reading<TAB>candidate1,...` asset and
bundled into the APK. No network is used by the IME for conversion after build.

Additional long-input fixes:
- up to 96 kana per lexical dictionary reading;
- long-reading beam width 48 and node expansion 36;
- up to 24 multi-term candidates for long readings, including the final result filter;
- length-scaled unknown-kana fallback for mixed/compound terms;
- learned candidates up to 180 characters;
- pretrained neural reranking scores up to 64 candidate tokens;
- 48-character context lexical matching;
- 2-kana prefix buckets keep the large dictionary responsive.

NAIST-JDIC source commit:
`394af50de2da4a9c73b1bd04fab43e85bb6f03ff`
Git blob SHA-1 for `naist-jdic.csv`:
`6585ce3d0a920f2f4af314bfbdd869470f79e364`
License: BSD-3-Clause; full notice is included in the APK assets.
