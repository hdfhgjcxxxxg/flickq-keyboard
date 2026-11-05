# FlickQ v2.36.0 — Corpus LM / Personal Neural design

## 目的

小さな内蔵辞書だけに候補順位を依存させず、(1) 大規模テキストから得た統計、(2) 端末利用者本人の選択履歴、の両方を変換順位に使う。

## Corpus LM

`CorpusLanguageModel.kt` は2〜5文字N-gramをhash bucketへ圧縮して読み込む。候補スコアは候補内部だけでなく、直前文脈から候補へまたがるN-gramも評価する。hash collisionの影響を抑えるため、各bucket countをそのorderの平均bucket countと比較したrelative log-frequencyとして使う。

モデル形式 `FQLM1` はversion / bucketBits / min-max order / training UTF-16 units / training lines / order別total / count tablesを保持する。

`tools/train_corpus_lm.py` は入力をストリーミング処理するため、入力テキスト全体をRAMへロードしない。bucketBits=17、order 2〜5ならcount table本体は約2MiBで、入力コーパスが巨大でもメモリはほぼ一定。

## Personal neural reranker

`AdaptiveNeuralRanker.kt` は32→16→1 MLP。明示的な候補選択をpositive、同時に表示されていた他候補をnegativeとしてpairwise logistic lossでオンライン更新する。

32特徴:
- base probabilistic score
- corpus contextual/surface score
- input probability
- static language prior
- dynamic reading/global signal
- context signal
- recency
- exact/close/multi/prefix-partial flags
- term count / length delta / Kanji ratio
- candidate signed-hash projections x8
- context+candidate signed-hash projections x8

語彙embedding tableを持たずsigned hash projectionを使うため、モデルは数KBのまま個別語・文脈嗜好を学習できる。

## プライバシー

日本語Corpus LMはAPK内のread-only asset。個人学習は端末のSharedPreferencesとprivate filesDirだけへ保存する。パスワード/機密入力では既存の `adaptiveLearningEnabled()` がfalseになるため学習しない。OTPも学習対象にしない。

## 同梱モデルの注意

v2.36.0同梱モデルは `training/starter_corpus.txt` から作った **8,991 UTF-16 units / 1,551 lines** のスターターモデルであり、「10億語学習済み」ではない。実際の巨大コーパスモデルを作る場合はtrainerへそのコーパスを入力し、生成された `jp_corpus_lm_v1.bin` と差し替える。
