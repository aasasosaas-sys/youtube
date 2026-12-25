# オフライン再生

YouTubeの音声・動画をPCに保存し、ネットなしで再生するアプリです。音声と映像は再圧縮せずに保存します。

## 使い方

1. このページの「Code」→「Download ZIP」で入手し、展開する
1. [Python 3.10以上](https://www.python.org/downloads/)を入れる（Windowsでは「Add python.exe to PATH」にチェック）
1. Windowsは `start.bat`、Macは `start.command` をダブルクリック。初回だけ準備に数分かかります
1. ブラウザが開いたらURLを貼り、「音声だけ」か「動画」を選んで「保存」

Macで開けないときは、ターミナルで `sh ` と入力し、`start.command` をドラッグしてEnterを押します。

保存先はホームフォルダの `YT-Offline` です。2回目以降の起動と再生にネットは要りません。

## ブラウザだけで使う（GitHub Codespaces）

PCに何も入れず、スマホからも使えます。GitHubへのログインが必要です。

1. [Codespacesで開く](https://codespaces.new/aasasosaas-sys/youtube?quickstart=1)を押し、作成または再開する
2. 準備が終わるとアプリが開きます。開かないときは、下の「ポート」タブで「オフライン再生」の地球のマークを押します
3. URLを貼って保存し、「端末に保存」で手元の端末に移します。移したファイルはオフラインで聴けます

- YouTubeがGitHubからの接続を拒否し、保存できないことがあります。その場合は上のPC版を使ってください
- ポートの公開範囲は「Private」のままにしてください。「Public」にすると、URLを知る誰でも操作できます
- 個人アカウントの無料枠は、2コアの場合で月60時間ほどです（[最新の条件](https://docs.github.com/billing/managing-billing-for-your-products/about-billing-for-github-codespaces)）。使い終わったら [Codespacesの一覧](https://github.com/codespaces)で停止してください
- 長く使わないCodespaceは、保存したファイルごと自動で削除されます。必要なものは「端末に保存」してください

## スマホで聴く（PCから移す）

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
