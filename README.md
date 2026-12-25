# Minstrel/吟遊詩人（モダナイズ版）

[English](README-en.md)

**Minstrel** は、音声付き電子書籍（Audio-eBook）のために作られた、自由ソフトウェアのハイブリッド読書アプリです。

このリポジトリは、[ReadBeyond][rb] / [Alberto Pettarin][ap] によるオリジナルの [Minstrel][webpage] を引き継いだ**モダナイズ版**です。
すばらしい仕事を残してくれたオリジナルの作者に深く感謝します。
読書エンジンと画面はそのままに、古い Cordova のビルドを現在の構成に置き換えています。

* すべてのプラットフォームで、**同じ `web/` のコード**を共有します。
* Windows/PC での開発用に、小さな **Java のバックエンド**（JDK の `HttpServer`、依存ライブラリなし）がアプリを配信します。
* **Android アプリ**は **Capacitor** とネイティブプラグインで作り直しました（音声の再生には **androidx.media3 / ExoPlayer** を使います）。

* バージョン: 4.2.0
* 作者: naofum@gmail.com
* オリジナルの作者: [Alberto Pettarin][ap] / [ReadBeyond][rb]
* ライセンス: MIT
* オリジナルの Web ページ: [Minstrel][webpage]

---

## リポジトリの構成

```
minstrel/
  server/   Windows/PC 開発用の Java 21（Maven）バックエンド（JDK HttpServer）
  web/      共通の画面。すべてのプラットフォームが使う唯一のソース
  android/  Capacitor 9 の Android アプリ（パッケージ com.github.naofum.minstrel）
  test/     エンドツーエンドの回帰テスト（Puppeteer）
  data/     実行時のデータとサンプルの本（minstrel/...）
  docs/     設計メモなど
```

プラットフォームの違いは、薄い通信層だけに閉じ込めています。

* ブラウザでは、ローカルの Java サーバーと HTTP で通信します
  （`/api/commander`、`/api/librarian`、`/api/unzipper`）。
* Android では、Capacitor のネイティブプラグインと通信します
  （`Commander`、`Librarian`、`Unzipper`、`Media`、`Importer`、`Tts`）。

---

## ビルドと実行

### 必要な環境

* **Java 21**（JDK）と **Maven**（Windows 用サーバー）
* **Node.js / npm**（Capacitor と回帰テスト）
* **Android SDK**（Android アプリ）
* Android Gradle プラグインには JDK 17 以上が必要です

### Windows / PC（ブラウザで動く Web アプリ）

1. リポジトリをクローンします。

    ```bash
    $ git clone https://github.com/naofum/minstrel.git
    $ cd minstrel
    ```

2. EPUB / CBZ / ABZ / DAISY のファイルを `data/minstrel/` に置きます。

3. Java サーバーをビルドして、アプリを起動します。

    ```bash
    $ powershell -File run.ps1
    ```

    （または `run.bat`）。`mvn package` を実行し、`http://127.0.0.1:8000/` でサーバーを起動して、ブラウザでアプリを開きます。
    初回は **「ライブラリを再スキャン」** を押して、本を読み込んでください。

### Android（Capacitor アプリ）

1. 依存パッケージを入れて、共通の `web/` を Android 側に同期します。

    ```bash
    $ cd android
    $ npm install
    $ npx cap sync android
    ```

2. コマンドラインでデバッグ版の APK を作ります。

    ```bash
    $ cd android/android
    $ ./gradlew assembleDebug
    # APK: android/android/app/build/outputs/apk/debug/app-debug.apk
    ```

    または、Android Studio でプロジェクトを開いて実行します。

    ```bash
    $ cd android
    $ npx cap open android
    ```

3. 接続した端末やエミュレーターで実行するには、次のようにします。

    ```bash
    $ npx cap run android
    ```

4. リリース版は R8（縮小・最適化・難読化）を有効にしてビルドします（後述）。

    ```bash
    $ cd android/android
    $ ./gradlew bundleRelease
    # リリースごとに app/build/outputs/mapping/release/mapping.txt を保存してください
    ```

> Android アプリは、共通の `web/` のコードをアプリのアセットから読み込みます
> （`npx cap sync` でコピーされます）。`web/` を変更したら、ビルドの前に必ず同期してください。
> データはアプリの外部ファイル用ディレクトリ（`.../com.github.naofum.minstrel/files/minstrel/`）に保存されます。
> 登録したフォルダの本は、コピーせずにその場で読みます（後述）。

### 回帰テスト（Windows の Web アプリ）

Java サーバーを起動してから、次を実行します。

