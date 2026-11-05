# SwiftKey APK調査とFlickQ v2.39.3

## 調査したファイル
ユーザー添付swiftkey.zip内のMicrosoft+SwiftKey+AI+Keyboard_9.13.14.5_APKPure.apk。
APK SHA-256: 12ef6899087614c25bb49d854023027aad7be5af4f789975b74f8f71771f02fd
APKサイズ240,389,953バイト。インストール・実行はせず、ZIP内の設定とネイティブライブラリの公開シンボルを静的に確認。

## 確認できた事実と限界
- assets/appconfig/fluency/params/models/fluency_params.jsonにhiragana/romaji別の設定がある。
- 日本語設定に確率的tokenizer、partial候補、multi-term、exact/close-match/prefix等の候補制限がある。
- libfluency-java-internal.soのJNI公開名にaddSequence、addTermMapping、learnFrom、getNgramCounts、getTermCounts、getSentenceSegmenterImplがある。
- PredictionにはconvertTermBreaks、convertTerms、補正・部分候補・前方一致等を識別する公開名がある。
- TouchHistoryには入力履歴とkeypress候補を扱う公開名がある。
- languagePacksGlobal.jsonにja_JP、version 35、別配信archive参照がある。APK調査だけで日本語モデル全体を取得・再現したとは言えない。

API名と設定は、単語列や文節境界を扱う構成の証拠であり、内部の採点式・学習アルゴリズム・モデル精度の証明ではない。
既存FlickQにはこれらの設定項目に対応する独自処理が多くある。数値の一致だけでSwiftKeyと同じ変換品質にはならない。

## 今回の実装
SwiftKeyの単語列・文節情報を扱う構成を参考に、FlickQ独自の隣接語学習を追加した。
- Beam探索が出した候補の文節表記列を保持する。
- ユーザーがその読み・表記を実際に選んだ場合だけ、その候補の文節境界から隣接語を学習。
- 未知文字を含む推測経路は文節列学習から除外。句点や改行をまたぐ隣接語も学習しない。
- 学習済みの語の並びを次回の文節探索に加点する。文章全体の完全一致だけに依存せず、別の文章にも転用できる。
- 加点は0.8まで、カウント100まで。最大1,024組、古い組から削除。候補の文節履歴は128件まで。
- 学習消去で永続データ・メモリ内データとも消える。
- アプリ内保存のみ。既存の学習許可・機微入力欄の制御を維持。
- これは隣接語（bigram）学習の独自実装。SwiftKeyのネイティブエンジン・辞書・学習済みモデルを同梱、実行、移植していない。

## 維持したこと
v2.39.2の軽い暫定候補→辞書候補→別ワーカーでのAI再評価の順序を維持。
英語入力、キー配置、UI、OTP、ジェスチャーのソースはv2.39.2から変更なし。
applicationId=com.flickq.keyboard.v2192、versionCode=70、versionName=2.39.3。
Termuxワンタップ方式・既存署名鍵の利用を維持。

## 検証
JVMハーネス14グループ：前版12グループに、隣接語モデルの保存・上限・句点・消去、別文への学習転用を追加。
人工例「きょうとにいきます」で「教徒に行きます」を12回選んだ後、「あしたはきょうとにいきます」の「明日は教徒に行きます」が6位から1位へ変化。
これは転用の動作確認であり、通常の地名変換で「教徒」を推奨するものでも、総合精度のベンチマークでもない。
全アプリKotlinソースをAndroid API JAR・実依存API・リソースIDスタブでコンパイル確認。
APK完成、実機操作、実モデル推論、SwiftKeyとの共通評価セットによる精度比較は未実施。
実行方法: bash tests/run-jvm.sh
