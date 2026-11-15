import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Unified signing: when keystore.properties exists at the project root, every
// build route (local, CI, Termux AUTO.sh) signs with the same FlickQ key, so
// APKs overwrite-update each other regardless of where they were built.
// Without the file, AGP's per-machine debug key is used as before.
val flickqKeystorePropsFile = rootProject.file("keystore.properties")
val flickqKeystoreProps = Properties()
if (flickqKeystorePropsFile.exists()) {
    flickqKeystorePropsFile.inputStream().use { flickqKeystoreProps.load(it) }
}
val flickqSigningEnabled = flickqKeystorePropsFile.exists()

android {
    namespace = "com.flickq.keyboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.flickq.keyboard.v2192"
        minSdk = 27
        targetSdk = 34
        versionCode = 88
        versionName = "2.46.0"
    }

    signingConfigs {
        create("flickq") {
            if (flickqSigningEnabled) {
                storeFile = rootProject.file(flickqKeystoreProps.getProperty("storeFile"))
                storePassword = flickqKeystoreProps.getProperty("storePassword")
                keyAlias = flickqKeystoreProps.getProperty("keyAlias")
                keyPassword = flickqKeystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Termux AUTO.sh builds this debug variant; AGP signs it (v2+),
            // with the unified FlickQ key when keystore.properties is present.
            if (flickqSigningEnabled) signingConfig = signingConfigs.getByName("flickq")
        }
        release {
            // Release remains available for Android Studio/CI builds.
            if (flickqSigningEnabled) signingConfig = signingConfigs.getByName("flickq")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // Keep the 153 MB ONNX asset uncompressed. AUTO.sh downloads and verifies
    // the real pretrained model before Gradle starts.
    androidResources {
        noCompress += "onnx"
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.30.0")
    implementation("com.zhufucdev.hgtk:core-android:0.1.1")
}

val verifyPretrainedJapaneseModel by tasks.registering {
    group = "verification"
    description = "Require the pinned 2.1T-token pretrained LLM-jp asset before any APK build."
    doLast {
        val model = layout.projectDirectory.file("src/main/assets/neural/llm-jp-3-150m-instruct3-int8.onnx").asFile
        val tokenizer = layout.projectDirectory.file("src/main/assets/neural/tokenizer.json").asFile
        require(model.isFile && model.length() >= 140_000_000L) {
            "Pretrained Japanese ONNX model is missing. Run: bash tools/prepare_pretrained_lm.sh"
        }
        require(tokenizer.isFile && tokenizer.length() >= 5_000_000L) {
            "Pretrained Japanese tokenizer is missing. Run: bash tools/prepare_pretrained_lm.sh"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        model.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val sha = digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        require(sha == "12b5772a9f242607774d19f75e8395ab05ca33f6c7071303158ba4380dce7ad9") {
            "Pretrained Japanese ONNX SHA-256 mismatch: $sha"
        }
    }
}


val verifyLargeJapaneseDictionary by tasks.registering {
    group = "verification"
    description = "Require the pinned NAIST-JDIC-derived kana-kanji lexicon before APK build."
    doLast {
        val dictionary = layout.projectDirectory.file("src/main/assets/jp_naist_dictionary.tsv").asFile
        require(dictionary.isFile && dictionary.length() >= 1_000_000L) {
            "Large Japanese dictionary is missing. Run: bash tools/prepare_large_dictionary.sh"
        }
    }
}

tasks.named("preBuild").configure {
    dependsOn(verifyPretrainedJapaneseModel)
    dependsOn(verifyLargeJapaneseDictionary)
}


val verifyBillionCorpus by tasks.registering {
    group = "verification"
    doLast {
        run {
            val file = layout.projectDirectory.file("src/main/assets/jp_billion_char_lm.bin").asFile
            require(file.isFile) { "Newly trained corpus model missing: jp_billion_char_lm.bin" }
            val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) }
            require(hash == "aa779bfa5606bc84bf0cfb23711cf4283139ca92a929df1e77f882c0224f92bd") { "New corpus SHA-256 mismatch: jp_billion_char_lm.bin" }
        }
        run {
            val file = layout.projectDirectory.file("src/main/assets/jp_billion_word_lm.bin").asFile
            require(file.isFile) { "Newly trained corpus model missing: jp_billion_word_lm.bin" }
            val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) }
            require(hash == "7151de1970b597701947d1258d2100d9e36bff5aea6cec608893f7710acf0b92") { "New corpus SHA-256 mismatch: jp_billion_word_lm.bin" }
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyBillionCorpus) }