```bash
$ cd test
$ npm install
$ npm test
```

---

## 機能

* 対応形式: EPUB 2、EPUB 3（リフロー型と固定レイアウト）、CBZ、ABZ、**DAISY 2.02、DAISY 3**
* 多言語の画面: 英語、イタリア語、デンマーク語、フランス語、ドイツ語、ポーランド語、スペイン語、トルコ語、日本語
* ファイルからの取り込み、ライブラリのスキャン、**フォルダの登録（コピーせずに読む）**
* ライブラリの並べ替え: 著者、タイトル、朗読者、再生時間、言語、シリーズ、最近開いた順
* ライブラリのタイトルでの絞り込みと、本のメタデータの表示
* 読書の設定を本ごとに保存し、全体の既定値も変更可能
* ナイトモード、色の変更、画面の向きの固定、画面の明るさ
* 読書用のフォントを複数収録（ディスレクシアの方向けの OpenDyslexic と TestMe を含む）
* タッチ操作の領域を変更可能
* 本の中のファイルを必要な分だけ展開
* EPUB 3 Media Overlays（SMIL、音声と本文の同期）にほぼ完全に対応
* 本文をタップして再生、同期ハイライト、自動スクロール
* アプリがバックグラウンドにあっても再生を継続
* 再生速度の調整（0.5〜2.0倍、音程を保ったまま）
* 注釈の表示
* 画像の拡大
* 本文の流れに含まれない（non-linear）コンテンツへの対応
* 本の CSS を無視、利用者の CSS で上書き
* JavaScript の実行の有効/無効
* CBZ のプレゼンテーションモードと画像情報、ABZ の M3U プレイリスト
* IPA 明朝フォント（日本語版）
* 音声のない本の読み上げ（TTS）。旧かなづかいの日本語は現代かなづかいに変換して読み上げ
* 校正（製作者モード）: 再生中の位置を記録し、一覧からジャンプ・CSV / JSON で書き出し

### このモダナイズ版での主な変更

* **音声エンジン**: Android アプリは、古い `MediaPlayer` と Sonic の `.so` の代わりに、
  **androidx.media3（ExoPlayer）** で音声を再生します。再生速度（0.5〜2.0倍）は組み込みの機能で、
  Sonic のネイティブライブラリは不要です。
* **Cordova の廃止**: Android アプリは、小さなネイティブプラグインを持つ **Capacitor** のプロジェクトです。
  共通の画面はアプリのアセットから配信します。
* **Windows/PC での開発**: 依存ライブラリのない **Java の HTTP サーバー**が、同じ `web/` のアプリをブラウザに配信します。
  Android の端末がなくても、リーダーの開発と試験ができます。
* **フロントエンドの刷新**: 古い jQuery Mobile / jQuery への依存を、小さな自前の代替
  （`jquery-mobile-shim.js`、`mini-jquery.js`、`mini-spectrum.js`）に置き換えました。
  見た目と動きはそのままで、依存によるリスクを減らしています。

### 追加した機能（Android）

#### ライブラリと取り込み

* **フォルダの登録（コピーしない）**: 「フォルダーを追加」で選んだフォルダ（SAF）を登録し、
  中の本をコピーせずにその場で読みます。読み取りの許可だけを保存し、
  インポートの画面で登録フォルダの一覧を表示して、削除もできます。
* **ファイルの取り込み**: 1冊ずつ選ぶ取り込みは、今までどおりアプリのフォルダにコピーします。
  ほかのアプリの「Minstrelで開く」にも対応しています。
* **差分スキャン**: 前回のスキャンからサイズと更新日時が変わっていない本は、解析と表紙のサムネイル作成を省きます。
* **手動スキャン**: 起動時の自動スキャンはやめ、保存済みの一覧を表示します。
  スキャンは「ライブラリを再スキャン」と、フォルダの追加・削除の直後に行います。
* **ZIP をその場で読む**: 本は Apache Commons Compress でシークしながら読み、必要なエントリーだけを取り出します。
  登録フォルダの本（`content://`）も、コピーせずに読みます。
* **CP932 のファイル名**: ZIP 内のファイル名が UTF-8 として正しくない場合は、CP932（Shift_JIS）として読みます。

#### DAISY 2.02 / DAISY 3

* 拡張子 `.zip` の DAISY の本を中身で判定し、ライブラリに「DAISY」として表示します。
* 本を開くときに、展開先に EPUB 3 の構成（OPF、目次、XHTML、SMIL 3.0）を作り直し、EPUB のリーダーで読みます。
  再生、ハイライト、縦書き、TTS、読書位置の保存は、EPUB と同じように使えます。
