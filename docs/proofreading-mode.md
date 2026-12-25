# 校正モード（製作者モード）設計メモ

DAISY / EPUB の製作者が、Android 端末で製作物を再生しながら誤字・読み誤りを見つけた時点を
記録し、あとで元データを修正するための機能。段階 1（画面のボタンで記録）の設計。

対象は EPUB リーダー（EPUB、および EPUB に変換して読む DAISY 2.02 / DAISY 3 を含む）。
TTS 読み上げと Media Overlays（SMIL 音声同期）の両方で使える。

## 範囲

やること:

- 製作者モードのオン / オフ（設定画面のチェックボックス）
- リーダー画面のフローティングボタンで現在位置を記録（再生は止めない）
- 記録の一覧表示・ジャンプ再生・削除（リーダー内）
- 「現在の文をもう一度」と再生速度のクイック操作
- 校正ログのエクスポート（共有）と保存、全削除（設定画面）

やらないこと（段階 2 以降）:

- 通知 / ロック画面の記録ボタン（MediaSession のカスタムコマンド）
- ヘッドセットボタンでの記録
- タップゾーン / ジェスチャへの割り当て
- 語単位の位置（TTS の `onRangeStart`）
- DAISY の元 SMIL / par id との対応付け（`DaisyBook` の変換情報の拡張）
- メモ入力、スクリーンショット、OCR

## 利用の流れ

1. 設定 → 「校正（製作者モード）」で製作者モードをオンにする
2. 本を開いて再生する
3. 異常に気づいたら画面右の旗ボタンを押す（再生は止まらない。通知が出るだけ）
4. 聞き直したいときは「もう一度」ボタン、速度は速度ボタンで切り替える
5. 一覧ボタンで記録を確認し、行をタップするとその箇所へジャンプして再生
6. 設定 → 「校正（製作者モード）」のエクスポート / 保存でログを取り出す

## 画面

### リーダーのフローティングツールバー

`epub.reader.html` の `#divReader` 内（`#divContentContainer` と `#divFooterAll` の外）に
`#divProducerToolbar` を追加する。本文のタップ判定（`divContentContainer` の click）と
競合しない位置に置く。右端、下から 1/4 くらいの位置に縦に 4 つの丸ボタンを並べる。

| id | 表示 | 動作 |
| --- | --- | --- |
| `btnProducerSpeed` | 現在の速度（例 `1.25×`） | タップで次の速度、長押し（press）で前の速度へ。`EPUB_PLAYBACK_SPEED` を更新 |
| `btnProducerRepeat` | `icon-repeat` | 現在の文 / クリップを先頭から再生し直す |
| `btnProducerMark` | `icon-flag`（大きめ） | 現在位置を記録 |
| `btnProducerLog` | `icon-list` + 件数バッジ | 校正ログ一覧を開く |

表示条件:

- 製作者モードがオンのとき
- 本に再生手段があるとき（`epubPlayer.hasMediaOverlays()` または TTS が有効）
- 更新するタイミング: `initializationCompleted`、`onAssetRendered`、リーダー表示時（`initializeUI` / `loadVariables`）
- 速度ラベルは `onDRSUpdate`（`EPUB_PLAYBACK_SPEED` 変更時）にも更新

記録時の動作:

1. `epubPlayer.getPlaybackLocation()` を呼ぶ。`null` なら「再生中に押してください」と通知して終了
2. 記録レコードを作る（後述）
3. `RB.Producer.addMark(itemID, mark)` で即保存
4. バッジを更新し、「記録しました（N 件）」と短く通知する
5. 再生状態・ハイライト・スクロールには触れない

### 校正ログ一覧ポップアップ

`epub.reader.html` に `#divPopupProducerLog` を追加（`#divPopupPlaylist` と同じ作り）。
`#lstProducerLog` のリストビューで、現在の本の記録を読書順（`chapter.index`, `seq`, `epochMs`）に並べる。

各行:

- 章ラベル（小さい文字）＋ 記録したテキスト（前後を省略）
- 種別（音声 / TTS）、音声なら `audio.time`、記録時刻
- 行タップ: ポップアップを閉じてその箇所へジャンプし、再生を始める
- 右端の削除アイコン: その 1 件を削除

記録が 0 件のときは「記録はありません」の 1 行。開くたびに作り直す。

ジャンプの実装は、保存済み読書位置と同じ経路を使う:
`epubPlayer.setPosition(mark.chapter.href, null, mark.elementId, true)`。
章をまたぐ場合は描画後に再生が始まるよう `RB.EPUBReader.resumeAudioAfterRender = true` を立てる
（`onAssetRendered` の挙動を確認して調整）。

