# GameMaker 8.2 のゲーム

GameMaker 8.2 は、GameMaker 8.1 に有志がパッチと拡張機能を加えたもの（[GM82Project](https://github.com/GM82Project)）で、新しいアイワナによく使われています。拡張機能の半分はGMLで、作ったときの版がゲームのexeに入っているので、そのまま動きます。もう半分はDLLで、元の実行プログラムのメモリを書き換えたり、Direct3D を直接使ったりするため、Windows版のこのプレイヤーでも動かせません。そこで、全部のDLLの代わりをRustで書きました（Windows版でもいつもこちらを使う）。

| ゲームが使うもの | 代わり | もとにしたもの |
|---|---|---|
| gm82core（計算、文字列、タイマー、ウィンドウなど） | `gm82/core.rs` | 公式のソース（zlib 風のライセンス） |
| gm82dx8、gm82dx9（Direct3D の設定、シェーダー、頂点バッファ、サーフェスの中身） | `gm82/dx.rs`、`render/direct3d.rs`、`render/opengl/direct3d.rs` | 公式のソース（同じ） |
| Direct3D 9 のシェーダー（機械語になってゲームに入っている） | `render/d3d9_shader.rs` がGLSLに直す。共通の関数は `render/glsl/direct3d*.glsl` | Microsoft の公開資料、gm8runner（MIT） |
| gm82buf、gm82net（バイト単位のデータ、チェックサム、通信） | `gm82/buffers.rs`、`gm82/net.rs` | gm8runner（MIT） |
| gm82gltf（3Dの場面。`.glb`） | `gm82/gltf.rs` | glTF 2.0 の仕様、gm8runner（MIT） |
| gm82snd（音。FMOD） | GMFMODSimple と同じ `game/audio/gmfmod.rs`（[gmfmod-notes.md](gmfmod-notes.md)） | 公開されている説明 |
| gm82joy、gm82drag、gm82live、gm82alpha（ジョイスティックなど、スマホにないもの） | `gm82/windows.rs` が「ない」と答える | 公式のソース（gm82joy）、gm8runner（gm82drag） |
| ExtremePhysics（物理演算。WannaFest 22） | `gm82/physics.rs`、`gm82/physics/` | 公開されている説明書と、ゲームの動画の測定。元のコードは使っていない（LGPL なので組み合わせられない） |
| N_Menu、Windows_Dialogs（メニューバー、Windowsのダイアログ） | `gm82/menus.rs`、`gm82/dialogs.rs`。ファイルや色を選ぶ画面は、選ばずに閉じたことにする | 使い方だけ。元のコードは使っていない |

コードをもとにしたものは、ライセンスを確かめて [licences.md](licences.md) に書いてあります（GPL-2.0 と組み合わせられないもの、ライセンスの書かれていないもののコードは使っていない）。

ほかにしたこと：

- 見分け方（`gm8exe/src/reader.rs` の `made_with_gm82`）：8.2 の拡張機能がある、データの最後に 8.2 のイベントの一覧がある、exeの実行部分が 8.1 より小さい、のどれか。ログには `Made with GameMaker 8.2: true` と出る（`-v`）
- 8.1 との違い：大きさが0のインスタンスは当たらない、速さが0以下の部屋は1として動く（8.1 は30）。8.1 以前のゲームは前と同じに動く
- GM8全体の直し：スクリプトの引数（argument0 など）は、GM8と同じくゲーム全体で1組にした（スクリプトが起こしたイベントのコードからも読める）
- `/*/` は、それだけで終わるコメントとして読む（`gml-parser/src/lexer.rs`）。Delicious Level Design Contest の最終ボスは、34個のミニゲームの一覧が `/*/` の行で挟んである。前の読み方だと一覧が丸ごとコメントになり、ミニゲームが1つも出なかった。元のゲームの動画でもミニゲームが出ているので、この読み方で合っている
- 足りなかったGM8の関数を約190個（ファイル、画像、3Dのモデル、サーフェス、パーティクル、経路探し、ゲームの説明画面など）
- 曲：MOD と XM（`dll_audio/tracker.rs`。S3M と IT はまだ）。FMOD のエフェクト（`game/audio/effects.rs`）
- 通信：アプリはネットにつながないので、ゲームには「ネットにつながっていないPC」と同じ返事をする（更新の確認やオンライン対戦は動かない）

元のゲームの動画と見比べたところ（2026-12-23、PC）：GameMaker 8.2 の6本と、いっしょに入れた I Wanna Traverse The Harvest で、同じ場面の見た目が同じだった。Delicious Level Design Contest は最終ボスからエンディングまで、WannaFest 22 は全部のステージの部屋とボス、The Brothers と Poolrooms はエンディングも、Harvest は最後のボス（3つの形）とエンディングも見比べた。でたらめにキーを押し続けるテスト（1部屋400〜1500フレーム、全部で約260部屋・ステージ）でも、ゲームが止まることはなく、出たエラーは、途中の部屋にいきなり入るテストのせいだけだった

本物と同じとは言い切れないところ：

- ExtremePhysics：説明書に計算のしかたが全部は書かれていない。跳ね返りと摩擦の決め方は、WannaFest 22 のステージ1-1の動画（初めの3秒あまり。画面に出る速さの数字176個）から探した。動画では押しているキーが見えないので、全部の数字に合う押し方があることを確かめた。ほかは似た動きをするが、少しずつずれる場面があるかもしれない
- FMOD のエフェクトの音色、曲（MOD・XM）の細かいところ
- 3Dやシェーダーの絵は、GPUの計算の違いで、色が1〜2段階違うことがある

速さ（Pixel 7）：ゲームの設定どおりの速さで動く。例外は Delicious Level Design Contest の3Dのハブで、ゲームの設定「Hub Graphics Quality」が「Fancy」のとき（1600×1216の面を1フレームに約35回描く）。遅いのが続くと、ゲームが自分で「Fast」に切り替え、そちらなら設定どおりの毎秒50コマになる。