* DAISY 2.02 はテキスト付きと音声のみの両方に対応しています。音声のみの本は、目次（NCC）の見出しを章として表示します。
* DAISY 3 は DTBook を XHTML に、NCX を目次に変換します。テキストだけの DAISY 3 は TTS で読み上げます。
* 本の中のテキストファイルは、宣言された文字コード、UTF-8、CP932（Shift_JIS）の順に判定して読みます。
* DAISY の本の CSS は、単独のページ表示を前提にした位置や大きさの指定（`position`、`float`、固定の幅や高さ、大きな余白）を無効にします。

#### 読み上げ（TTS）

* 音声のない EPUB や DAISY 3 の本を、Android の音声合成（TextToSpeech）で読み上げます。設定でオフにできます。
* 本文を文ごとに分け、読み上げている文をハイライトし、自動でスクロールします。次の章へも自動で進みます。
* ルビのある箇所は、ルビの読みで読み上げます。
* 旧かなづかいの日本語の本は、読み上げ用に現代かなづかいに変換してから読み上げます（[kyukana][kyukana] を使用）。本を開いたときに本文の冒頭から判定し、旧かなづかいのときだけ変換します。設定（EPUB / DAISY の音声）でオフにできます（既定はオン）。
* 読み上げは MediaSession に組み込んでいるので、通知、ロック画面、Bluetooth やヘッドセットのボタンで、
  再生、一時停止、前後の文への移動ができます。画面を消しても読み続けます。
* 再生時間とスライダーは、文字数から見積もった値です。

#### 校正（製作者モード）

* 設定の「校正（製作者モード）」を有効にすると、再生できる EPUB / DAISY のリーダー右側に校正用のボタンが表示されます。
  再生中に旗ボタンを押すと、その時点の章・文・テキスト（SMIL 再生では音声ファイルと位置・経過時間）を記録します。再生は止まりません。
* 記録の一覧から、その箇所へジャンプして再生したり、1 件ずつ削除したりできます。
* 「もう一度」ボタンで現在の文 / クリップを頭から再生し直し、速度ボタン（タップで速く、長押しで遅く）で再生速度を切り替えられます。
* 設定画面から、記録した校正ログを CSV / JSON でエクスポート（Android は共有シート、PC はダウンロード）・保存（ストレージの `exports/`）・全削除できます。
* 記録は本ごとにライブラリの項目データへ保存され、本を削除すると一緒に消えます。
* 設計メモ: `docs/proofreading-mode.md`

#### 音声の再生

* **MediaSessionService**: 音声の再生はフォアグラウンドサービスの MediaSession で行い、
  通知とロック画面に再生の操作を表示します。音声付きの本と TTS で、同じ操作を使えます。
* **章をまたいだ再生**: 再生中に次のページや章へ進んでも、再生を続けます。
* **リーダーを閉じると停止**: リーダーの画面を抜けると、再生を止めて音声を解放します。
* **区間指定のない SMIL**: `clipBegin`/`clipEnd` のない `<audio>`（ファイル全体の再生）に対応しました。
  音声ファイルの長さは、ファイルのヘッダーから読みます。

#### 日本語の縦書き

* `vertical-rl` の本を縦書きで表示し、ヘッダーとフッターの間に収めます。
* 章の先頭（右端）から開き、ページは右から左へ進みます。タップの左右とスワイプの向きも入れ替えます。
* 再生中は、読み上げている箇所が見えるように自動でスクロールします。

#### 表示と互換性

* **崩れた XHTML**: XML として正しくない本文（閉じていない `<br>` など）は、HTML として読み直して表示します。
* **本の CSS の範囲**: 本の CSS は本文の中だけに効くよう書き換え、リーダーの画面に影響しないようにしました。
  CR だけの改行や `@charset` の宣言にも対応しています。
* **内部リンク**: 目次や注釈など、本の中へのリンクで正しく移動します。
* **最初に開くページ**: 初めて開く本は、目次の文書を飛ばして本文の最初のページから表示します。

#### ビルドと配布

* **R8**: リリース版は R8（縮小・最適化・難読化）を有効にしてビルドします。
  Google Play の DEX 最適化の要件（2027年2月から）に対応しています。
* **スプラッシュ画面とアプリのアイコン**: ベクター画像のスプラッシュ画面と、アダプティブアイコンにしました。

---

## ライブラリとツール

### フロントエンド（`web/`）

