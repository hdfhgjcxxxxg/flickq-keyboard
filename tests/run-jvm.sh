#!/usr/bin/env bash
# JVM harness: real conversion code + Maven dependency APIs; Android services are fakes.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TEST_CACHE="${FLICKQ_TEST_CACHE:-$HOME/.cache/flickq-jvm-tests}"
mkdir -p "$TEST_CACHE"
fetch() {
  local name="$1" artifact="$2"
  if [[ ! -s "$TEST_CACHE/$name" ]]; then
    curl -fL --max-time 180 "https://repo.maven.apache.org/maven2/$artifact" -o "$TEST_CACHE/$name.part"
    mv "$TEST_CACHE/$name.part" "$TEST_CACHE/$name"
  fi
}
fetch compiler.jar org/jetbrains/kotlin/kotlin-compiler-embeddable/2.1.20/kotlin-compiler-embeddable-2.1.20.jar
fetch stdlib.jar org/jetbrains/kotlin/kotlin-stdlib/2.1.20/kotlin-stdlib-2.1.20.jar
fetch script.jar org/jetbrains/kotlin/kotlin-script-runtime/2.1.20/kotlin-script-runtime-2.1.20.jar
fetch reflect.jar org/jetbrains/kotlin/kotlin-reflect/1.6.10/kotlin-reflect-1.6.10.jar
fetch trove.jar org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330.jar
fetch coroutines.jar org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.0/kotlinx-coroutines-core-jvm-1.8.0.jar
fetch annotations.jar org/jetbrains/annotations/13.0/annotations-13.0.jar
fetch json.jar org/json/json/20240303/json-20240303.jar
fetch onnx.aar com/microsoft/onnxruntime/onnxruntime-android/1.30.0/onnxruntime-android-1.30.0.aar
fetch tokenizer.aar com/zhufucdev/hgtk/core-android/0.1.1/core-android-0.1.1.aar
unzip -p "$TEST_CACHE/onnx.aar" classes.jar > "$TEST_CACHE/onnx.jar"
unzip -p "$TEST_CACHE/tokenizer.aar" classes.jar > "$TEST_CACHE/tokenizer.jar"
if [[ ! -s "$ROOT/app/src/main/assets/jp_naist_dictionary.tsv" ]]; then
  bash "$ROOT/tools/prepare_large_dictionary.sh"
fi
SRC="$ROOT/app/src/main/java/com/flickq/keyboard"
CP="$TEST_CACHE/stdlib.jar:$TEST_CACHE/annotations.jar:$TEST_CACHE/json.jar:$TEST_CACHE/onnx.jar:$TEST_CACHE/tokenizer.jar"
java -cp "$TEST_CACHE/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 17 -cp "$CP" -d "$TEST_CACHE/tests.jar" \
  "$ROOT/tests/jvm-stubs/android/content/Context.kt" \
  "$ROOT/tests/jvm-stubs/android/content/res/AssetManager.kt" \
  "$ROOT/tests/jvm-stubs/android/util/Log.kt" \
  "$SRC/JapaneseSequenceModel.kt" "$SRC/HybridSearchSupport.kt" "$SRC/FluencyJapaneseEngine.kt" \
  "$SRC/CorpusLanguageModel.kt" "$SRC/WordCorpusLanguageModel.kt" "$SRC/AdaptiveNeuralRanker.kt" \
  "$SRC/UserDictionaryStore.kt" "$SRC/PretrainedJapaneseNeuralReranker.kt" \
  "$ROOT/tests/HybridRegression.kt"
java -Xmx512m -Dflickq.project="$ROOT" -cp "$TEST_CACHE/tests.jar:$TEST_CACHE/*" com.flickq.keyboard.HybridRegressionKt
