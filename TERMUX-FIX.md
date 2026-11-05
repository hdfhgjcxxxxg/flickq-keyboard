# v1.3 fix

The v1.2 script requested a separate Termux package named `zipalign`. On some selected mirrors, APT returns `Unable to locate package zipalign`, so the build stops before an APK is created.

v1.3 does not install or invoke Termux `zipalign`. It uses Android Gradle Plugin's signed debug artifact directly and validates the APK before opening the installer.
