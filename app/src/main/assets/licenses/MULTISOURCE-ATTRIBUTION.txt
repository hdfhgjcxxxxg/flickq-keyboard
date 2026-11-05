# v2.40.0 追加データと再現手順

・kunishou/databricks-dolly-15k-ja（CC BY-SA 3.0）
https://huggingface.co/datasets/kunishou/databricks-dolly-15k-ja
Databricks公開指示・応答データの日本語翻訳。参照文章inputが空のレコードだけを使用。
正規化・重複除去後に文字2〜5-gramの統計を集計。生成したjp_dialogue_corpus.binはCC BY-SA 3.0で提供。
SNS実投稿や日常会話の実録ではありません。既存モデルへの補助スコアは最大±0.09です。

・mecab-ipadic-NEologd（Apache 2.0）
https://github.com/neologd/mecab-ipadic-neologd
seed/mecab-user-dict-seed.20200910.csv.xzを使用。2020年版のため最新新語は網羅しません。
既存辞書にない読み・表記の組を元コスト順で40,000件抽出し、読みをひらがな化してTSV化。
著作権・データ出典の原文はassets/licenses/NEOLOGD-COPYING.txt、ライセンスはNEOLOGD-APACHE-2.0.txtに同梱。

・jp_colloquial.tsv: 独自編集した28個の読みと表記。記事本文・例文は転載していません。

再現: Python、numpyで tools/train_multisource.py SOURCE_ROOT CACHE_DIR を実行。
CACHE_DIRに下記URLのファイルをdolly-ja.json、neologd.csv.xzとして保存してください。
https://huggingface.co/datasets/kunishou/databricks-dolly-15k-ja/resolve/main/databricks-dolly-15k-ja.json
https://raw.githubusercontent.com/neologd/mecab-ipadic-neologd/master/seed/mecab-user-dict-seed.20200910.csv.xz
実際の件数・文字数・SHA256はmultisource-report.jsonに記録しています。
通常ビルドは学習済みデータを使うため再学習不要です。

インターネット全体・SNS全体の学習、最新投稿の自動収集、Transformerの追加学習は行っていません。
追加の文章は公開Q&A・創作的応答等が中心で、記事本文の網羅的収集は未実施です。
