# SwiftKey Fluency analysis used for FlickQ v2.35.0

Source inspected: user-supplied Microsoft SwiftKey AI Keyboard 9.13.14.5 APK.

## Native architecture visible in the APK

`lib/arm64-v8a/libfluency-java-internal.so` exports JNI entry points for `PredictorImpl`, `TokenizerImpl`, `InputMapperImpl`, `KeyPressModelImpl`, `TouchHistory`, `Sequence`, `PredictionsPromiseImpl`, dynamic-model metadata, learning calls and model loading.

Prediction JNI/metadata exposes concepts including exact-match promotion, close-match, prefix, partial, verbatim, keypress-corrected, space-inferred and insert/replace/skip/swap wildcards. Native symbol strings also expose ContextModel, DynamicMap, NeuralCache, ZipfianMapCache, ModelWeights and BackoffManager concepts.

`assets/languagePacksGlobal.json` lists Japanese as `ja_JP` / short name `jp`; the actual Japanese static language model is downloaded separately and is not contained in the base APK. FlickQ therefore cannot and does not embed that proprietary model.

## Current Japanese layout parameters

From `assets/appconfig/fluency/params/models/fluency_params.json` in the supplied APK. The `hiragana` and `romaji` blocks expose the same relevant values:

- input-model.node-expansion-limit = 15
- input-model.prefix-candidate-limit = 50000
- input-model.multi-term-leniency = 45
- input-model.anykey-probability = 3e-05
- input-model.skip-probability = 0
- input-model.space-skip-probability = 0
- input-model.swap-probability = 4.1e-06
- results.num-exact-match-limit = 3
- results.exact-match-threshold = 0.1
- tokenization.use-stochastic-tokenizer = true
- cjfilter.use-partial = true
- cjfilter.max-correction-rank = 1
- cjfilter.max-multi-term-rank = 10
- cjfilter.max-prefix-rank = 3
- cjfilter.max-partial-rank = 50
- cjfilter.partial-probability = 0.1
- cjfilter.partial-skip-probability = 0.001
- input.prior-strength = 1

Relevant base parameters:

- input-model.replace-probability = 3e-06
- dynamic-term-model.language-weighting-strength = 0.33
- close-match.confidence-factor = 0.5
- close-match.infer-space-probability = 0.0006
- close-match.progressive-prefix-penalty = 0.03
- results.num-close-match-limit = 1
- results.verbatim-probability = 2e-07
- results.verbatim-backoff = 0.02
- extended-predictions.frequency-threshold = 3
- extended-predictions.rank-limit = 1

## Clean-room implementation boundary

FlickQ does not use the SwiftKey `.so`, Java classes, Japanese language pack, tokenizer files or dictionaries. `FluencyJapaneseEngine.kt` independently implements a stochastic kana edit lattice, result families, beam multi-term segmentation, compact static prior, dynamic term model, n-gram context/backoff, exact-match promotion and result filtering using FlickQ's own `jp_dictionary.tsv`, user wordbook and locally learned data.

The exact SwiftKey ranking cannot be reproduced without its proprietary Japanese language pack and keypress model. v2.35.0 therefore mirrors the observable architecture and numerical configuration while keeping all model data and code independent.
