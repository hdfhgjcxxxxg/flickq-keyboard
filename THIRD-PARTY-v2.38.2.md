# Third-party components used by FlickQ v2.38.2

- NAIST-JDIC / `jpreprocess/naist-jdic` (pinned commit `394af50de2da4a9c73b1bd04fab43e85bb6f03ff`): BSD-3-Clause. The complete upstream COPYING notice is bundled at `app/src/main/assets/licenses/NAIST-JDIC-COPYING.txt`.
- LLM-jp 3 150M / `llm-jp/llm-jp-3-150m-instruct3`: Apache-2.0.
- ONNX conversion / `onnx-community/llm-jp-3-150m-instruct3-ONNX`: derived from the
  above model; FlickQ pins the INT8 ONNX SHA-256 in the build scripts.
- ONNX Runtime Android (`com.microsoft.onnxruntime:onnxruntime-android:1.30.0`): MIT.
- Hugging Face Tokenizers KMP (`com.zhufucdev.hgtk:core-android:0.1.1`): Apache-2.0.

FlickQ's own project license remains the repository `LICENSE` file. The pretrained
model is downloaded from its upstream distribution during the build, not committed to
this source archive.
