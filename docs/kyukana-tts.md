# 旧かなづかいの読み上げ変換（kyukana）設計メモ

テキストのみの EPUB / DAISY を TTS で読み上げるとき、本文が旧かなづかい（歴史的仮名遣い）なら
[kyukana](https://github.com/naofum/kyukana) で現代仮名遣いに変換してから TTS に渡す。

## 方針

- 変換するのは **TTS に渡す読み上げ文字列（`TTSText.prepare` の `text`）だけ**。
  画面の表示・ハイライト・校正ログの `source_text` は元の旧かなのまま。
- 変換するのは **旧かなづかいと判定された本だけ**。現代かなづかいの文に変換をかけると
  誤変換（ちがう→ちごう など）が出るため、`GENDAI` と `UNKNOWN` は変換しない。
- 対象は TTS を使う読み上げのみ（Media Overlays の音声再生には使わない）。
  DAISY は EPUB に変換して同じ EPUB リーダーの TTS 経路に乗るので、テキスト付き DAISY にも効く。
- kyukana は Java ライブラリーなので、JavaScript からは既存の Commander ブリッジ経由で呼ぶ。
  Android（ネイティブプラグイン）と PC サーバーの両方に同じコマンドを実装する。

## 設定

- `TTS_KYUKANA_ENABLED`（localStorage: `app_reader_tts_kyukana_key`）、既定 `true`。
- 置き場所: EPUB / DAISY 共通の EPUB 設定画面（`epub.settings.html`）の Audio セクション、
  TTS トグル（「Read aloud books without audio」）の直下。
- オフのときは判定（サンプル抽出・`kyukanaDetect`）も変換（`kyukanaConvert`）も行わない。

## 判定（本を開いたとき）

- `EPUBRenderer.initialize` で展開・EPUB 解析が終わった直後（`onUnzipped`）に実行。
- 条件: 設定がオン、かつ `dc:language` が `ja` で始まる（`ja`, `ja-JP` など）。
- 読書順（ROD、`linear !== false`）の本文ドキュメントから、`<rt>`/`<rp>`/`script`/`style` を除いた
  本文テキストを先頭から最大 2000 字（`RB.Kyukana.SAMPLE_LENGTH`）集める。
  100 字未満なら判定しない。
- `Commander` の `kyukanaDetect` コマンドに渡し、`KYUKANA` / `GENDAI` / `UNKNOWN` を受け取る。
- 結果はその読書セッションの間、`EPUBRenderer` 内に保持（`getKyukanaStyle()`）。
  判定が終わるまで TTS の準備は待つ（`whenKyukanaReady`）。

## 変換（章を描画して TTS を用意するとき）

- `EPUBRenderer.render` の TTS 分岐で `TTSText.prepare()` の結果を得たら、
  判定が `KYUKANA` のときだけ、各文の `text` をまとめて `kyukanaConvert` に渡す。
- 変換結果（同じ長さ・同じ順序の配列）で `fragments[i].text` を差し替えてから
  `TTSRenderer` を作る。失敗時は元のテキストのまま。
- 変換・判定は非同期なので、`TTSRenderer` の生成と後続処理（音量・速度・先頭フラグメント・
  `renderedCallback`）を `finishRender()` にまとめ、完了後に呼ぶ。
  章の切り替えや破棄と競合しないよう、世代番号 `_renderSession` で古いコールバックを無視する
  （`setPosition` で新しい章を読み込むときと `destroy` で進める）。
- ハイライトは文単位で元の DOM のスパンに対して行うので、文字数が変わっても位置はずれない
  （kyukana の `toSourceRange` は使わない）。
- 読み上げ時間の見積もり（スライダー・残り時間）は変換後の文字数から計算される。
- 校正ログ（製作者モード）では、`text` に実際の読み上げ文字列（変換後）、`source_text` に
  元の表示テキストが入る。

## ブリッジ（Commander コマンド）

| コマンド | option | 戻り値（文字列） |
| --- | --- | --- |
| `kyukanaDetect` | `{ "text": "..." }` | `"KYUKANA"` / `"GENDAI"` / `"UNKNOWN"` |
| `kyukanaConvert` | `{ "texts": ["...", ...] }` | 変換後テキストの JSON 配列 |

- Android: `CommanderPlugin`（`io.github.naofum.kyukana.KanaStyleDetector` / `KyuKanaConverter.getDefault()`）。
  Gradle に JitPack リポジトリと `com.github.naofum:kyukana:0.1.2` を追加。
- サーバー: `CommanderImpl`。Maven に JitPack リポジトリと依存を追加し、`maven-shade-plugin` で
  実行可能 jar に同梱する（サーバーの実行時依存は JDK と kyukana のみ）。
- JS: `web/js/rb.kyukana.js`（`isEnabled`, `detect`, `convert`, `extractText`, `collectSample`）。

## ライセンス

- kyukana: Apache License 2.0（Copyright 2026 Naofumi Fukue）
- 同梱辞書の一部: mto（Copyright (c) 2014-2022, 奈幾乃）および kkh
  （Copyright (c) 2014-2026, 奈幾乃(uakms) / Copyright (c) 2024-2026, jn-njjp）由来、BSD 2-Clause。
  README のライセンス節に表示する。