* [Hammer.js][hammer] - MIT（タッチ操作）
* [sprintf.js][sprintf] - 制限なし（文字列の整形）
* [cssbeautify.js][cssbeautify] - MIT
* `panzoom.min.js` - MIT（画像の拡大）
* `mini-jquery.js` - jQuery 互換の代替（このプロジェクト、MIT）
* `jquery-mobile-shim.js` - jQuery Mobile の代替（このプロジェクト、MIT）
* `mini-spectrum.js` - 色選択の代替（このプロジェクト、MIT）
* [Font Awesome][fontawesome] - OFL

### バックエンド（`server/`）

* JDK 21 の [`HttpServer`][jdkserver] - JDK に組み込み、実行時の依存ライブラリなし
* [kyukana][kyukana] 0.1.2 - Apache 2.0（旧かなづかいの変換。jar に同梱）
* [Maven][maven] と [JUnit 5][junit]（ビルドと試験）

### Android（`android/`）

* [Capacitor 9][capacitor] - Apache 2.0
* [androidx.media3 / ExoPlayer][media3] 1.11.0 - 音声の再生と MediaSession
* [Apache Commons Compress][commons_compress] 1.28.0 - Apache 2.0（ZIP をその場で読む）
* [kyukana][kyukana] 0.1.2 - Apache 2.0（旧かなづかいの変換）
* Android の TextToSpeech - 読み上げ
* [androidx.core:core-splashscreen][core_splashscreen]
* AndroidX AppCompat / CoordinatorLayout

### 試験（`test/`）

* [Puppeteer][puppeteer] - ブラウザでのエンドツーエンドの試験

---

## ドキュメント

主なドキュメントは、プロジェクトの[公式 Web ページ][webpage]と、ソースコードのコメントです。
モダナイズした構成では、コードを小さな部品（`server/`、`web/`、`android/`、`test/`）に分けているので、
オリジナルの一体型の Cordova のソースより追いやすくなっています。
`docs/` には設計のメモがあります。

---

## 今後の課題

* 全文検索、辞書や単語帳、注釈の書き込み
* アプリ内での本のダウンロード
* 利用者が用意したフォントの利用
* OPDS への対応
* ページ分割の改善、固定レイアウトの見開きとパラレルテキストへの対応
* 縦書きのページ分割表示（`reflowable-paginate`）への対応
* 複数巻に分かれた DAISY と、著作権保護された DAISY への対応
* Android アプリのテストの整備
* 読書エンジンには、本文の XHTML を直接書き換える古いやり方が残っています。
  将来 `<iframe>` を使った描画に変えれば、なくせます。

---

## 支援と貢献

オリジナルの作者に感謝するとともに、貢献を歓迎します。

コードで貢献できる場合は、プルリクエストを送ってください。
既存のコードの書き方に合わせ、プルリクエストの前に動作を確認してください。

JS とネイティブプラグインの間の仕様を追加・変更する場合は、ブラウザ（HTTP）と Android（Capacitor）の
両方のバックエンドで動くようにしてください。`web/` の層は共通だからです。

