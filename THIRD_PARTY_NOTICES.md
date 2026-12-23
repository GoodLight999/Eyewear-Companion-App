# 使っている他者のソフトウェアとモデル

## APK に入っているもの

| 名前 | 使い方 | ライセンス |
|---|---|---|
| [llama.cpp](https://github.com/ggml-org/llama.cpp)（タグ b11960） | 翻訳モデルを端末で動かす。ビルド時に取得して組み込む | MIT |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.4 | 書き起こしと話し声の検出。ビルド時に AAR を取得して組み込む | Apache License 2.0 |
| AndroidX・Jetpack Compose・Material 3 | 画面と常駐 | Apache License 2.0 |
| kotlinx.coroutines | 非同期処理 | Apache License 2.0 |
| [OkHttp](https://github.com/square/okhttp) 4.12.0・Okio | オンライン翻訳の WebSocket | Apache License 2.0 |
| [Gson](https://github.com/google/gson) 2.11.0 | オンライン翻訳の JSON | Apache License 2.0 |

ビルドに使う Gradle Wrapper（`gradle/wrapper/gradle-wrapper.jar`）は Apache License 2.0 です。

## 利用者が端末に取得するモデル（このリポジトリと APK には含まない）

アプリの「モデル」欄から、利用者が配布元から直接取得します。使い方はそれぞれの条件に従ってください。

| モデル | 配布元 | ライセンス |
|---|---|---|
| Silero VAD | sherpa-onnx の配布物 | MIT |
| Cohere Transcribe 2 / 2 Nano（sherpa-onnx 向けに変換したもの） | Hugging Face | Apache License 2.0（元のモデル） |
| PLaMo 3 Translate 0.8B / 2B（GGUF） | [Hugging Face（pfnet）](https://huggingface.co/pfnet/plamo-3-translate-0.8b-GGUF) | [PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-ja)（個人・非商用は無料。商用は登録などの条件あり） |

## 参考にした公開資料

メガネの通信の仕組みは、`docs/eyewear-research.md` に挙げた公開の解析資料を読んで、このアプリ用に書き起こしました。それらのコードは取り込んでいません。
