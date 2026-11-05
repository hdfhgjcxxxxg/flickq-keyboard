# FlickQ v2.38.2 bug check

## Identity
- applicationId: `com.flickq.keyboard.v2192`
- versionCode: `66`
- versionName: `2.38.2`
- updates v2.38.1 in place when the same signing key is used.

## Long sentence conversion fix
- Sentence mode threshold: 18 kana.
- Position-aware beam prevents cross-position pruning.
- Beam width: 72; node expansion limit: 48.
- Complete long-sentence candidates retained: 40.
- Sentence lexical prior is length-normalized; unknown kana keeps an explicit penalty.
- Multi-term boundary penalty is capped at 4 boundaries in sentence ranking.
- Whole-string close-match correction is disabled for sentence mode.
- Pretrained neural relative score weight is 0.24 in sentence mode (0.58 for shorter readings), preventing a 64-token mobile scoring window from dominating the full-sentence statistical lattice.
- Dynamic learning accepts up to 360 committed characters.

## Existing v2.38.1 coverage kept
The pinned NAIST-JDIC-derived large kana-kanji lexicon and the offline pretrained Japanese reranker remain part of the Termux build.

## Regression constraints
The Japanese 12-key layout, English QWERTY/Smart Enter, OTP path, dakuten/handakuten, Backspace behavior, space cursor movement and candidate UI are unchanged.

## Source-level verification performed
`FluencyJapaneseEngine.kt` was compiled with minimal Android/model stubs to verify Kotlin syntax and type consistency. A functional lattice harness using the bundled core dictionary also checked long readings including:

- `きょうはともだちととうきょうでごはんをたべるよてい` → top candidate `今日は友達と東京で御飯を食べる予定`
- `ながいぶんしょうのへんかんをもっとつかいやすいようにしてほしいです` → top candidate `長い文章の変換をもっと使いやすいようにして欲しいです`
- `にほんごのよそくへんかんをもっとよくしてほしいです` → top candidate `日本語の予測変換をもっと良くして欲しいです`

The Android APK itself is still produced by the included Termux OneTap because the 153 MB pretrained model and generated NAIST dictionary are build-time assets.