不具合を見つけたと思ったら、
[GitHub の Issue](https://github.com/naofum/minstrel/issues) で報告してください。

**プルリクエストを送ると、貢献したコードに MIT ライセンスを適用することに同意したものとみなされます。**

---

## 法的な情報

### ライセンス

**Minstrel** は MIT ライセンスで公開しています。
詳しくは [LICENSE](LICENSE) を見てください。

### プライバシーポリシー

私たちは、自分たちのプライバシーと同じように、利用者のプライバシーを大切にします。
電子書籍、読書の設定、読書の統計について、いかなるデータも集めません。

* Android では、電子書籍を WebView で表示し、音声を組み込みの再生エンジンで、
  読み上げを端末の音声合成で再生します。インターネットとデータを送受信しません。
* Windows/PC では、開発用にローカルの `http://127.0.0.1` のサーバーからアプリを配信します。
  ネットワークには接続しません。

### フォントのライセンス

ライセンスの文面は、英語の原文のまま掲載します。

#### Amaranth

Copyright © 2011, Gesine Todt (hallo@gesine-todt.de), with Reserved Font Name Amaranth. This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


#### Andika

Copyright © 2004-2011, SIL International (http://scripts.sil.org), with Reserved Font Names 'Andika' and 'SIL'. This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


#### Avería Serif

Copyright © 2011, Dan Sayers (i@iotic.com), with Reserved Font Name Avería Serif. This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


#### Charis SIL

This Font Software is Copyright © 1997-2011, SIL International (http://scripts.sil.org/) with Reserved Font Names "Charis" and "SIL". This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


#### Font Awesome

Copyright © 2014, Dave Gandy (http://fontawesome.io), with Reserved Font Name Font Awesome. This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


#### Gentium

Copyright © 2003-2008, SIL International (http://scripts.sil.org), with Reserved Font Names "Gentium" and "SIL". This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


#### EB Garamond

Copyright © 2010, 2011, 2012 Georg Duffner (http://www.georgduffner.at). This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


#### IPA Font

Copyright © CITPC (https://moji.or.jp/ipafont). This Font Software is licensed under the IPA Font License, Version 1.0.

Web: [https://moji.or.jp/ipafont/license/][ipa_fonts]


#### OpenDyslexic Font

Copying is an act of love. Please copy. OpenDyslexic(open-dyslexic) by Abelardo Gonzalez is licensed under a Creative Commons Attribution 3.0 Unported License. Based on a work at dyslexicfonts.com.

Web: [http://opendyslexic.org/][open_dyslexic_font]


#### Roboto

Copyright © 2012 Christian Robertson (https://plus.google.com/110879635926653430880/about). This Font Software is licensed under the Apache License, Version 2.0.

Web: [http://www.google.com/fonts/specimen/Roboto][roboto]


#### TestMe

Copyright © 2013 Luciano Perondi (www.synsemia.org|molotro@gmail.com). Derived from Titillium Copyright © 2008-2010, Accademia di Belle Arti di Urbino (www.campivisivi.net|direzione@accademiadiurbino.it), with Reserved Font Name TestMe. This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


#### Volkhov

Copyright © 2011, Cyreal (www.cyreal.org), with Reserved Font Name "Volkhov". This Font Software is licensed under the SIL Open Font License, Version 1.1.

Web: [http://scripts.sil.org/OFL][sil_ofl_fonts]


### 旧かなづかい変換（kyukana）のライセンス

読み上げ前の旧かなづかい変換には [kyukana][kyukana] を使っています。

* kyukana: Copyright 2026 Naofumi Fukue. Apache License, Version 2.0
* 同梱の辞書データの一部は次の作品に由来します（BSD 2-Clause License）。
  * mto（https://github.com/uakms/mto）: Copyright (c) 2014-2022, 奈幾乃
  * kkh（https://github.com/okikae/kkh）: Copyright (c) 2014-2026, 奈幾乃(uakms) / Copyright (c) 2024-2026, jn-njjp

### 商標

`EPUB` は International Digital Publishing Forum（IDPF）の登録商標です。

Web: [http://idpf.org/][epub]

---

## 謝辞

Minstrel を作り、自由ソフトウェアとして公開してくれたオリジナルの作者 **Alberto Pettarin** と
**ReadBeyond** に深く感謝します。このモダナイズ版は彼らの仕事の上に成り立っており、
それなしには存在しませんでした。

オリジナルのプロジェクトからの謝辞:

* Antonio Tombolini と Simplicissimus Book Farm の技術スタッフから、多くの有益な意見をいただきました。
* Marta D'Asaro がアイコンをデザインしました。
* Iacopo Balocco が OpenDyslexic フォントの収録を提案しました。
* Carlo Fantozzi と Nicola Zago が、画面の改善をいくつも提案しました。
* SBF フォーラムの多くの利用者から、貴重な意見をいただきました。
* Marco Iannacone が TestMe フォントの収録を提案しました。
* Fabrizio Venerandi が、本文の流れに含まれない項目を扱う EPUB リーダーの設定のきっかけをくれました。

[rb]: http://www.readbeyond.it/
[ap]: http://www.albertopettarin.it/
[webpage]: http://www.readbeyond.it/minstrel/
[epub]: http://idpf.org/
[hammer]: https://github.com/EightMedia/hammer.js
[sprintf]: https://github.com/alexei/sprintf.js
[cssbeautify]: http://cssbeautify.com/
[fontawesome]: http://fontawesome.io/
[open_dyslexic_font]: http://opendyslexic.org/
[roboto]: http://www.google.com/fonts/specimen/Roboto
[sil_ofl_fonts]: http://scripts.sil.org/OFL
[ipa_fonts]: https://moji.or.jp/ipafont/license/
[jdkserver]: https://docs.oracle.com/en/java/javase/21/docs/api/jdk.httpserver/module-summary.html
[maven]: https://maven.apache.org/
[junit]: https://junit.org/junit5/
[capacitor]: https://capacitorjs.com/
[media3]: https://developer.android.com/media/media3/exoplayer
[commons_compress]: https://commons.apache.org/compress/
[core_splashscreen]: https://developer.android.com/develop/ui/views/launch/splash-screen
[puppeteer]: https://pptr.dev/
[kyukana]: https://github.com/naofum/kyukana
