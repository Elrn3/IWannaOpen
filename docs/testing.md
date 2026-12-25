# テストのしかた

先に [building.md](building.md) のとおりに Windows 版をビルドしておきます。テストに使うゲームは、各自が持っているものを `testgames\` に置きます。ゲームとその画面・音・書き出したデータは作者のものなので、リポジトリに入れたり、公開したりしないでください。

## 自動のテスト

```powershell
.\scripts\test-java.ps1
```

```powershell
cargo test --release -p gm8emulator --lib --manifest-path .\OpenGMK\Cargo.toml
```

```powershell
cargo test --release -p minipc -p gmsdata -p gm8exe --manifest-path .\OpenGMK\Cargo.toml
```

```powershell
cargo test --release -p iwannaopen-archive --manifest-path .\android\native\Cargo.toml
```

1つ目はアプリの、画面を使わない部分（セーブの見分け方、公開用のバグレポート、コントローラーの割り当てなど）と、全部の言語の文（足りない文、名前や数の入る場所、文の中のボタンの名前など）、2つ目はゲームを動かすところ、3つ目は YYC 用のPC役、GameMaker: Studio のデータ、GM8 の exe の読み取り、4つ目は圧縮ファイルの取り出しです。GameMaker: Studio のゲームの動きを本物と比べるテストは [gamemaker-studio.md](gamemaker-studio.md) に書いてあります。

## ゲームを自動で動かす

`run-test.ps1` は、決まったフレームで画面を保存しながらゲームを動かし、画面とログを `results\名前\` に置きます。`-DummyDlls` を付けると、Androidと同じ条件（WindowsのDLLを一切動かさない）で動きます。

```powershell
.\scripts\run-test.ps1 -GameExe '.\testgames\sheep100\i wanna sheep 100 final.exe' -Name sheep_android_sim -Shots 500,800 -Exit 800 -Keys '450:+16,453:-16,550:+16,553:-16' -DummyDlls
```

`-Keys` は「フレーム番号:+キーコード（押す）／-キーコード（離す）」の並びです。主なキーコードは、16=Shift、13=Enter、90=Z、37=←、39=→、82=R、83=S です。
マウスは「フレーム番号:@X;Y」（ウィンドウの中の位置に動かす）と「フレーム番号:+M1／-M1」（左ボタンを押す／離す。M2は右、M3は中）で操作できます。

```powershell
.\scripts\run-test.ps1 -GameExe '.\testgames\kamilia3\I Wanna Kill the Kamilia 3 v2.02.exe' -Name k3_mouse -Shots 900,1100 -Exit 1100 -Keys '840:+13,843:-13,960:@160;94,962:+M1,965:-M1' -DummyDlls
```

音まわりを試すときのスイッチ：

- `-Emulate`：supersound.dll・GMFMODSimple.dll などを、本物のDLLではなく作り直したほうで動かす（`-DummyDlls` でも作り直したほうが使われる）
- `-LogAudio`：音楽用DLLの呼び出しも記録する（ふだんは数が多いので記録しない）
- `-AudioDump`：音を鳴らさずに、出力を `results\名前\audio.f32`（32ビット浮動小数、ステレオ）に書き出す。周波数はログの `audio dump:` の行に出る。`-RealTime` と一緒に使う

```powershell
.\scripts\run-test.ps1 -GameExe '.\testgames\sheep100\i wanna sheep 100 final.exe' -Name ss_emul_title -Shots 100,300,600 -Exit 600 -RealTime -Emulate -LogAudio -AudioDump
```

## ゲームの一部分だけを試す

`run-test.ps1` を呼ぶ前に設定する環境変数です。

- `GM8DEV_GOTO`：「フレーム番号:部屋」で、その部屋（名前か番号）に移動する。例：`$env:GM8DEV_GOTO = "5:room148"`。`,` で区切って続けて移動もできる（前の部屋で作られるものを持って次の部屋に入るとき）。`GM8DEV_GOTO_DROP` にオブジェクトの名前（主人公など）を書くと、そのインスタンスは連れていかない（移動先の部屋が自分で作るようにする）
- `GM8DEV_RUN`：「フレーム番号:GML」で、そのフレームにGMLを1行動かす（1行に1つずつ、何行でも書ける）。ゲーム自身のやり方でステージを始めるときなど。GameMaker: Studio のゲームでは、GMLの代わりに `set global.名前=数` か `set オブジェクトの番号.名前=数` で、ゲームの変数を書き換えられる
- `GM8DEV_PC=1`：GameMaker: Studio のゲームを、バイトコードがあっても、本物の exe を動かすPC役（[yyc.md](yyc.md)）で動かす。本物のランナーと、このプレイヤーのランナーの答え合わせに使える。GM8DEV_GOTO と GM8DEV_RUN は効かない
- `GM8DEV_AS_ANDROID=1`：Windowsでも、スマホと同じ答え（OSの種類、AppData などのフォルダの名前、画面の大きさなど）をゲームに返す。スマホのバグレポートを再生するときは、付けなくてもそうなる
- `GM8DEV_DROP_EVENT`：動かさないイベント（`オブジェクト:種類:番号`。GMLの書き出しと同じ書き方。例：主人公が死ぬ衝突イベントを止めて、ボス戦を最後まで見る）。GM8のゲームだけ
- `GM8DEV_DRAW_ORDER`：書いたフレームで、インスタンスを描く順（奥から）に並べて出す。何かが隠れている原因を調べるため
- `GM8DEV_REPORT`：書いたフレームで、バグレポートを `GM8DEV_REPORT_DIR` のフォルダに保存する。`GM8DEV_REPLAY` にレポートのフォルダを書くと、それを再生する（ふつうは下の `replay-report.ps1` を使う）
- `GM8DEV_WAIT_KEYS`：keyboard_wait（キーが押されるまで待つ関数）に、1回ごとに順に答えるキーコード。待っているあいだは `-Keys` の入力が届かないため。例：`$env:GM8DEV_WAIT_KEYS = "65,66,67"`
- `GM8DEV_REGISTRY`：registry_* 関数の値を保存するファイル（設定しなければ、ゲームが終わると消える）
- `GM8DEV_TRACE`：呼び出しを記録するGMLの関数の名前（`,` 区切り）
- `GM8DEV_ANSWERS`：ポップアップ（show_message、get_string など）への答えを、出た順に `|` 区切りで。ボタンの番号（1が最初のボタン。show_question は1が「はい」、2が「いいえ」。0はボタンを押さずに閉じる）か、get_string と get_integer なら入力する文字。答えが残っていなければ、最初のボタンを押したことにする（入力欄は最初の文字のまま）。例：`$env:GM8DEV_ANSWERS = "1234|2"`
- `GM8DEV_DUMP_GML`：ゲームのGMLをすべて書き出すファイル。原因を調べるためだけに使い、作者の作品なので共有しない
- スマホ（開発用の `io.github.elrn3.iwannaopen.dev` だけ）では、`/sdcard/Android/data/io.github.elrn3.iwannaopen.dev/files/devtest.env` に `GM8DEV_名前=値` を1行ずつ書いておくと、ゲームを起動するたびに同じ設定が使われる（部屋の移動には `GM8DEV_DUMMY_DLLS=1` も要る）。値の中の `\n` は改行になる（`GM8DEV_RUN` を何行も書くとき）。全部のゲームに効くので、確かめたらすぐ消す。`GM8DEV_NO_LIMIT=1` で、できるだけ速く動かす
- `-Keys` には「フレーム番号:close」（ウィンドウを閉じる）と「フレーム番号:quit」（Androidの「ゲームを終了」と同じく、Escを押してから閉じる）も書ける

ゲームがファイルを書き換える場合（I wanna Classic、rukimin のキーコンフィグなど）は、ゲームのフォルダをコピーしてから試します。

## バグレポートをPCで再生する

アプリで書き出したZIP（公開用でも、くわしい版でも）か、レポートのフォルダを渡します。`-Game` には同じゲームのフォルダを書きます。

```powershell
.\scripts\replay-report.ps1 -Report "D:\2026-12-23 01.10.00 rukimin.zip" -Game .\testgames\i_wanna_be_the_rukimin_ver7c -Shots 1000,1050
```

- ゲームのフォルダは写して使い、レポートに入っている、起動したときのセーブに戻してから、プレイヤーと同じ操作を同じ時計と乱数で動かす。最後に、レポートと同じ動きをしたか（`0 of 47 checks differ` なら同じ）と、保存したときの状態の違いを出す。結果は `results\replay_report\`（`-Name` で変えられる）
- `-Shots` で好きなフレームの画面を保存できる。`-RealTime` を付けると、音も出してふつうの速さで見られる
- ゲームが止まったときのレポートなら、止まったフレームまで進み、何で止まったかを、レポートのときと今の両方出す（PCでも同じところで止まれば、原因を調べられる）
- スマホにあるレポートは `adb pull /sdcard/Android/data/io.github.elrn3.iwannaopen.dev/files/reports` でも写せる
- YYC のゲームのレポートも、同じように再生できる（スマホで保存したものをPCで再生して、最後の命令まで同じになる）
- 再生できないもの：ファイルの場所を変数に入れるゲームでは、その変数だけ違う値になる。draw_getpixel の色で動きが変わるゲームは、GPUで変わりうる。ゲームのファイルが違うと、そこから先は別の動きになる（スクリプトが、違うファイルを教える）
- 公開用のレポートには、画面、音、変数が入っていない。操作とセーブはあるので、同じゲームがあれば同じように再生できる（最後の状態の比較だけは、くわしい版が要る）
- くわしい版には、ゲームの画面、音、変数が入っている。作者の作品の一部なので、公開しない

## 実際のファイルを使う単体テスト

音のDLLの作り直し（supersound.dll・GMFMODSimple.dll と、共通の復号）。`GM8_TEST_OGG` にOGGのあるフォルダ、`GM8_TEST_MP3` にMP3のファイルを指定すると、実際の曲でも確かめます（指定しなければ飛ばす）。

```powershell
$env:GM8_TEST_OGG = "$PWD\testgames\sheep100\Data\Music"
cargo test --release -p gm8emulator --lib audio --manifest-path .\OpenGMK\Cargo.toml
```

圧縮WAV（ADPCM、GSM 6.10）の復号。`GM8_TEST_WAVS` に圧縮WAVのファイルを `;` 区切りで指定すると、それぞれの隣に置いた「ファイル名＋`.ref.raw`」（別の復号器の出力。16ビットのリトルエンディアン）とサンプルが1つも違わないことも確かめます。たとえば ffmpeg でテスト用のGSMのWAVを作って試すには：

```powershell
ffmpeg -f lavfi -i "aevalsrc='0.6*sin(2*PI*(150+400*t)*t)':s=8000:d=4" -c:a libgsm_ms gsm_test.wav
ffmpeg -c:a gsm_ms -i gsm_test.wav -f s16le gsm_test.wav.ref.raw
$env:GM8_TEST_WAVS = "$PWD\gsm_test.wav"
cargo test --release -p gm8emulator --lib --manifest-path .\OpenGMK\Cargo.toml -- adpcm gsm610 --nocapture
```

（ADPCMは `-c:a adpcm_ms` や `-c:a adpcm_ima_wav` で作れます。`GM8_TEST_WAVS` を設定しなければ、その確認は飛ばします。）

（クレート全体の `cargo test` では、`math` と `gml::value` のテストが7つ「ignored」と出ます。もとの OpenGMK が x87 の80ビットの計算をやめたときから通らなくなっていたテストで、このプロジェクトの変更とは関係ありません。）

ゲーム一覧用の判定（`inspect_exe`）。`GM8_TEST_GAMES` にゲームのexe、`GM8_TEST_NOT_GAMES` にゲームでないexe（32ビットのWindowsのexeなど）を `;` 区切りで指定すると、判定が `from_exe` と一致すること、ゲームにはアイコンがあること、データを書き換えないことを確かめます。

```powershell
$env:GM8_TEST_GAMES = "$PWD\testgames\sheep100\i wanna sheep 100 final.exe;$PWD\testgames\kamilia3\I Wanna Kill the Kamilia 3 v2.02.exe"
$env:GM8_TEST_NOT_GAMES = "C:\Windows\SysWOW64\notepad.exe;C:\Windows\SysWOW64\shell32.dll;C:\Windows\System32\notepad.exe"
cargo test --release -p gm8exe --lib --manifest-path .\OpenGMK\Cargo.toml -- --nocapture
```

## エミュレータで試す

`gm8test` は、Android Studio などで作った仮想デバイスの名前です（Android 16 の x86_64、`-gpu host` で確かめています）。

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe" -avd gm8test
```

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb install -r .\android\build\IWannaOpen-debug.apk
```

ゲームをPCから直接コピーするときは、先にアプリを一度起動して `games` フォルダを作らせてから、次の2行を実行します（`games` がないままコピーすると、`sheep100` の中身が `games` に直接入ってしまい、ゲームとして見つかりません）。

```powershell
& $adb push .\testgames\sheep100 /sdcard/Android/data/io.github.elrn3.iwannaopen.dev/files/games/
& $adb shell chmod -R a+rwX /sdcard/Android/data/io.github.elrn3.iwannaopen.dev/files/games/sheep100
```

2行目は、adbでコピーしたファイルをアプリが読み書きできるようにするためです（実機のPixel 7では必要でした。これがないと、一覧に「exeファイルが入っていません」と出ます）。
アプリの「ゲームを読み込む（ZIP・7z・RAR）」から入れる場合は、どちらも気にしなくて大丈夫です。ログは `adb logcat -s IWannaOpen` で見られます。
エミュレータとスマホを両方つないでいるときは、`& $adb -s 機器名 ...` のように機器を指定します（機器名は `& $adb devices` で確認できます）。

### コントローラー

コントローラーがなくても、エミュレータに偽物をつないで試せます。初めの設定では、HORI のスイッチ用のもの（Bluetooth）に見えます。

```powershell
.\scripts\pretend-controller.ps1 -Steps '3000:+304,3100:-304,4000:x1,4500:x0,5000:hx-1,5300:hx0'
```

- `-Steps` は「つないでからのミリ秒:すること」の並びです。`+304`／`-304` はボタンを押す／離す（304〜319。スイッチ用なら順に B、A、Y、X、L、R、ZL、ZR、−、＋、左右のスティックを押す、HOME、キャプチャー）、`x`・`y` は左スティック（-1〜1）、`hx`・`hy` は十字キー（-1、0、1）。最後のことをすると外れるので、つないだままにするには `60000:x0` のように書く
- `-Name`、`-Vendor`、`-Product`、`-Cable` で、ほかのコントローラーに見せかけられる（HORI の USB のものなら `-Name 'HORIPAD S' -Product 0x00c1 -Cable`）
- Bluetooth の遅れ（`PadLink`）は、本物でしか試せない。スマホで `adb shell getevent -lt` を動かすと、コントローラーから信号が届いた時刻がわかる。問い合わせのあいだにどれだけ休んだかは、触っていないときのスティックの小さな揺れでもわかる

## 自分のスマホに入れる

1. スマホの「設定 → デバイス情報」で「ビルド番号」を7回タップして開発者向けオプションを出す
2. 「開発者向けオプション」で「USBデバッグ」をオンにし、USBでPCとつなぐ（スマホに出る確認で「許可」）
3. `adb install -r .\android\build\IWannaOpen-debug.apk`

USBケーブルを使わない場合は「ワイヤレスデバッグ」をオンにし、「ペア設定コードによるデバイスのペア設定」に出るアドレスとコードで `adb pair アドレス:ポート`、続けて `adb connect アドレス:ポート` をしてからインストールします。

