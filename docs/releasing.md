# 新しい版の出し方

使っている人が、ゲームもセーブも失わずに、今のアプリに上書きで入れられる版を出すための手順です。

## 変えてはいけないもの

一度公開したら、次のものは変えられません。変えると、使っている人のところで更新できなくなるか、セーブが見えなくなります。

| もの | どこ | 変えるとどうなるか |
|---|---|---|
| パッケージ名 | `android/release.psd1` の `Package` | 別のアプリとして入る（ゲームもセーブも空） |
| 署名の鍵 | リポジトリの外。証明書の指紋が `release.psd1` の `Certificate` | 上書きで入れられない。消して入れ直すと、セーブも消える |
| ファイルの置き場所と形 | `files/games/`、`files/registry.txt`、`files/reports/`、アプリの内部の `layouts/`・`zoom/`・`undo/`、SharedPreferences の `game_notes`・`settings` | 前の版のデータが読めなくなる。変えるときは、古い形も読めるようにして、読んだあとで移す |
| 書き出したファイルの形 | `TransferIndex.java`（`version`） | 前に書き出したファイルが読み込めなくなる。項目を足すのはよい。意味を変えるなら `version` を上げて、古いものも読む |
| 最低の Android の版 | `build-apk.ps1` の `--min-sdk-version`（26） | 上げると、古いスマホでは更新できなくなる |

版の番号は `android/app/src/main/AndroidManifest.xml` にあります。Android が新しいかどうかを見るのは `versionCode` だけなので、`versionName` から決めます：1.2.3 なら 10000×1 + 100×2 + 3 = 10203（`build-apk.ps1 -Release` が確かめる）。

## 初めの1回だけすること

1. `android/release.psd1` の `Package` と `ProjectPage` を決める。パッケージ名は、自分が持っているドメインか、`io.github.アカウント名.アプリ名` のような形（小文字）にする。`ProjectPage` を入れると、アプリに「新しいバージョンを確認」「ソースコード」「報告のページを開く」が出る
2. 鍵を作る。パスワードは自分で決めて打つ（12文字以上）。出てきた指紋を `release.psd1` の `Certificate` に書く
   ```powershell
   .\android\make-release-key.ps1
   ```
3. **鍵のファイルとパスワードの控えを、この PC の外にも置く。** なくすと、だれもアプリを更新できなくなる。リポジトリ、issue、チャットには絶対に載せない
4. GitHub の同じアカウントに、4つのリポジトリを置く。`OpenGMK`、`ramen`、`udon` は、もとのリポジトリの Fork ボタンで作り、`IWannaOpen` は空で作る。サブモジュールは `../OpenGMK` のような相対アドレスなので、同じアカウントにあれば、そのままつながる。`OpenGMK`、`ramen`、`udon` を先に送る。送ったあと、この3つの既定のブランチ（Settings → General → Default branch）を `iwannaopen` にすると、開いた人に、変えてある写しだという説明が最初に見える
   ```powershell
   $account = 'Elrn3'
   foreach ($r in 'OpenGMK', 'forks\ramen', 'forks\udon') {
       git -C $r remote rename origin upstream
       git -C $r remote add origin "https://github.com/$account/$(Split-Path $r -Leaf)"
       git -C $r push -u origin iwannaopen
   }
   git remote add origin "https://github.com/$account/IWannaOpen"
   git push -u origin main
   ```
   GitHub の公式コマンド `gh`（https://cli.github.com/ ）でもできる。`gh auth login` でサインインし、`gh repo fork OpenGMK/OpenGMK --clone=false`、`gh repo create IWannaOpen --public` のように作る

## 毎回すること

1. [CHANGELOG.md](../CHANGELOG.md) に、使う人から見て変わったことを書く
2. `AndroidManifest.xml` の `versionName` と `versionCode` を上げる
3. [testing.md](testing.md) のテストを通す
4. 4つのリポジトリの変更を、全部コミットする（コミットしていないものがあると、次のビルドは止まる）
5. ビルドする。初めに鍵のパスワードを聞かれるので打つ（あとは待つだけ）。できあがりは `android\build\release\IWannaOpen-版.apk` と、その SHA-256
   ```powershell
   .\android\build-apk.ps1 -Release
   ```
6. **前の版を入れたスマホかエミュレータに、上書きで入れて確かめる。** ゲームの一覧、セーブ、タグ、ボタン配置、コントローラーの割り当てが残っていて、ゲームが始まること
   ```powershell
   adb install -r .\android\build\release\IWannaOpen-0.2.0.apk
   ```
7. 4つのリポジトリにタグを付けて、プッシュする。GPL では、配った APK とぴったり同じソースを渡せるようにしておかなければならない。APK がどのコミットから作られたかは、「このアプリについて」にも出る。タグは、IWannaOpen が `v0.2.0`、ほかの3つが `iwannaopen-0.2.0`（OpenGMK には、もとの OpenGMK の版のタグがあるため）
   ```powershell
   foreach ($r in 'OpenGMK', 'forks\ramen', 'forks\udon') { git -C $r tag iwannaopen-0.2.0; git -C $r push origin HEAD iwannaopen-0.2.0 }
   ```
   ```powershell
   git tag v0.2.0; git push origin HEAD v0.2.0
   ```
8. GitHub の Releases で、タグ `v0.2.0` のリリースを作り、CHANGELOG の内容を書いて、APK と `.sha256` を付ける。APK は1つだけにする（Obtainium が迷わないように）。`gh` なら
   ```powershell
   gh release create v0.2.0 (Get-Item .\android\build\release\IWannaOpen-0.2.0.apk*).FullName --title 'IWannaOpen 0.2.0' --notes-file 説明.md
   ```

テスト用の鍵で更新を試すには、`release.psd1` を写して書きかえたものを `-Settings` で渡し、`IWANNAOPEN_KEYSTORE`（鍵の場所）と `IWANNAOPEN_KEY_PASSWORD`（テスト用の鍵のパスワード）を設定します。

## Android の開発者の確認

Google は、確認の済んでいない開発者のアプリを、Google Play の外からも入れにくくしています（2026-12-25 に、下のページで確かめた）。

- 2026年9月30日から、ブラジル、インドネシア、シンガポール、タイで始まっている。2027年1月からほかの国にも広げる予定で、日本がいつからかは書かれていない
- 登録していないアプリも入れられるが、使う人が、開発者向けオプションで「確認されていない開発者のアプリを許可」をオンにし（初めの1回は24時間待つ）、警告のあとで「インストールする」を選ぶ必要がある。adb では、これまでどおり入れられる
- 登録するのは、パッケージ名と、署名の証明書の指紋。身分証を出す「完全」なアカウントと、身分証なしで50台までの「限定」のアカウントがある
- 自分のものだと示すには、Google から渡された短い文を assets に入れて、その鍵で署名した APK を出す。`-ExtraAssets フォルダ` で、フォルダの中のファイルを assets に足せる
- まだ登録していない。README の「入れ方」に、止められたときの進め方を書いてある。登録したら消す

https://developer.android.com/developer-verification/guides

## Google Play に出すなら

まだ準備していません。要るもの：targetSdk 36（済み）、16KB ページ（済み）、AAB の形、個人のアカウントなら12人で14日間のクローズドテスト。Google Play の外で配る APK と行き来して更新できるようにするには、同じ鍵を Play App Signing に渡す必要があります。

店の説明には、GameMaker やアイワナの名前と絵を、公式のもののように使わないこと。
