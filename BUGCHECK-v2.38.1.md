# FlickQ v2.38.1 bug check

## Identity
- applicationId: `com.flickq.keyboard.v2192`
- versionCode: `65`
- versionName: `2.38.1`
- v2.38.0 (`versionCode 64`) can be updated in place when the same signing key is used.

## Long-word conversion fix
v2.38.0's neural/statistical rerankers were not the main coverage bottleneck: the
candidate generator only had a very small static kana→surface dictionary. A language
model can rank candidates but cannot select a spelling that was never generated.

v2.38.1 therefore adds a pinned NAIST-JDIC-derived offline candidate lexicon at build
time, while keeping the existing compact curated dictionary first in tie order.

Mechanical safeguards:
- the large source CSV is pinned to commit `394af50de2da4a9c73b1bd04fab43e85bb6f03ff`;
- its expected Git blob SHA-1 is `6585ce3d0a920f2f4af314bfbdd869470f79e364`;
- `prepare_large_dictionary.sh` rejects source files under 6 MB or a blob hash mismatch;
- generated TSV must be at least 1 MB and at least 20,000 lines;
- Gradle `preBuild` refuses to build when the generated large dictionary is absent;
- exact dictionary readings up to 96 kana are accepted;
- long multi-term search uses beam width 48 / node limit 36 / up to 24 results through the final filter;
- long mixed compounds allow a length-scaled unknown-kana fallback;
- dynamic learning accepts candidates up to 180 characters;
- pretrained reranking now scores up to 64 candidate tokens;
- prefix/partial/close-match scans use a two-kana index, with a 3,000-reading cap for close-match work.

## Regression constraints
The Japanese 12-key layout, English QWERTY/Smart Enter, OTP path, dakuten/handakuten,
Backspace behavior, space cursor movement and candidate UI are not modified by this
change. The high-accuracy worker remains cancellable and the first-frame fast path
remains local/lightweight.

## Third-party dictionary
The NAIST-JDIC repository declares BSD-3-Clause. Its complete upstream `COPYING`
notice is bundled inside APK assets at `licenses/NAIST-JDIC-COPYING.txt`.
