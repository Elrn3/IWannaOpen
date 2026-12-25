# 手伝ってくれる方へ / Contributing

[English](#english)

バグの報告は、[README](README.ja.md) の「バグを見つけたら」のやり方でお願いします。コードを直すときは、次のことを守ってください。

## コードの出どころ

このプロジェクトは GPL-2.0-only です。これと組み合わせられるコードしか使えません。

- **使えるもの：** 自分で書いたもの、GPL-2.0（GPL-2.0-only、GPL-2.0-or-later）、MIT、BSD、Zlib、パブリックドメイン。もとにしたものは、ファイルの初めと [docs/licences.md](docs/licences.md) に書く
- **使えないもの：** GPL-3.0、AGPL、LGPL-3.0、Apache-2.0 だけのもの、ライセンスの書かれていないもの。GameMaker のゲームを動かすほかのプログラムのうち、Butterscotch（AGPL-3.0）、UndertaleModTool と libgm（GPL-3.0）、YoYo Games の HTML5 版（Apache-2.0）はこれに当たる
- GameMaker の実行部分を逆アセンブルして、そのコードを写すことはしない。動きは、公開されている資料と、テスト用のゲームを本物で動かした結果で確かめる

## ゲームは作者のもの

- ゲームのファイル、画面写真、音、GML、データを書き出したものは、リポジトリにも issue にも入れない。テストに使うゲームは `testgames/` に置く（git に入らない）
- ゲームを配る・ダウンロードさせる機能や、ゲームの絵・音・コードを取り出す機能を、アプリに入れない

## 直すとき

- 動きは、もとの実行環境に合わせる。遊びやすくするために、ゲームの動き（乱数、当たり判定、速さなど）を変えない
- [docs/testing.md](docs/testing.md) のテストを通す。GameMaker: Studio のゲームに関わる直しでは、本物と比べるテスト（`scripts/gms-reftest.sh`）で、違う行が増えないことも確かめる
- `OpenGMK/`、`forks/` の中は、それぞれ別のリポジトリです

## 翻訳

日本語と英語のほかの文は、その言語を母語とする人に見てもらっていません。おかしなところを見つけたら、直すプルリクエストか [issue](../../issues) で教えてもらえると助かります。

アプリの文字は、言語ごとに `android/app/src/main/res/values-言語/strings.xml` にあります。英語だけは `values/strings.xml` で、どこにどう出る文なのかの説明も、そこに書いてあります。

- `%1$s` や `%2$d` には、名前や数が入る。順番は変えてよいが、なくしてはいけない。`\n` は改行
- 文の中で “…” や「…」に入れたボタンの名前は、ボタンに書いてある文字と同じにする
- 数で形が変わる言語では、`plurals` に、その言語にある形を全部書く
- 直したら `.\scripts\test-java.ps1` で確かめる（足りない文、違うボタンの名前などを教えてくれる）

言語を足すときは、英語のファイルを新しいフォルダ（`values-fr` や `values-b+zh+Hans` のような名前）に写して訳し、`res/xml/locales_config.xml` にその言語を足します。`android/build-apk.ps1` は、フォルダを自動で見つけます。

## English

Please report bugs as described in the [README](README.md) under “If you find a bug”. For changes to the code:

- IWannaOpen is GPL-2.0-only, so only code that fits it can be used: your own, GPL-2.0, MIT, BSD, Zlib or public domain, named in [docs/licences.md](docs/licences.md). Not GPL-3.0, AGPL, LGPL-3.0, Apache-2.0-only or unlicensed code, and nothing copied from a disassembly of GameMaker's runners
- Games belong to their authors: no game files, screenshots, sounds or extracted data in the repository or in issues, and nothing in the app that hands out games or takes art, sounds or code out of them
- Match what the original does, also where changing it would make games easier, and run the tests in [docs/testing.md](docs/testing.md)
- `OpenGMK/` and the folders in `forks/` are repositories of their own

### Translating

Apart from Japanese and English, no native speaker has looked at the texts yet. If something sounds wrong, a pull request or an [issue](../../issues) would be a great help.

The app's texts are in `android/app/src/main/res/values-LANGUAGE/strings.xml`, one file for each language. The English ones are in `values/strings.xml`, where comments say where a text shows up.

- `%1$s`, `%2$d` and so on stand for a name or number that's put in. You can change their order, but don't leave one out. `\n` starts a new line
- The names of buttons in quotation marks have to be the same as on the button itself
- In `plurals`, write every form that the language has
- Then run `.\scripts\test-java.ps1`. It finds missing texts, wrong names of buttons and the like

To add a language, copy the English file to a new folder, with a name like `values-fr` or `values-b+zh+Hans`, translate it, and add the language to `res/xml/locales_config.xml`. `android/build-apk.ps1` finds the folder by itself.
