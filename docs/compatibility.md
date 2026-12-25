# 動くことを確かめたゲーム

ここにないゲームも、同じ道具で作られたものなら、たいてい動くはずです。作った道具はアプリが見分けて、遊べないものは一覧に灰色で出します。「どこまで」に書いてあるところより先は確かめていません。

おかしなところを見つけたら、[README](../README.ja.md) の「バグを見つけたら」のやり方で教えてください。ゲームの作者には問い合わせないでください。

| ゲーム | 作った道具 | どこまで | 注意 |
|---|---|---|---|
| i wanna sheep 100 final | GameMaker 8 | タイトル、ファイル選択、難易度選択、ステージ。Windows のセーブも読める | |
| I Wanna Kill the Kamilia 3 v2.02 | GameMaker 8 | タイトル、オープニング、ステージ2のパスワード | |
| I Wanna See The Moon ver1.2 | GameMaker 8 | 看板やアイテムのメッセージ、ポーズ | |
| i wanna be the rukimin ver7c | GameMaker 8 | タイトル、ステージ、Suzuko 戦、キーコンフィグ | 効果音の音量は、ゲームのオプションで上げられる |
| I wanna be the scare ver4.0 | GameMaker 8 | タイトル | |
| I Wanna Kill The Guy v.052 | GameMaker 8 | CHAPTER I、Exor 戦 | MIDI の曲は、Android のシンセで鳴らす（Windows とは音色が違う） |
| IWTTT2 1.0.1 | GameMaker 8 | タイトル、ステージ | |
| I wanna Classic Ver.1.00 | GameMaker 8 | Esc で中身のゲームが起動するところまで | オンラインスコア版は試していない |
| I Wanna Go The Parallel World | GameMaker 8 | ブロックをドラッグで運ぶところ | |
| For my Valentine 1.1 | GameMaker 8 | タイトル | |
| I Wanna Be The Guy: Remastered 1.5.3 | GameMaker 8.2 | 27か所の部屋 | アプリの言語が日本語なら、日本語で動く |
| I Wanna Be The Brothers | GameMaker 8.2 | 37部屋、エンディングの絵 | |
| Weirdle 4 v1.0 | GameMaker 8.2 | 14部屋 | |
| I Wanna Escape The Poolrooms v1.2.1 | GameMaker 8.2 | 23部屋、エンディングの絵 | |
| WannaFest 22 v1.2.7 | GameMaker 8.2 | 104部屋（玉を転がす26ステージも） | 玉の動きは、本物と少しずれる場面があるかもしれない |
| Delicious Level Design Contest 1.1.2 | GameMaker 8.2 | ハブ、35ステージ、最終ボス、エンディング | 3Dのハブの画質は「Fast」で。「Fancy」では遅い |
| I Wanna Escape Heavenly Host | GameMaker: Studio 1.4 | 52部屋、ステージ1、セーブ | |
| Crimson Needle 3 | GameMaker: Studio 1.4 | 223部屋、難易度の選択、最初のステージ | |
| I Wanna Escape The Manor v1.11 | GameMaker: Studio 1.4 | オープニング、ハブ、ステージ1つ | |
| I wanna Walk Out In The Morning Dew ver1.3 | GameMaker: Studio 1.4 | タイトル、セーブの選択、難易度の選択 | メモリを約1.1GB使う |
| I Wanna Vibe With The Gods | GameMaker: Studio 1.4 | タイトル、最初の部屋 | |
| I Wanna Pamper that Amber Glamour | GameMaker: Studio 1.4 | 35部屋、ステージの移動 | |
| I Wanna Traverse The Harvest | GameMaker: Studio 1.4 | 56部屋、最後のボス、エンディング | |
| Soulless | GameMaker: Studio 1.4（YYC） | 設定、弾幕、Game Over、セーブの続き | メモリを約350MB使う |

「部屋」は、テストのために、その部屋を直接開いて絵とエラーを確かめたという意味です。最初から最後まで通して遊んだわけではありません。

## 遊べないもの

- GameMaker Studio 2 以降で作られたゲーム（i wanna goodbye wonder など）
- GameMaker 以外で作られたゲーム（I Wanna Be The Co-op は Construct 2）
- 古い GameMaker: Studio（データの版が14以下）のゲーム
- ネットワークを使う機能（アプリはインターネットにつながらない。ゲームは「つながっていないPC」で動くときと同じになる）
- ゲームが自分でゲームパッドを読む機能（ゲームからは、いつもつながっていないように見える。コントローラーは、アプリがキーボードのキーに変えるので、どのゲームでも使える）

確かめたスマホは Pixel 7（Android 17）です。ほかの機種の結果も、issue で教えてもらえると助かります。