- TTS の `rb-tts-N` は同じ章の描画内容が同じなら同じ ID になるので、そのまま使える。
  スキップ設定を変えたなどで ID が見つからない場合は、`seq` の位置の文が `text` と一致するときだけ
  そこへジャンプし、一致しなければ「位置が見つかりません」と通知する。

### 設定画面

`settings.html` の Audio と Advanced の間に、折りたたみ `#colSettingsProducer`（「校正（製作者モード）」）を追加。

```
[x] 製作者モードを有効にする            ... inpchkToggleProducerMode / chkToggleProducerMode
    製作者モードでは、再生中にリーダー画面の旗ボタンで
    現在位置とテキストを記録できます。     ... txtProducerModeDescription
    保存済みの校正ログ: 12 件（3 冊）       ... txtProducerLogSummary（動的に更新）
[ エクスポート形式: CSV ]                  ... btnSettingsChangeProducerLogFormat（CSV / JSON を巡回）
[ エクスポート（共有） ]                   ... btnProducerLogExport
[ 保存 ]                                  ... btnProducerLogSave
（警告ブロック）校正ログをすべて削除        ... btnProducerLogDelete / txtProducerLogDelete
```

- トグルはリーダーのツールバー表示だけを切り替える。エクスポート / 保存 / 削除は
  製作者モードがオフでも使える（保存済みのログは取り出せる）。
- エクスポート / 保存は記録が 0 件なら「校正ログがありません」と通知して何もしない。
- 全削除は 2 段階確認: 1 回目のタップでボタンの文言を「もう一度押すと削除します」に変え、
  3 秒以内の 2 回目で削除。それ以外は元に戻す。
- 画面を開いたとき（`initializeUI`）と操作後に件数表示を更新する。
- 保存 / エクスポート後は `RB.UI.showNotification` で結果（保存先など）を通知する。

## 記録データ

### 保存場所

`RB.App.saveItemData(itemID, ['proofread', 'marks'], marks)` で、
ライブラリ項目データ（`app_library_item_data_<itemID>`）の中に本ごとの配列として保存する。

- 本をライブラリから削除すると項目データごと消える（ログも消える）
- 「ライブラリ項目をリセット」でも消える
- スクリプトの再スキャンでは消えない（項目データの `static` 以外は Librarian に上書きされない）
- 1 件あたり数百バイト。数百〜数千件なら localStorage で十分

### レコード

```js
{
  'id':         'm-1735012345678-3',            // 一意 ID（時刻 + 連番）
  'at':         '2026-12-24T15:04:05+09:00',    // 記録日時（ローカル時刻 + オフセット）
  'epochMs':    1735012345678,
  'mode':       'mo' | 'tts',
  'chapter': {
    'index':    12,                             // 読書順（ROD index）
    'href':     'OEBPS/text/ch03.xhtml',
    'label':    '第3章 出発'                     // 目次ラベル。無ければファイル名
  },
  'elementId':  'p-3' | 'rb-tts-12',            // フラグメント / 文の ID
  'seq':        4,                              // 章内の連番（0 始まり）
  'text':       '読み上げ中の文字列',             // TTS: 読み上げ文字列、MO: 要素のテキスト
  'sourceText': '表示テキスト' | null,            // TTS で読み上げ文字列と表示が異なるとき
  'prevText':   '前の文' | null,
  'nextText':   '次の文' | null,
  'audio':      null | {                        // mode === 'mo'
    'src':       'audio/ch03_02.mp3',
    'clipBegin': 12.34,                         // 秒（元音声ファイル内）
    'clipEnd':   16.20,
    'elapsed':   1.02,                          // 記録時のクリップ内経過（推定）
    'time':      13.36                          // clipBegin + elapsed
  },
  'rate':       1.25                            // 記録時の再生速度
}
```

補足:

- `chapter.index` は `EPUBRenderer` に `getCurrentRODIndex()` を足して取る
- `chapter.label` は目次（`getTOC()`）から `href` が一致する項目のラベルを探す。無ければ `href` のファイル名
- MO の `audio.src` / `clipBegin` / `clipEnd` は変換後の値ではなく、元の音声ファイルとクリップ（DAISY でも保持されている）
- MO の `elapsed` は `_wallClock` の線形時刻 − `linearized_clipBegin` の推定値（±0.2 秒程度）。厳密な音声位置が必要になったらネイティブから取る
- TTS の `text` は `TTSRenderer` がエンジンに渡している読み上げ文字列（ルビは読み）。
  `sourceText` は表示側のテキスト（ルビは `親文字(ルビ)` に正規化）
