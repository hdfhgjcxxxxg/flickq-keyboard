FlickQ v2.39.8 選択削除・候補表示

- 入力中の読みを候補欄の先頭に固定。変換候補はその後ろに表示し、非同期の再ランキングでも読みが消えない。
- 記号付きの読み候補を選択しても接尾記号を重複させない。
- Backspaceは選択範囲の削除を最優先。getSelectedTextで選択を確認し、変換領域を終了してcommitTextで選択部分を空文字に置換。古い変換バッファを再送しない。
- 選択がないときの通常削除・左フリック一括削除は従来通り。
- 英語の候補表示・キー配置は変更なし。選択削除修正は両言語に適用。

24グループのJVMテストと全Kotlinコンパイル確認。
選択削除のAndroid実機動作・APKビルド・動画と同じ反応速度は未検証。
SwiftKeyそのものと同じ候補・エンジンを再現した版ではない。
applicationId: com.flickq.keyboard.v2192 / versionCode: 75

Downloadに.shを保存しTermuxで実行:
bash ~/storage/downloads/FlickQ-OneTap-Termux-v2.39.8.sh
APK: Download/FlickQKeyboard-v2.39.8.apk
以前と同じTermux環境でビルドし、アンインストールせず更新。
