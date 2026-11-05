# Android 16 / Termux install

Android 16の一部端末では `file://...apk` を暗黙VIEWするとPackage InstallerではなくTermuxFileReceiverが選ばれることがあります。OneTapはAPKを `file://` で直接開きません。

- Wireless debugging / ADB接続済み: `adb install -r` で `FlickQKeyboard-v2.38.1.apk` を更新インストールし、IMEを有効化します。
- ADB未接続: AndroidのDownloads UIを開くので、`FlickQKeyboard-v2.38.1.apk` を1回タップしてインストールします。
