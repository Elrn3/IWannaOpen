# YYC のゲーム（GameMaker: Studio 1.x）

YYC（YoYo Compiler）で作られたゲーム（Soulless など）は、コードがバイトコードではなく、Windows 用の機械語（32ビットの x86）になって exe に入っています。読めるコードがないので、[GameMaker: Studio 1.4 のランナー](gamemaker-studio.md)では動かせません。そこで、**ゲームの本物の exe を、自作の小さなPC役の中で動かします**。GameMaker の実行部分（ランタイム）も exe に入っている本物なので、動きも本物のままです。PC役は、x86 の命令を順に実行するインタープリタと、Windows の代わりでできています。機械語をその場で作ること（JIT）はしていません。ほかのエミュレータや Wine のコードも使っていません（使っているクレートは encoding_rs だけ）。ほかのやり方と比べた結果は [yyc-notes.md](yyc-notes.md) にあります。

作ったもの（2026-12-23〜25）：

- `OpenGMK/minipc/`：PC役のクレート。窓、OpenGL、スピーカーのことは知らず、外とは `windows/host.rs`（時計、入力、音、ダイアログ）と `graphics.rs`（絵）だけでつながる
  - `cpu/`：命令を実行する。`fast.rs` は、コードを短い記録の並びに直してから動かす（同じ場所を通るたびに機械語を読み直さずにすむ）。`slow.rs` は1命令ずつ動かし、あまり使わない命令と、答え合わせに使う。小数の計算は、x87（80ビット。`float80.rs`）と SSE・SSE2
  - `windows/`：Windows の代わり。exe と、ゲームのフォルダのDLLが呼ぶ関数（COM のメソッドも入れて約1000個）。スレッド、例外、ファイル、窓とダイアログ、Direct3D 9、D3DX、DirectSound など。ネットワークは、つながっていないPCと同じ答えを返す。.NET のDLL（Soulless の `MoveFileToDirectory.dll`）は動かさず、0を返す
  - PCの時計は、命令の数で進む（1命令2ナノ秒）。動かすたびに変わりうる答えは、全部 `Host` を通る。だから、答えが同じなら、どの機種でも最後の命令まで同じ動きをする
  - シェーダー：Windows では、HLSL を Direct3D のコンパイラ（別のDLL）に渡す。ゲームのデータには元の GLSL ES も入っているので、それを使う（`windows/shaders.rs`）
- `gm8emulator/src/pc.rs` と `pc/`：PC役を、このプレイヤーの窓、OpenGL、スピーカー、入力、バグレポートにつなぐ
  - `pc/graphics.rs`、`pc/programs.rs`：Direct3D 9 の描画を OpenGL で描く。ピクセルの真ん中の位置と、図形の端がちょうどそこを通るときの塗り方（左と上の端だけ塗る）を、Direct3D に合わせる
  - `pc/sound.rs`：ゲームが混ぜ終えた音をスピーカーに流す。40〜100ミリ秒ためておき、時計のずれは、速さを最大0.3%変えて合わせる
  - `pc/hints.rs`：1コマの仕事にかかった時間を Android に伝えて、CPU の速さが下がりすぎないようにする（Android 13 から）
- ゲームが読み書きできるのは、ゲームのフォルダと、セーブ用のフォルダだけ。セーブは、ゲームのフォルダの中の `AppData\Local\ゲームの名前\` に書く（Windows の `%LOCALAPPDATA%` の代わり）

確かめたこと（2026-12-24〜25）：

- [本物の GameMaker: Studio と比べるテスト](gamemaker-studio.md)を、本物のランナーの exe をPC役で動かして行うと、記録の6972行すべてが本物の Windows と同じ。絵30枚で違うのは30ピクセルだけ（グラフィックボードの計算の差）
- CPU の命令は、でたらめに作った命令の列を、PCの本物の CPU で動かした結果と比べる（`minipc/tests/`）
- Soulless：PC とスマホ（Pixel 7）で、起動、設定、弾幕、Game Over、全画面、終了、起動し直してセーブの続き、を確かめた。スマホでは、画面の拡大、ホームに出て戻る、メニューからの終了、バグレポートも。タッチの位置とダイアログは、自作のテスト用のゲームで
- スマホで遊んだ記録をPCで再生すると、最後の命令まで同じ動きをする（1078フレームと1568フレームの記録で、21か所と31か所の確認がすべて同じ。1つ目は途中でホームに出たもの）。絵の違いは、GPU の丸めの1段階だけ
- もう1本の YYC のゲーム（データの版16）も、スマホで実際に遊んで、動くことを確かめた（2026-12-25）
- 速さ（Pixel 7、Soulless の弾幕）：絵と音を入れて、ゲームの決めた毎秒50コマのまま。時間の4〜5割が余る。3分続けると、600コマのうち7コマが10ミリ秒あまり遅れるところがあった（ゲーム自身が重いところ）。長く遊んでスマホが熱くなったときは確かめていない
- バイトコードの GMS 1.4 のゲーム（Heavenly Host、Amber Glamour、Crimson Needle 3、Harvest）の本物の exe も、PC役で動く（`GM8DEV_PC=1`）。Heavenly Host と Amber Glamour は、このプレイヤーのランナーと絵54枚が1ピクセルも違わなかった。ふだんは、軽いランナーのほうで動かす

まだできないこと、確かめていないこと：

- YYC のゲームで試したのは2本だけ（Soulless は、最後まで遊んではいない）。同じ種類（GMS 1.x、32ビット）のほかのゲームも動くはずだが、試していない
- ゲームパッドは、つながっていないことになる
- ゲームが自分で書いた HLSL のシェーダーは、ゲームのフォルダに `D3DCompiler_43.dll` があるときだけ使える（そういうゲームが手元になく、試していない）
- 64ビットのゲームと、Direct3D 11 を使うゲーム（GameMaker Studio 2 以降）は動かない
- Windows で遊んだセーブを `AppData\Local\ゲームの名前\` に写せば続きから遊べるはずだが、試していない

PCで試すには（ほかのゲームと同じ `run-test.ps1`。`-Keys` の番号は 16=Shift、37=←）：

```powershell
.\scripts\run-test.ps1 -GameExe '.\testgames\Soulless\Soulless.exe' -Name soulless -Shots 300,700 -Exit 800 -Keys '150:+16,152:-16,300:+16,302:-16,450:+37,462:-37' -DummyDlls -DummyAudio
```

窓も音もなしで、PC役だけを動かす道具もあります（使える設定は `minipc/examples/run.rs` の初めに書いてある。セーブは、設定しなければ exe の隣の `saves` に書く）。2つ目は、PC役のテストです。

```powershell
cargo run --release -p minipc --example run --manifest-path .\OpenGMK\Cargo.toml -- .\testgames\Soulless\Soulless.exe 600
cargo test --release -p minipc --manifest-path .\OpenGMK\Cargo.toml
```

