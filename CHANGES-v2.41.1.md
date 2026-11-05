# FlickQ v2.41.1 LagFix（記録の後付け）

applicationId: com.flickq.keyboard.v2192 / versionCode: 81 / versionName: 2.41.1

このファイルは v2.42.0 作成時に、v2.41.1 のソース差分から変更内容を復元して記録したものです。v2.41.1 配布時点では変更記録ファイルが作られていませんでした。

・日本語変換の公開手順を段階式に変更。キー入力直後は読みをそのまま候補欄へ即時表示し、辞書走査と順位付けは専用ワーカー（localConversionExecutor）で fast → preview → 完全変換の順に公開する。
・ニューラル再順位付けは完全変換とは別の専用ワーカー（neuralConversionExecutor）に分離し、入力が450ms止まった場合だけ開始する。ONNX推論が Future.cancel(true) で直ちに止まらなくても、次の入力の辞書変換を塞がない。
・新しい入力のたびに世代番号を進め、古い変換結果・古いニューラル結果は表示しない。予約済みタスクは removeCallbacks で取り消す。
・メインスレッドで同期実行していた重いランキングを `updateJapaneseComposing` から除去。`safeJapaneseCandidates` は低遅延の fast 候補専用に限定した。

既知の残件（v2.42.0 で対応）:
・確定後の次語予測と英語予測はメインスレッド同期実行のままだった。
・AUTO.sh と README のバージョン表記が v2.41.0 のまま残っていた。
・日常文の変換で、大規模辞書にしかない動詞の活用形が生成されず誤分割が多かった。
