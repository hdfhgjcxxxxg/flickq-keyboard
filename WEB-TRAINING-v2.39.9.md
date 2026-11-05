FlickQ v2.39.9 公開Web文章からの統計学習

日本語Wikipedia 20231101.jaの1シャードから2万記事を使用。
重複などを除いた193,580行・19,599,667 UTF-16文字単位で2〜5文字のつながりを集計。
頻出カタカナ語4,000項目を抽出し、辞書に統合（既存辞書との重複あり）。
学習済み約2MBの統計モデルと辞書を同梱。Termuxで再学習やWikipediaの再取得は不要。

単独置換で既存の長文候補が悪化したため、従来モデルを保持。新モデルは最大±0.18の補助スコアとして使用。
追加語は個人辞書・コア辞書より低い優先度で使用。
今回の学習は文字n-gramの統計とカタカナ語抽出。Transformerの追加学習でも、インターネット全体の学習でもない。
百科事典文体とシャードへの偏りがある。保留記事での精度評価、実機速度測定は未実施。

25グループのJVM回帰テストと全Kotlinコンパイル通過。
漢字の未知語への読み付与や、全般的な変換精度向上は未確認。APK実機動作は未検証。
再学習スクリプト・出典・実数の記録: training/WEB-CORPUS-README.md と training/wiki-manifest.json。
Wikipedia contributors / CC BY-SA 3.0。ライセンスと各記事URLを同梱。
applicationId: com.flickq.keyboard.v2192 / versionCode: 76
英語入力・UI・操作・選択削除・先行候補表示は維持。

Downloadに.shを保存しTermuxで実行:
bash ~/storage/downloads/FlickQ-OneTap-Termux-v2.39.9.sh
APK: Download/FlickQKeyboard-v2.39.9.apk
以前と同じTermux環境でビルドし、アンインストールせず更新。
