# v2.40.1 固有名詞辞書
NEologd公開seed 20200910（Apache 2.0）から、既存の読み・表記と重複しない人名・地域・組織名を各20,000組、合計60,000組抽出。
これは読み付き辞書の追加であり、数十億語の新規学習ではありません。
分類・読みは原データに依存します。2020年版なので最新の固有名詞全般は網羅しません。
抽出条件: 読みはひらがな・長音4〜32文字、表記2〜32文字、数字・カンマ・空白を含まないもの。各分類で元コスト順、同コストは読み・表記順。
再現: python3 tools/extract_proper_names.py SOURCE_ROOT CACHE_DIR/neologd.csv.xz
入力SHA256・件数: training/proper-names-report.json。元の著作権・出典一覧はassets/licenses/NEOLOGD-COPYING.txt、Apacheライセンスも同梱。
読み・表記を抽出してTSVに変更。既存の活用展開は適用せず、辞書の補助候補として使用。

既存モデルの学習規模:
https://huggingface.co/llm-jp/llm-jp-3-150m-instruct3
公開元は学習量を2.1兆トークンと記載。異なる単語・固有名詞の種類数ではありません。
FlickQは既存の量子化ONNX版を候補の再順位付けに使用します。今回はモデルの再学習・差し替えをしていません。
