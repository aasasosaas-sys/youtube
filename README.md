# オフライン再生

YouTubeの音声・動画をPCに保存し、ネットなしで再生するアプリです。音声と映像は再圧縮せずに保存します。

Androidだけで使う場合は、PCの要らない[Android版](android/README.md)があります。以下はPC版の説明です。

## 使い方

1. このページの「Code」→「Download ZIP」で入手し、展開する
1. [Python 3.10以上](https://www.python.org/downloads/)を入れる（Windowsでは「Add python.exe to PATH」にチェック）
1. Windowsは `start.bat`、Macは `start.command` をダブルクリック。初回だけ準備に数分かかります
1. ブラウザが開いたらURLを貼り、「音声だけ」か「動画」を選んで「保存」

Macで開けないときは、ターミナルで `sh ` と入力し、`start.command` をドラッグしてEnterを押します。

保存先はホームフォルダの `YT-Offline` です。2回目以降の起動と再生にネットは要りません。

## スマホで聴く

1. PCで `start-phone.bat`（Macは `start-phone.command`）を起動する
2. 表示されたURLを、同じWi-Fiのスマホで開く
3. 「端末に保存」を押す。保存したファイルは外出先でもスマホの再生アプリで聴けます

スマホの画面でそのまま再生する場合は、PCの起動とWi-Fiが必要です。URLには合言葉が含まれるので、他人に見せないでください。

## 保存に失敗するとき

YouTube側の変更で動かなくなることがあります。部品は週1回、起動時に自動更新されます。すぐ更新するには `.venv` フォルダを消して起動し直してください。

## 注意

YouTubeの利用規約は、YouTubeの機能や権利者の許可によらないダウンロードを禁じています。また、違法にアップロードされたものと知りながら保存することは、私的利用でも日本の著作権法に違反します。自分の動画や、許可されたものに使ってください。

## テスト

```
.venv/bin/python -m unittest discover tests
```
