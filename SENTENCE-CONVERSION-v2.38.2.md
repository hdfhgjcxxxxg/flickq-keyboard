# FlickQ v2.38.2 — long sentence conversion

## Problem in v2.38.1
The long-word dictionary fix increased vocabulary coverage, but the multi-term lattice still used a single global beam. Partial paths at different consumed positions were compared by raw accumulated log-probability. On a long reading, paths that had already converted many terms naturally accumulated more negative scores and could be pruned by much shorter paths.

A second length bias came from using the sum of per-term dictionary log-priors as the final multi-term prior. A sentence with many valid terms could therefore lose to a fixed-cost katakana/verbatim fallback simply because it contained more segments.

## v2.38.2 fix
- Position-aware Viterbi/beam lattice: states are pruned only against states at the same reading position.
- Sentence mode starts at 18 kana.
- Sentence beam width: 72 states per position.
- Segment expansion limit: 48 lexical matches per position.
- Up to 40 complete multi-term sentence candidates are retained.
- Known lexical score is normalized per lexical term in sentence mode.
- Unknown-kana fallback keeps an explicit -2.25 penalty per unknown character instead of being diluted by sentence length.
- Extra segmentation penalty is capped so a valid long sentence is not punished merely for containing many bunsetsu.
- Whole-string close-match correction is skipped in sentence mode; it is designed for typo correction of short readings, not full sentences.
- Pretrained neural reranking remains enabled, but its weight is reduced for long readings because the mobile ONNX scorer intentionally caps candidate tokens for memory safety.
- Learned committed text limit is raised from 180 to 360 characters.

## Regression scope
No layout behavior is changed. Japanese 12-key flick input, dakuten/handakuten, English QWERTY/Smart Enter, OTP, Backspace, cursor movement, candidate UI, package ID and update path remain unchanged.
