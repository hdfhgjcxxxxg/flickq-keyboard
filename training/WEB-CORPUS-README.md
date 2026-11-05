# Wikipedia学習の再現

配布元: https://huggingface.co/datasets/wikimedia/wikipedia
対象: 20231101.ja/train-00014-of-00015.parquet の一部、2万記事。
データURL: https://huggingface.co/datasets/wikimedia/wikipedia/resolve/main/20231101.ja/train-00014-of-00015.parquet
ファイルSHA256: f4b59ae7c4519ec8b1c2aae6ba892f6b406e70e23685123acdc2b34bcf4c84ed

PCのPythonで実行:
python -m pip install -r training/web-requirements.txt
python tools/train_wikipedia.py /path/to/wiki-ja-14.parquet --root . --documents 20000

通常のTermuxビルドでは再学習不要。学習済みbinと単語TSVを同梱。
モデル・抽出辞書はWikipedia contributorsの文章に由来。出典のタイトル・記事URLはwiki-manifest.json。元文章は配布に含まない。
NFKC正規化、空白整理、25〜4000文字でひらがなを含む行を採用、URL行と重複行を除外。
記事IDハッシュで約10%を学習から除外。これらの記事についての精度評価はまだ行っていない。
今回の抽出辞書は頻出カタカナ語のみ。漢字の未知語に正確な読みを付与する学習は未実装。
文字2〜5-gramのハッシュ統計であり、Transformerの追加学習ではない。
全文脈の意味理解やSwiftKey同等精度を保証しない。百科事典の文体・選んだシャードへの偏りがある。

この学習から生成した jp_web_corpus_lm_v1.bin と jp_web_words.tsv は CC BY-SA 3.0 で提供。
ライセンス: https://creativecommons.org/licenses/by-sa/3.0/
本文: app/src/main/assets/licenses/WIKIPEDIA-CC-BY-SA-3.0.txt
変更内容: 文章を統計集計し、カタカナ語を抽出・読みへ変換。