- 音声のみの DAISY 2.02 は合成した章（`minstrel_chapter_000N.xhtml`）と NCC のテキストが入る。
  元の SMIL 名 / par id はこの段階では記録しない（音声ファイル + 時刻 + 章ラベルで特定する）

## レンダラーに足す API

`web/js/rb.epub.reader.js` と `web/js/rb.epub.tts.js`。

- `EPUBRenderer.getPlaybackLocation()`: `_MORender.getPlaybackLocation()` に委譲。無ければ `null`
- `EPUBRenderer.repeatCurrent()`: 同上
- `EPUBRenderer.getCurrentRODIndex()`: `_currentRODIndex` を返す
- MO レンダラーの `getPlaybackLocation()`:
  現在の `_currentMOID` / `_currentMOIndex` から `elementId`, `seq`, `text`, `prevText`, `nextText`, `audio` を作る。
  テキストは `document.getElementById(id)` の内容を空白正規化し、ルビは `TTSText.rubyText` と同じ規則で `親文字(ルビ)` にする
- TTS レンダラーの `getPlaybackLocation()`:
  `_currentMOIndex` / `_currentMOID` と `_fragments[index]`（`text`, `sourceText`）から作る。`audio` は `null`。
  `TTSText.prepare()` の返すフラグメントに `sourceText` を追加する
- `repeatCurrent()`:
  - TTS: 現在の文があれば、再生中は `nativeSpeakFromCurrent()` で現在の文から読み直し、時計を文頭へ戻す。停止 / 一時停止中は `play()`
  - MO: 現在のフラグメントがあれば、そのメディアを `original_clipBegin` へシークし、時計を `linearized_clipBegin` に戻して再生する
    （`playFromMOFragment` は同じ ID だと再生 / 一時停止の切り替えになるので、専用の経路を作る）

どちらの `getPlaybackLocation()` も、再生中でなくても現在の文 / フラグメントが残っていれば位置を返す
（一時停止中に記録してもよい）。何も再生していなければ `null`。

## 設定・保存キー

| 種別 | 名前 | 保存キー | 既定値 |
| --- | --- | --- | --- |
| 真偽値 | `PRODUCER_MODE` | `app_producer_mode_key` | `false` |
| 選択値 | `PRODUCER_LOG_FORMAT` | `app_producer_log_format_key` | `'csv'` |

- `web/js/rb.storage.js` に `RB.Storage.Keys` を追加
- `web/js/rb.config.js` に `RB.Config.defaultValues` と `RB.Config.Producer.availableLogFormats = ['csv', 'json']` を追加
- 設定画面では既存の `drsManager` の登録方法に合わせる（真偽値は `inpchk...` + `chk...`、選択値は巡回ボタン）
- 製作者モードのトグルは設定画面のコールバックで `RB.Settings.applyProducerMode()` を呼び、
  説明やアクションの表示は常時のまま、ツールバー表示の判定にだけ使う

## エクスポート / 保存

### 形式

- 出力対象はライブラリに残っている全書籍。書名の順 → 読書順 → 記録順
- ファイル名: `minstrel-proofread-YYYYMMDD-HHMMSS.csv` / `.json`（端末のローカル時刻）
- 本文に改行は入れず空白へ正規化する

CSV（RFC 4180、UTF-8 BOM 付き、CRLF。`,` `"` 改行を含む値は `"` で囲み `"` は `""`）:

```
book_id, book_title, book_author, book_format, chapter_index, chapter_label, chapter_href,
mode, seq, element_id, text, source_text, prev_text, next_text,
audio_src, clip_begin, clip_end, audio_elapsed, audio_time, rate, marked_at
```

JSON:

```json
{
  "version": 1,
  "exportedAt": "2026-12-24T15:10:00+09:00",
  "books": [
    {
      "id": "…", "title": "…", "author": "…", "format": "EPUB",
      "marks": [ /* レコードそのまま */ ]
    }
  ]
}
```

書名・著者・形式はライブラリの項目情報から取り、無ければ空にする。

### エクスポート（共有）

- Android: 新しい Commander コマンド `shareFile`（パラメータ: `filename`, `mime`, `content`）
  - `cacheDir/proofread/<filename>` に書き、既存の `FileProvider`（authority は `${applicationId}.fileprovider`、
    `cache-path` は既に設定済み）で URI を作り、`Intent.ACTION_SEND` + `createChooser` で共有シートを出す
  - `CommanderPlugin` に `COMMAND_SHARE_FILE` を追加。成功で `"shared"` を返す
  - ブラウザ側の `RB.Producer.share()` は Android のときだけ呼ぶ
