# Beryf Reader

<img src="app/src/main/assets/branding/beryf.svg" width="96" alt="Beryf Reader のアイコン" />

PDF・EPUB・Markdown を Android で読めるアプリです。PDF はスマホの画面幅に合わせて本文を表示し、気になる箇所を元のページ画像で確認できます。

[最新版の APK をダウンロード](https://github.com/sasakiy84/beryf-reader-android/releases/latest)。Android 16 以降の arm64 端末に対応します。

## 使い方

1. 「インポート」でファイルを選ぶか、他のアプリの共有先から「Beryf Reader」を選びます。共有された対応ファイルはそのまま取り込みます。PC から送る場合は「受け付けを開始」を押し、同じネットワーク上の PC のブラウザで表示された URL を開きます。URL をコピーして別のアプリを開いている間も、受け付けは続きます。
2. 「一覧」で資料の先頭をプレビューできます。サムネイルをタップすると資料が開き、鉛筆ボタンからタイトルの変更や資料の削除ができます。PDF は同梱の NDLOCR-Lite で端末上で認識し、認識が済んだページから本文を読めます。
3. 複数ページの PDF は、下部の「前へ」「次へ」、左右のスワイプ、右上のサムネイル一覧でページを移動できます。下部のページ番号をタップすると、番号を入力して移動できます。本文を長押しすると選択できます。「PDF」をオンにして本文をタップすると、その行を元の紙面で確認できます。下部のハンドルは上下にドラッグでき、一定の位置まで下げるとパネルが自動で閉じます。タップでも開閉できます。パネルを開いたままページを移動すると、移動先の原本を表示します。

   図表はキャプションを含む画像として表示します。画像をタップすると拡大できます。
4. 本文中の図版や表をタップすると、ピンチ操作で拡大・縮小できます。「設定」では、見本を見ながら本文の文字サイズ、行間、段落間の余白を調整できます。
5. 虫眼鏡を開くと、本棚では全資料のタイトルと本文を、読書画面では開いている資料の本文を検索できます。空白で複数の語句を区切ると、すべての語句を含むページや章が見つかります。PDF の本文は OCR 済みのページを検索できます。
6. 電子目次のある PDF・EPUB では、読書画面の目次ボタンから見出しを選んで移動できます。

検索用の索引は、取り込んだ資料や OCR が済んだ PDF ページからバックグラウンドで作り、端末内に保存します。更新前からある資料も順次処理します。OCR もバックグラウンドで進み、Android が処理を中断した場合は保存済みのページの続きから再開します。

対応ファイルはパスワードのない PDF、リフロー型の DRM なし EPUB、UTF-8 の Markdown（`.md`、`.markdown`）です。端末内に保存した文書はオフラインで読めます。

EPUB の本文と挿絵は、アプリ共通の読書スタイルで表示します。目次や本文の見出しを使って章を節ごとのページに分けます。

## ビルドとリリース

Linux では JDK 21、Android SDK Platform 36、Build Tools 36.0.0 を用意します。モデルを取得してから Gradle を実行します。

```sh
bash scripts/fetch-ocr-models.sh
./gradlew --dependency-verification=strict assembleDebug lintDebug assembleRelease
```

GitHub Actions は `vX.Y.Z` タグを受け取り、タグからバージョンを設定して未署名 APK をビルドする。別のジョブで署名と検証を行い、署名済み APK と `SHA256SUMS` を GitHub Releases に公開する。[方解抄のリリース手順](https://github.com/sasakiy84/excerpt-memo-ocr-android/blob/main/docs/release.md)

初回公開の前に、エイリアス `beryf-reader-release` の配布用 PKCS#12 鍵を用意し、リポジトリの GitHub Actions Secrets を設定する。

| シークレット | 値 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | PKCS#12 キーストアファイルを Base64 でエンコードした値 |
| `ANDROID_KEYSTORE_PASSWORD` | キーストアと鍵に共通のパスワード |

公開後の更新にも同じ署名鍵を使う。鍵とパスワードは Git や配布物に含めず、別途保管する。

## ライセンス

アプリのコードは MIT License。同梱するモデルやライブラリの出典とライセンスは、アプリの「設定」から確認できます。[同梱ライセンス](app/src/main/assets/licenses)

Beryf は、鉱物の名前「Beryl（ベリル）」と、要点や概要を意味する「Brief（ブリーフ）」を組み合わせた名前です。
