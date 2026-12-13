# Eyewear Companion

初代 HUAWEI Eyewear を「耳元の通訳」と「声で呼べるAIの窓口」にする Android アプリです。
開発時の想定端末は HONOR 400 Pro（Snapdragon 8 Gen 3 / 12GB / Android 15・MagicOS 9）。

- **オフライン翻訳**: 相手の声をスマホのマイクで拾い、Cohere Transcribe 2 で書き起こし、PLaMo 3 Translate で訳し、メガネで読み上げます。止めるまで続きます。モデルはすべて端末に保存して動かします。
- **AIエージェント**: メガネのダブルタップなどで呼び出し、話した内容を Claude・ChatGPT・Gemini・Museに届け、返事を読み上げます。従量課金のAPIは使わず、契約済みのサブスクだけで動きます。
- **省電力**: 無音のあいだは軽い音量判定だけを回し、重い処理は話し声が来たときだけ動かします。メガネのマイク（通話用の経路）はエージェントに話す数秒だけ開きます。

## しくみ

| 部分 | 中身 |
|---|---|
| 話し声の検出 | 音量の門 → Silero VAD（sherpa-onnx） |
| 書き起こし | Cohere Transcribe 2（Nano int8 / 2B int8、sherpa-onnx 2.0.4） |
| 翻訳 | PLaMo 3 Translate 0.8B / 2B（GGUF Q4_0、llama.cpp b11960 を JNI で同梱） |
| 読み上げ | Android の TTS をアシスタント用の音声経路で出す（A2DP） |
| エージェントへの届け方 | ① 公式アプリをユーザー補助で自動操作 ② Termux の公式CLI ③ 公式アプリに渡すだけ |

### エージェントへの届け方

「おまかせ」にすると、画面のロックが解けていて自動操作が有効なら①、そうでなければ②、どちらも無理なら③を使います。宛先ごとに固定もできます。

1. **公式アプリの自動操作**: ChatGPT・Claude・Gemini・Meta AI（Muse）の公式アプリを開き、入力欄に文字を入れて送信し、返事が出そろうのを待って読み取ります。画面が消えている・ロック中のときは動きません（Android の制約）。
2. **Termux の公式CLI**: Claude Code・Codex CLI・Gemini CLI を Termux で動かします。画面が消えていても動きます。Muse には CLI がないので、ロック中は通知で渡します。
3. **渡すだけ**: 文字をコピーして公式アプリを開きます（返事は読み上げません）。

呼びかけで宛先を変えられます。「クロード、」「チャッピー、」「ジェミニ、」「ミューズ、」などで始めると、その相手に届けます。呼びかけがなければ直前の相手、それもなければ既定の相手です。

## 入れ方

1. [Actions](../../actions) の最新の成功した実行から `eyewear-companion-apk` を取り、APK を入れる（release も debug の鍵で署名してあります）。
2. アプリを開き、「準備」の項目を上から順に許可する。
3. 「モデル」で必要なものを取る（Wi-Fi のときだけ取ります）。最低限は Silero VAD・Cohere Nano・PLaMo 0.8B。エージェントの書き起こしを高精度にするなら Cohere 2B も。

### メガネのジェスチャー

AI Life アプリで、ダブルタップを「音声アシスタント」に割り当てる。初めてダブルタップしたときに、使うアプリとして Eyewear Companion を選ぶ（スマホの「デフォルトのアプリ → デジタルアシスタント」でも選べます）。
ほかに、クイック設定のタイル・常駐通知のボタン・（設定で入れれば）再生ボタンでも呼べます。

### 公式アプリの自動操作

スマホの「設定 → ユーザー補助 → Eyewear Companion」を有効にする。
読み取れる範囲は4つの公式アプリだけに絞ってあります。

### Termux の公式CLI（画面オフでも使いたい場合）

1. Termux を F-Droid か GitHub から入れる（Play ストア版は古い）。
2. `~/.termux/termux.properties` に `allow-external-apps = true` と書き、Termux を再起動。
3. CLI を入れて、**自分で**それぞれのサブスクでログインする。Termux で直接動かない CLI は proot-distro の Debian に入れれば、受け口が自動で探します。
   ```
   pkg install nodejs proot-distro
   npm i -g @anthropic-ai/claude-code @google/gemini-cli
   proot-distro install debian   # Codex など、Termux で直接動かないもの用
   ```
4. このリポジトリの `termux/eyewear-ask` を `~/bin/eyewear-ask` に置いて `chmod +x`。
5. アプリの「準備」で Termux の権限を許可する。

### MagicOS で止められないように

「電池の最適化から外す」を開いて対象外にする。ほかに MagicOS の「アプリ起動管理」で手動管理にし、自動起動・バックグラウンド実行を許可しておくと安定します。

## 気をつけること

- 公式アプリの自動操作やCLIの非対話実行は、各社の利用規約でグレーな使い方です（Anthropic のコンシューマー規約は自動化された方法でのアクセスを制限、OpenAI は出力の自動抽出を禁止）。使うかどうかは自己判断で。
- 実機では未確認のことがあります。
  - MagicOS でダブルタップが音声アシスタントとしてこのアプリに届くか
  - 書き起こしと翻訳の実際の速さ・電池の減り
  - 公式アプリ4つの画面構成に自動操作が合っているか（アプリの更新で崩れることがあります）
  - Termux 上での各CLI、`codex exec resume --last` と `gemini -r latest` で会話が続くか
  - PLaMo 3 Translate 2B の配布ファイル名
- モデルは合わせて最大約5GBあります。

## 既定値

設定はアプリの画面で変えられます。

| 項目 | 既定 |
|---|---|
| 翻訳のマイク / エージェントのマイク | スマホ / メガネ（取れなければスマホ） |
| 翻訳の書き起こし / エージェントの書き起こし | Nano / 2B（なければ Nano） |
| 翻訳モデル | PLaMo 3 Translate 0.8B Q4_0 |
| 参考にする直前の訳 | 2つ |
| スレッド数 | 書き起こし 2 / 翻訳 4 |
| 訳の読み上げ / 読み上げ中の聞き取り停止 | あり / なし |
| 既定の相手 / 届け方 | Claude / おまかせ |
| 自動操作で返事を待つ時間 / 終わったらホームへ | 120秒 / 戻す |
| 再生ボタンでエージェント | 切 |
| エージェント用モデルを外すまで | 10分 |
| 話し終わりの判定 | 翻訳 0.5秒 / エージェント 1.2秒の無音（話し始めなければ8秒、最長120秒） |
| CLI の返事待ち | 10分 |

## ビルド

Android SDK と NDK があれば `./gradlew :app:assembleDebug`。sherpa-onnx の AAR は先に `app/libs/` へ置きます（取り方は `.github/workflows/build.yml`）。