- PC（ブラウザ）: Blob + `<a download>` でダウンロードさせる（サーバー関与なし）
- 仕様の対称性のため、サーバーの `CommanderImpl` にも `shareFile` を追加する
  （データディレクトリの `exports/<filename>` に書き、`"saved"` を返す程度の実装。テスト可能）

### 保存

既存の `Commander.writeToFile` を使い、ストレージの `exports/<filename>` に書き出す（Android / PC 共通）。

- 書き出し後、`RB.UI.showNotification` で保存先相対パス（`exports/minstrel-proofread-….csv`）を通知
- 親ディレクトリは `writeToFile` 側で作成される想定（Android 側で作られない場合は実装時に追加）

## 変更するファイル

新規:

- `web/js/rb.producer.js`: 記録の読み書き、件数集計、エクスポート文字列の生成、共有 / 保存、設定画面の処理から呼ぶ共通関数
- `docs/proofreading-mode.md`: この文書

変更:

- `web/epub.reader.html`: スクリプト読み込み、`#divProducerToolbar`、`#divPopupProducerLog`
- `web/js/rb.epub.reader.js`: ツールバーの表示 / イベント、記録、一覧ポップアップ、ジャンプ、`EPUBRenderer` の API 追加、
  MO レンダラーの `getPlaybackLocation()` / `repeatCurrent()`
- `web/js/rb.epub.tts.js`: TTS レンダラーの `getPlaybackLocation()` / `repeatCurrent()`、`TTSText.prepare()` の `sourceText`
- `web/settings.html`: スクリプト読み込み、`#colSettingsProducer` セクション
- `web/js/rb.settings.js`: 設定の登録、`applyProducerMode`、件数表示、エクスポート / 保存 / 削除のハンドラ
- `web/js/rb.storage.js`: `Keys` 追加
- `web/js/rb.config.js`: 既定値と `availableLogFormats`
- `web/css/app.css`（または既存テーマの CSS）: ツールバーとバッジの見た目
- `web/i18n/rb.i18n.en.js`, `web/i18n/rb.i18n.ja.js`: 新しい文言（他の言語は英語にフォールバック）
- `android/android/app/src/main/java/com/github/naofum/minstrel/plugins/CommanderPlugin.java`: `shareFile`
- `server/src/main/java/minstrel/server/commander/CommanderImpl.java`: `shareFile`（対称性のため）
- `README.md`（必要なら機能一覧に追記）
- `test/`: 回帰テスト追加

主な文言キー:

`chkToggleProducerMode`, `txtProducerModeDescription`, `txtProducerLogSummary`, `btnSettingsChangeProducerLogFormat`,
`btnProducerLogExport`, `btnProducerLogSave`, `btnProducerLogDelete`, `txtProducerLogDelete`, `txtProducerLogDeleteConfirm`,
`btnProducerMark`, `btnProducerRepeat`, `btnProducerSpeed`, `btnProducerLog`, `txtProducerLog`, `txtProducerLogEmpty`,
`txtProducerMarkSaved`, `txtProducerNoPlayback`, `txtProducerNoLogs`, `txtProducerJumpMissing`,
`txtProducerExportDone`, `txtProducerSaveDone`, `txtProducerShareFailed`

## テスト

- Puppeteer（PC サーバー）:
  - 設定画面で製作者モードを切り替えると保存され、再読み込み後も保たれる
  - 項目データに記録を仕込んだ状態で、設定画面の件数表示・CSV / JSON のエクスポート内容・全削除
  - リーダーでツールバーの表示、ログ一覧の表示・削除・ジャンプ（`setPosition` 呼び出しの確認）
  - 速度ボタンで `EPUB_PLAYBACK_SPEED` が巡回すること
- Java（サーバー）: `CommanderImpl` の `shareFile` のテスト
- Android 実機（手動）: 共有シート、保存先、TTS と音声付き DAISY / EPUB での記録・もう一度・ジャンプ

## 実装順序

1. `RB.Producer`（保存、集計、CSV / JSON 生成）
2. レンダラー API（`getPlaybackLocation`, `repeatCurrent`, `getCurrentRODIndex`）
3. リーダーのツールバー、記録、一覧、ジャンプ、もう一度、速度
4. 設定画面（トグル、件数、形式、エクスポート / 保存 / 削除）
5. Android `shareFile`、サーバー側の対称実装
6. i18n、テスト、README

目安: 7〜12 人日（テストと翻訳を含む）。
