# 現在の配布版: v2.44.1

署名の統一です。ローカル・CI・Termux の全ビルドが同じ FlickQ 専用キーで署名されるようになり、どの経路で作ったAPKでも上書き更新できるようになりました。変換機能は v2.44.0 と同一です。`CHANGES-v2.44.1.md` を参照。

# v2.41.1 (LagFix)

変換処理をメインスレッドから外すラグ対策版。記録は `CHANGES-v2.41.1.md` を参照。

20億語以上の日本語文章から新規学習した統計モデルを組み込みました。NEW-TRAINING-v2.41.0.mdを参照。

矢印長押しの連続移動・固有名詞6万組追加。CHANGES-v2.40.1.md参照。

# 現在の配布版: v2.40.1

公開応答文・Web新語・口語辞書と途中入力補完を追加。MULTISOURCE-v2.40.1.mdを参照。

Wikipediaの2万記事から学習した統計モデルと単語辞書を追加。`WEB-TRAINING-v2.39.9.md` を参照。

選択文字の削除と読み候補の先頭固定。`SELECTION-DELETE-v2.39.8.md` を参照。

候補の先行表示と展開一覧の再利用。`FIRST-CANDIDATES-v2.39.7.md` を参照。

ラグ対策と記号候補の変更は `SYMBOLS-LATENCY-v2.39.6.md` を参照。

v2.39.5は画像で報告された人名の誤分割と形容詞活用を修正。`NAMES-v2.39.5.md` を参照。

v2.39.4は文脈に応じた次語予測を強化。`PREDICTION-v2.39.4.md` を参照。

v2.39.3ではSwiftKey APKを調査し、文節列の個人学習を追加。`SWIFTKEY-STUDY-v2.39.3.md` を参照。

v2.39.1の日本語変換ラグを改修。最新の変更は `LATENCY-v2.39.2.md` を参照。

添付v2.38.2を基点とする日本語変換改修。変更・検証範囲は `HYBRID-v2.39.1.md` を参照。

# FlickQ Keyboard v2.38.2

`applicationId` は **`com.flickq.keyboard.v2192` 固定**、`versionCode` は **86**、`versionName` は **2.44.1** です。

## v2.38.2 — 長文変換安定化 + 高精度日本語変換

v2.37.1の入力UI・日本語12キー挙動を維持したまま、変換候補の生成と順位付けだけを強化しています。

v2.38.2では、長い文章を1本の巨大な「単語」としてスコアリングしたときに、文節数が増えるほど候補スコアが不当に下がり、カタカナ・かな候補や不自然な分割が上位へ出る問題を修正しました。文節探索を位置ごとのViterbi/beam方式へ変更し、同じ入力位置まで進んだ経路同士だけを比較します。長文では文節ごとの平均語彙尤度と未知語ペナルティを分離し、文章長そのものが不利にならないようにしています。

v2.38.1で追加したNAIST-JDIC由来の大規模オフライン辞書もそのまま使用します。Termuxビルド時に固定コミットから辞書を生成し、変換時はネット接続不要です。


1. **長文用位置別文節探索**: 18かな以上では位置ごとに最大72経路を保持し、途中までしか進んでいない経路が完成に近い経路を押し出す問題を防ぎます。
2. **長文スコア正規化**: 文節数に比例して負の辞書スコアが累積する問題を補正し、既知語の平均尤度と未知かなの罰点を別々に計算します。
3. **大規模語彙候補生成**: NAIST-JDIC由来の辞書を小型辞書と統合し、長い一般語・専門語・複合語の候補を先に生成します。最大96かなの辞書見出しと長文節探索に対応します。
4. **文節候補生成**: exact / close-match / prefix / partial / multi-term のN-best候補を生成。全体一致がある場合も代替文節候補を残し、過分割にはペナルティを掛けます。
5. **活用展開**: 既存の進行形・過去・否定・丁寧形に加え、否定過去、丁寧否定、条件形、意向形、可能形などの候補を拡張します。
6. **統計LM**: 同梱 `jp_corpus_lm_v1.bin` のUTF-16文字2〜5-gramを候補の事前スコアに使用。端末内の動的文脈学習も最大5-gramへ拡張しました。
7. **事前学習済みニューラルLM**: `llm-jp/llm-jp-3-150m-instruct3` のINT8 ONNXで、文脈に続く候補トークン列の条件付き対数確率を一括計算します。
8. **端末内個人学習**: 選択履歴、頻度・recency、32→16→1の個人適応MLPをニューラルLM後に加えます。
9. **最終文脈補正**: 直前文脈の動的5-gram/静的遷移を最後に再適用し、文章として自然な候補を優先します。

高精度処理はバックグラウンドで実行し、キー入力直後のfast候補は従来どおり軽量です。LLMがロードできない場合はローカル統計+個人学習へ自動フォールバックします。

日本語フリック配置、濁点/半濁点、Backspace、カーソル移動、英字QWERTY/Smart Enter、OTP、候補UIは変更していません。

## 大規模コーパスモデルを作る

UTF-8の `.txt` / `.gz` / `.bz2` / `.xz` を指定できます。ディレクトリ指定なら再帰的に読みます。

```bash
python3 tools/train_corpus_lm.py \
  --bucket-bits 17 \
  -o app/src/main/assets/jp_corpus_lm_v1.bin \
  /path/to/japanese-corpus
```

このtrainerは全コーパスをRAMへ載せません。2〜5-gramのhash tableだけを保持して1行ずつ処理します。したがって10億語級の実コーパスを用意した場合も、同じコマンド/モデル形式で学習できます。ただし処理時間はCPUとストレージ速度に依存します。

## Termux OneTap

```bash
bash ~/storage/downloads/FlickQ-OneTap-Termux-v2.38.2.sh
```

OneTapはJava 21 / Gradle 8.9 / Android SDK 34 / Termux native aapt2を準備して `assembleDebug` を実行します。出力APKは `FlickQKeyboard-v2.38.2.apk` です。

## Pretrained Japanese LM

Japanese high-accuracy conversion now includes an offline LLM-jp 3 150M INT8 ONNX
second-stage reranker. The upstream model reports 2.1T seen tokens; see
`PRETRAINED-LM-v2.38.1.md`. `AUTO.sh` downloads and SHA-256-verifies the pinned model
before Gradle builds the APK. Fast IME input remains on the lightweight local path.

## Previous build fixes

Termuxで発生した `app/build.gradle.kts` の `Unresolved reference: security` / `it` を修正しました。
SHA-256検証は `MessageDigest` を明示importして実行します。さらに tokenizer AAR と合わせて Kotlin 2.1.20 / minSdk 27 に揃え、OneTapはモデル取得前にGradle/Kotlin DSL設定を事前検証します。
