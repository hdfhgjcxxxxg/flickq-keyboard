FlickQ v2.39.7 候補の先行表示

- キー入力直後の簡易候補に続き、軽量な文節探索（beam 6、各位置最大8候補）を専用ワーカーで実行して文章候補を先に表示。
- この先行表示は全文の誤入力補正、コーパス採点、Transformerを待たない。続いて従来の完全な探索・学習順位・AI再ランキングを実行するため、後から候補順位が変わる場合がある。
- ローカル変換開始前の16ms待ちを除去。古い入力の結果を表示しない世代チェックを維持。
- 展開一覧のTextViewと行を再利用。入力ごとに最大72個のViewを破棄・再作成していた処理を削減。候補数・操作・配置は維持。
- v2.39.6の記号候補、接尾記号表示を維持。

23グループのJVM回帰テスト通過。全アプリKotlinコンパイル確認。
APKビルド・実機UI・Nothing Phone (3)での速度は未検証。完全なラグ解消は未確認。
applicationId: com.flickq.keyboard.v2192 / versionCode: 74

Downloadに.shを保存しTermuxで実行:
bash ~/storage/downloads/FlickQ-OneTap-Termux-v2.39.7.sh
APK: Download/FlickQKeyboard-v2.39.7.apk
以前と同じTermux環境でビルドし、アンインストールせず更新。

開発環境JVM・ウォームアップ後9回の中央値。端末時間ではない。AI・UIは含まない。
のひょうじまでらぐがある previewMedianMs=1.26245 fullMedianMs=13.505349
かーるはいんつるんめにげがすごすぎる previewMedianMs=1.503663 fullMedianMs=43.977967
