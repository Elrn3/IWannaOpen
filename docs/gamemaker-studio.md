# GameMaker: Studio 1.4 のゲーム

GameMaker: Studio 1.4 のゲーム（I Wanna Escape Heavenly Host、Crimson Needle 3 など）は、GM8とはデータの形もコードの動かし方も違うので、OpenGMKだけでは開けません。GameMaker: Studio のゲームを動かす既存のプログラムは、どれもGPL-2.0と組み合わせられない（Butterscotch は AGPL-3.0、UndertaleModTool と libgm は GPL-3.0、YoYo Games の HTML5 版の実行部分は Apache-2.0）ので、OpenGMKの上に作っています。これらのコードは使わず、データの形を調べて、実際のゲームのファイルで確かめながら書いています。

できていること（2026-12-19）：

- `OpenGMK/gmsdata/`：ゲームのデータ（`data.win`。exeの中に入っていることもある）を読むクレート。スプライト、テクスチャ、背景、フォント、音、パス、スクリプト、タイムライン、オブジェクト（イベントとアクション）、部屋、コード（バイトコード）、変数、関数、文字列を読む。コードの中の変数と関数への参照（データの中では、使っている場所どうしが鎖のようにつながっている）は、番号に直しておく。バイトコードの版15と16に対応。YYC（コードを機械語にしてexeに入れたもの）のゲームは、コードなしで読む（動かし方は [yyc.md](yyc.md)）。exeの中のデータを探すのに memchr（Unlicense OR MIT。serde_json が使っていて、もともとビルドに入っていた）を使う。GM8のゲームでも探すことになるが、61MBのexeで3ミリ秒
- `gm8emulator/src/gms.rs`：読んだデータを、GM8のゲームと同じ形のアセットに直して、OpenGMKにそのまま渡す。スプライト・背景・フォントの絵は、テクスチャページ（PNG）から切り出す（メモリを抑えるため、1ページずつ）。当たり判定は、「正確」のスプライトはデータに入っているマスク、それ以外は四角形。部屋（背景、ビュー、インスタンス、タイル）、オブジェクトの設定、パスはそのまま移す。ゲームを起動したあと（`attach`）、オブジェクトのイベント、スクリプト、部屋とインスタンスの作成時コードを、「このバイトコードを動かす」という命令1つにしてOpenGMKに入れる。イベントを動かす順番、`with`、`instance_create` などは、OpenGMKの仕組みがそのまま受け持つ
- `gms/vm.rs`：バイトコードを動かす部分。値は数・文字列・配列・undefined。変数は、インスタンスの変数（インスタンスに持たせる）、グローバル、ローカル。呼ばれた関数は、スクリプト、`kernel.rs` の関数、OpenGMKにある同じ名前のGM8の関数の順に探す（GameMaker: Studio の関数の多くはGM8と同じ。「colour」の綴りは「color」に読みかえる）。x、room、view_xview などの組み込み変数もOpenGMKのものを使う
- `gms/kernel.rs`：GameMaker: Studio で増えた・変わった関数。配列（array_length_1d など）、is_undefined など、キーがないと undefined を返す ds_map_find_value、asset_get_index、GUIの大きさ（display_set_gui_size など）、json_encode と json_decode、base64、md5_string_unicode、ds_map_secure_save と ds_map_secure_load（GameMaker: Studio と違って暗号にせず、このプレイヤーだけが読み戻せる形で書く）、音、サーフェスとシェーダー。ファイルを書くときは、GameMaker: Studio と同じく、ないフォルダを作る。ゲームパッドの関数は、いまは何もしない。2026-12-19 に、Escape The Manor、Morning Dew、Vibe With The Gods が使うものを足した：array_create と array_copy（配列は値として渡され、書き込むときに初めて写す。array_copy は渡された配列そのものに書く）、ds_map_set と、同じキーがあれば足さずに false を返す ds_map_add、angle_difference、point_in_rectangle、point_in_circle、rectangle_in_rectangle、int64、度で計算する三角関数（dsin、darctan2 など）、tile_get_count と tile_get_id(s)、draw_set_colour_write_enable、マウス（device_mouse_*、window_view_mouse_get_x/y、display_mouse_get_x/y）、audio_group_set_gain、引数のある instance_destroy(id)（後の GameMaker: Studio 1.4 で増えた。`with (id) instance_destroy()` と同じ）、定数の undefined
- `gms/audio.rs`：音（audio_play_sound など）。データに入っている音と、ゲームの隣のファイルの音（ストリーム。Heavenly Host の `Music\*.ogg` など）を、OpenGMKのDLLの音と同じミキサーとデコーダー（wav、ogg、mp3）で鳴らす。音量のフェード（フレームごとに進める）、一時停止、ピッチ、再生位置。audio_play_sound が返す番号（100000から）でも、音そのものの番号でも操作できる。データの中の音は、WAVのままのもの（フラグ0x65）も、Oggに圧縮したもの（0x66）も鳴らす。既定以外のオーディオグループの音は、ゲームの隣の `audiogroupN.dat`（中は data.win と同じ形で、音の部分だけ）から、初めて使うときに読み込む。audio_group_set_gain でグループごとの音量を変えられる（Escape The Manor は、曲・効果音・カモメの音をグループに分けて、設定の音量をそれぞれにかける）
- application_surface（`gms/kernel.rs` と `game/draw.rs`）：GameMaker: Studio と同じく、部屋を窓と同じ大きさのサーフェスに描いてから窓に載せる。ゲームが application_surface_draw_enable(false) にしたときは載せず、ゲームが自分で描く。surface_set_target と surface_reset_target は重ねられ、戻すと、その場面で描いていたところ（部屋を描いている間は application_surface とビュー、Draw GUI では窓とGUIの座標）に戻る
- `gms/shaders.rs`：シェーダー。ゲームに入っている GLSL ES 1.00 を、OpenGMKの描画が使う GLSL 3.30（Androidでは ES 3.00）に書きかえ、行列とテクスチャ座標をOpenGMKの頂点から渡す。shader_set_uniform_f と _i（配列も）、texture_set_stage（サーフェスのテクスチャ）に対応。lowp と mediump は highp にする（Windowsと同じく全部を32ビットで計算する。スマホのGPUは mediump を16ビットで計算するので、大きなアトラスの上で1テクセルずつずらすぼかしや、時間で動く表現が崩れうる。PCのOpenGLはもともと精度の指定を無視する）。コンパイルできないシェーダーは使わずに描き、ログに出す（テストあり）
- インスタンスの作成時コードは、GameMaker: Studio と同じく、作成イベントのあとに動かす（GM8は逆。Heavenly Host では、部屋に置いたインスタンスが作成時コードで作成イベントの設定を変えている）
- 「その他」のイベント（部屋の開始など）は、描く順ではなくオブジェクトの順に動かす（`game/events.rs`）。Heavenly Host のステージ選択の廊下では、部屋をまたいで残る obj_world の部屋の開始が、主人公を作る obj_start と、主人公の速さを決める obj_speed_manager より先に動く必要がある。描く順では、部屋をまたいで残るインスタンスが（GM8と同じく）部屋のインスタンスのあとに戻されていたので最後になり、主人公が速くならなかった
- 部屋を移るとき、部屋をまたいで残るインスタンスを、部屋のインスタンスより先に戻す（`game.rs` の `load_room`。GM8はあと）。同じ深さなら先に描かれる。Morning Dew のセーブの選択は、残っているタイトルの背景と同じ深さで、背景の上に描かれる必要がある（あとに戻すと背景に隠れて見えなかった）
- 種類の違う値（数と文字列など）を比べてもエラーにしない。GameMaker: Studio 1.4 と同じく、種類の順（数 < 文字列 < 配列 < undefined）で大小を決め、等しくはない。違う配列どうしは、それ自身とだけ等しい。Escape The Manor のハブの扉は、毎フレーム `"?" < 10` を比べている
- タイムライン：データのタイムラインのモーメントを、バイトコードを動かす命令にしてOpenGMKのタイムラインに入れる。timeline_running などはOpenGMKのものがそのまま動く（Escape The Manor のオープニングの雷）
- 音量（gain）は、GameMaker: Studio 1.4 と同じく0〜1に収める（`gms/audio.rs`）。Heavenly Host はキーアイテムを取ると、曲を0.1に下げてジングルを鳴らし、そのあと曲の音量を設定の値（百分率の100）に戻す。そのまま100倍にしていたので、音が割れていた。Windowsではふつうの音量で鳴る
- `gms/formats.rs`：base64、MD5、JSON。RFCを見て書いた（テストあり：`cargo test --release -p gm8emulator --lib gms::`）
- `gms/buffer.rs`：バッファ（buffer_create、buffer_read、buffer_write など）。値をバッファのどこから書くか（作るときに渡す揃え方）は、本物でまだ確かめていない
- `game/draw.rs`：Draw GUI イベントを、部屋を描いたあと、その上にGUIの座標で描く
- `launch.rs` と `main.rs`：exeの隣に `data.win` があるか、exeの中にデータがあれば、GameMaker: Studio のゲームとして読む。GM8のゲームは今までどおり（sheep100 の画面が変わらないことを確認）
- スマホのゲーム一覧（`android/native/src/lib.rs`）：GM8のゲームでなければ、GameMaker: Studio のゲームかを調べる（`gms::support`。データの各部分の見出しだけを読むので、1ミリ秒もかからない）。バイトコードの版が15か16で、コードが入っていれば選べる。コードがない YYC は、exe が32ビットの x86 なら選べる（`pc::is_game`）。そうでないものは灰色にして、理由を出す（別の種類のCPU用の YYC、版が17以上の GameMaker Studio 2 以降、版が14以下の古い GameMaker: Studio）

本物の GameMaker: Studio と比べて合わせたこと（2026-12-19〜23）：

OpenGMK が GM8 にしているのと同じく、本物と同じに動くことを目指しています（TASにも使えるように）。そのため、テスト用のゲームを作り、本物のランナー（GameMaker: Studio 1.4.1804。ゲームのexeに入っているもの）と、このプレイヤーの両方で動かして、書き出す記録を1行ずつ、描いた絵を1ピクセルずつ比べています（やり方は下）。

- 比べているもの（9回に分けて足した。記録は6972行と、game_restart のあとの14行、絵は30枚）：イベントとインスタンスの順番、作成と削除、with、変数の値、動き（速さ・向き・重力・摩擦、move_* と跳ね返り）、アニメーション、当たり判定、衝突イベントの順番と部屋の移動、部屋の外に出たときと境界のイベント、乱数、数学関数、文字列（大文字・小文字、UTF-8）と数の文字への直し方、データ構造とその書き出しの形、JSON、キー（keyboard_key、keyboard_lastchar、左右の Shift・Ctrl）、無効化、ini とテキストファイル、部屋の移動、game_restart、深さ、bbox、絵の何枚目を描くか、アラーム、小数を渡したときの丸め方、深さをたくさん変えたときの並び方、絵・図形・文字の描き方（回転・拡大・小数の位置など約700通り）、ビュー（回転、拡大、小数の位置）、透明度（draw_set_alpha）と色の関数、色の重ね方と霧、パーティクル（使う乱数の数、位置、粒の絵）、別のスプライトのマスク（mask_index）を回転・拡大したときの当たり判定、パス、壁での跳ね返り（action_bounce）、インスタンスを追いかけるビューと動く背景、GUIの大きさ、射影を変えたサーフェス、ドラッグ＆ドロップのアクション、音の音量・高さ・停止
- 結果（2026-12-23、9回目）：記録は、6972行のうち11行が本物と違う（8回目までの3538行は、全部同じ）。11行はどれも、手元のゲームが使っていないところ：Draw GUI の中の draw_getpixel（本物は0になる。6行）、距離で濃さが変わる霧を2Dで使ったとき（`d3d_set_fog` の始まりと終わりが0と0でないとき。4行）、audio_stop_sound のすぐあとの audio_is_playing（本物は、まだ1のことがある。1行）。どれも決まりがわからないので、次のテストで調べる。絵は、同じにできないところだけが違う：スプライトの2つのテクセルのちょうど境目に当たる点、斜めの辺のちょうど上に当たるピクセル、色の1段階の丸め。ここは本物でもグラフィックボードによって変わる（比べた本物の絵は、このPCの GeForce RTX 4060 で描いたもの）。30枚のうち12枚は完全に同じ。残りの違いは、8回目までの18枚が合わせて4799ピクセル、9回目の12枚が合わせて947ピクセル（うち671ピクセルは、色が1段階違うだけ）。ただし、テストにない動きまで同じとは限らない（9回目のはじめは、それまで比べていなかったところで1700行あまりが違っていた）
- テストから外したもの：string_copy で、文字列の最後の文字が途中で切れている（"a😀" の3文字目など）と、本物は文字列の後ろのメモリまで読むので、結果が毎回変わる（6回目と7回目で違った）。まねできないので、テストに入れていない
- キーが届くフレーム：keyboard_key_press は、本物では Windows を通して（keybd_event）キーを押すので、ふつうは次のフレームに届くが、重いフレームのあとでは1フレーム遅れることがある。このプレイヤーはいつも次のフレーム。テストは、押したあと少し待って（`key_wait`）、本物でも次のフレームに届くようにして比べている
- 本物に合わせて直した主なもの：
  - インスタンスの組み込み変数（x、y、speed、image_index など）は、本物と同じく32ビットの小数で持つ（GM8は64ビット）。動き、重力、lengthdir、数学関数の計算の順番と丸めも本物に合わせた（`gms/maths.rs`）
  - 乱数：random、irandom、choose、random_set_seed などで、本物と同じ数が出る（`gms/random.rs`）
  - イベントの途中で作られたインスタンスは、そのフレームのそのイベントでは動かない。Crimson Needle 3 で、難易度を選んだ Shift の押下を、作られたばかりの主人公が拾って二段ジャンプを使ってしまっていた
  - 当たり判定（`game.rs` の `gms_*`、`gms/collision.rs`）：正確なマスクは、座標を丸めてから、回転と拡大を戻してマスクを引く。四角形どうしは、右端と下端を1ピクセル含む
  - ds_map（`gms/ds.rs`）：キーを、CRC-32 の下8ビットで256の箱に分けた順に回る（json_encode、ds_map_write、find_first/next もこの順）
  - 書き出しの形：ds_map_write と ds_list_write、json_encode（`{ "key": value }`、数は小数6桁）、ini（新しいセクションとキーは先頭に入る。`gms/ini.rs`）、file_text_write_real（Cの %g）、文字列にした数
  - game_restart で、鳴っている音をすべて止める。Crimson Needle 3 は、F2 で始め直すとタイトルの曲をもう一度鳴らすので、F2 を押すたびに曲が重なっていた
  - with の順番：インスタンスを無効にして戻したあとや、作ったばかりのときの順番（決まりは `instancelist.rs` の `GmsOrder` に書いた）
  - 描く順番（`instancelist.rs`、`instance.rs` の `gms_placed_depth`）：描く順の列に新しいインスタンスを入れる場所は、ほかのインスタンスを「列に入れたときの深さ」で数えて決める。そのあとコードで変えた深さは、次に並べ直すまで（部屋の開始と、描く前）数えない。以前は変えたあとの深さで探していて、並びが深さの順になっていない列から場所を選んでいた。Heavenly Host の r_cherry では、作成時コードが190個のインスタンスの深さを変えた直後に主人公が作られるので、入り口のドアの奥に入って隠れていた（元のゲームの動画では、ドアの手前に描かれている）。Crimson Needle 3 のセーブの選択では、トラクターが同じように隠れていた
  - 絵の位置（`render/opengl.rs` の `STUDIO_NUDGE`、`render.rs`、`game/draw.rs`）：GM8は座標を半ピクセルずらして描くが、GameMaker: Studio はずらさない。スプライト・文字・サーフェスは、回したあとの四角形の中に真ん中が入るピクセルを塗る（辺のちょうど上なら、Direct3D の決まりで右と下の辺は塗らない）。GM8と同じく、ずらしてから回していたので、Heavenly Host の暗い部分のふちに細い線が出ていた
  - 図形：draw_point、draw_line、三角形、円、矢印は、座標より1ピクセル右下に描く。draw_rectangle は、塗るときは x2+1、y2+1 まで。枠は4本の線と角の点で、ビューを拡大しても太さは1ピクセル。draw_rectangle_colour の枠と draw_healthbar の枠は、閉じた折れ線。draw_roundrect の角の丸みは、直径で最大10ピクセル
  - そのほかの描き方：透明度は8ビットに切り捨てる。ビューの位置は小数のまま使う（GM8は四捨五入）。並べて描く背景は、回したビューの全体を覆う。draw_sprite_part は、スプライトの大きさの外を切り捨てる。draw_sprite_stretched と draw_sprite_tiled は、スプライトの原点を使わない。文字は、折り返したところの空白を行の幅に入れない
  - 透明度と色（`gms/colours.rs`、`game/draw.rs`）：draw_set_alpha は、draw_sprite、draw_background、draw_surface とその _part、_stretched、_tiled にも効く（GM8では効かない）。0〜1に収めて、256段階で持つ。Draw イベントのないインスタンスも、image_alpha が1、image_blend が白、拡大なし、角度0なら、draw_set_alpha の透明度で描かれる。make_colour_rgb は3つの数をそのまま足す（256以上を渡すと隣の色にあふれる）。make_colour_hsv、merge_colour、colour_get_* の丸めも合わせた
  - 当たり判定：どちらのマスクも「正確」でなければ、重なった四角形だけで当たる。どちらかが正確なら、重なったところに、両方のマスクに入るピクセルが1つでもあれば当たる。このとき、正確でないほうのマスクは、回転・拡大したスプライトの四角形全体になる（7650通りの答えが全部同じ）
  - パーティクル（`game/particle.rs`）：幅のある値1つにつき、乱数を1つ使う。粒は、小数を切り捨てた位置に描く。色を混ぜるときと、でたらめな色の丸めも合わせた。粒の形（煙、雲、火花など14種類）の絵は、ゲームのexeに入っている本物を読んで使う（`gms/shapes.rs`。アプリには入れていない。圧縮された絵を色に直すときの丸めも、Direct3D に合わせた）
  - パス（`asset/path.rs`、`game/movement.rs`）：32ビットの小数で計算する。位置はいつもパスの始まりから決める（GM8は、逆向きのとき終わりから）。path_orientation の回る向き、端に着いたときの4つの動き、向き（direction）の丸めも合わせた。端に着いたときのイベントは、古いインスタンスから順に起きる。path_add で作ったパスは、はじめから閉じている。Crimson Needle 3 は、敵や仕掛けの32か所でパスを使う
  - インスタンスを追いかけるビュー（`game/view.rs`）：インスタンスの位置は小数を切り捨てる。枠が画面の半分以上なら、真ん中に映す。view_hspeed と view_vspeed が0なら動かない（負なら、すぐに追いつく）
  - ドラッグ＆ドロップのアクション（`gms/actions.rs`）：action_move は、印の付いた向きが出るまで乱数を引く。action_set_relative を付けたときの action_set_motion、action_set_gravity、action_set_alarm なども合わせた
  - `オブジェクト名.変数` を読むと、2体いるときは古いほうの値になる
  - angle_difference は32ビットの小数で計算する。screen_save で保存した絵は、透明なところのない絵になる
  - まだ本物で確かめていない推測：ビューの幅と高さの小数も残す。draw_background_part もスプライトと同じく切り捨てる。フォントにない文字を描いたときに進む幅。3体以上いるときの `オブジェクト名.変数`。path_end のイベントの順番（オブジェクトや深さが違うとき）。effect_create_* が使う乱数。マイナスの位置にあるパーティクル
  - 衝突イベント（`game.rs` と `game/events.rs`）：本物は、衝突の相手のオブジェクトごとに、受け持つオブジェクトのインスタンスを回す。両方が相手への衝突イベントを持つ組は番号の小さいオブジェクトが受け持ち、片方だけが持つ組はそちらが受け持つ（番号が大きくても）。GM8の決まりのままだと、I Wanna Pamper that Amber Glamour で、部屋を移る仕掛けが主人公を部屋の左端に戻したあとに、床（solid）との衝突で主人公が元の位置に押し戻され、次のステージで右端の外に出て消えていた
  - 部屋の外に出たときのイベントは出たときに1回、境界のイベントは一部でも外にあるあいだ毎ステップ（マスクのないインスタンスは、位置の点で見る）
  - 文字列（`gms/strings.rs`）：本物は UTF-8 を独自のやり方で読む（先頭のバイトだけで長さを決めるので、絵文字の4バイトは「3バイトの文字」と「次の文字の始まり」になる）。string_length、string_char_at、string_copy、string_pos、string_replace、string_insert、string_delete などをこれに合わせた。string_upper と string_lower は、U+FFFF までのすべての文字を本物で変えた結果から作った表を使う（`minipc/src/windows/case_table.rs`。本物の記録から `scripts/gms-case-table.pl` で作る。é が空白になるものなども、そのまま）
  - 整数がいる引数：本物は、整数がいる関数の引数（ds_list_find_value の位置、instance_find の番号、make_colour_rgb、random_set_seed、irandom、draw_sprite の絵の番号など）の小数を切り捨てる（GM8は四捨五入。`Value::int_arg`）。アラームに入れた数だけは、偶数への丸め（2.5 → 2、3.5 → 4）
  - 絵の何枚目を描くか：draw_sprite の番号は、切り捨ててから枚数で割った余り。切り捨てて負なら、インスタンスの image_index の絵。draw_self と番号 -1 は、image_index を小さいほうへ丸めて、枚数で割った余り（-0.4 なら最後の絵）
  - キー（`input.rs`）：左右の Shift は、keyboard_key が 16。Ctrl は 162。ゲームが右の Ctrl を押すと、本物は左の Ctrl と受け取る（keyboard_check_direct では右）。押しているキーを離すと、keyboard_key は、押したままのキーのうち最後に押したものになる。押したままのキーをもう一度押すと、keyboard_check_pressed にはならないが、文字はもう一度打たれる。keyboard_lastchar と keyboard_string（Heavenly Host のパスワード入力が使う。Enter は chr(13)）
  - データ構造：キューは、取り出した値の場所を残したまま持つ。ds_queue_clear のあとで伸びるときは、その場所を undefined として使い直す。空のキューやスタックから読むと undefined。ds_list_set は、長さの外なら0で埋めて書く。ds_map_clear は、中に入れたリストも消す。JSON の null は、配列では0、マップには入らない
  - テキストファイル：file_text_write_string は、LF だけの改行を CRLF にする。file_text_read_string は CR か LF で止まる
- このプレイヤーの前の版で書いたセーブも読める：Crimson Needle 3、Heavenly Host、Morning Dew などは、セーブに「マップを json_encode か ds_map_write で書いた文字列」のMD5を入れて、読むときに確かめる。前の版は別の形（キーを並べ替えた詰めたJSON、GM8の ds_map_write）で書いていたので、その形で読んだマップは、消されるまでその形で書き戻す（`gms/ds.rs` の `legacy_json`。本物が書くセーブには関係しない）。スマホにある Crimson Needle 3 と Heavenly Host のセーブで、MD5が合ってセーブした部屋に入れることを確かめた（PCのコピーで）

確かめたこと（PC、`-DummyDlls -DummyAudio`）：

- Heavenly Host：タイトル画面 → セーブの選択 → ニューゲーム → プロローグ（S長押しで飛ばせる）→ ステージ1の教室（「Classroom 1-B」の題字がシェーダーの影つきで出る）→ 会話 → タイマー開始、まで Shift と矢印キーで進めた。死ぬと GAME OVER、R でやり直し、P のポーズ画面には暗くしたゲーム画面が後ろに出る。セーブを書いて、起動し直して読み込めた（ゲームがセーブに入れているMD5も合った）
- Heavenly Host の音：タイトル → 学校 → ステージ1の曲（`Music\*.ogg`）と効果音が鳴る（音を書き出して確かめた）
- Heavenly Host のシェーダー：題字の影（sh_pgauss_black）と、プロローグの教室で歪んでいく水中の表現（sh_underwater。application_surface を使う）が出た
- Heavenly Host の部屋3〜51を1つずつ開いて120フレーム動かし、エラーなし
- 「その他」のイベントの順を変えたあとも、ステージ1の題字（1000フレーム目）→ 主人公が歩く、まで同じように動いた
- Crimson Needle 3：タイトル → セーブの選択 → 難易度の選択 → 最初の部屋（とうもろこし畑）。ジャンプと二段ジャンプ（効果音の呼び出しで確認）。F2 で始め直すと、鳴っていた音がすべて止まり、タイトルの曲が1つだけ鳴る（2回くり返して確認）
- sheep100（GM8）と Soulless の部屋の画面は、前とファイルが一致
- メモリ（PC）：Heavenly Host は約700MB（ワーキングセット）。GM8の Kamilia 3 は1157MB、IWTTT2 は754MBで、どちらもスマホで動いているので、Heavenly Host も足りるはず
- スマホ（Pixel 7、Mali、OpenGL ES 3.2）：ゲーム一覧に出て、起動、タイトル、セーブの選択、ニューゲーム、プロローグ、S長押しで飛ばしてステージ1、会話、題字（シェーダーの影はPCと同じく文字の縁に出る）、ポーズ画面まで動いた。シェーダーのエラーなし。ゲームの中のタイマーが実時間の30.4秒で30秒進み、速度は落ちていない。メモリ（PSS）は約490MB（うちテクスチャ313MB）。音の出力（AAudio）も動いている。Androidエミュレータでも、同じところまで動いた
- Escape The Manor（2026-12-19）：PCで、タイトル → セーブの選択 → ニューゲーム → オープニング（雨、風、雷の音）→ ハブの部屋（扉と題字）、歩く・跳ぶ（効果音はオーディオグループ1から）、アイテムを取る、ハブの曲、ステージ（rPlunger01）までエラーなし。スマホでは、7zを読み込むと中の自己解凍exeも取り出され、タイトル → ニューゲーム → オープニング → ハブまで動いた（ハブが黒いブロックだらけだったのを直した。上の `create_surface`）。オーディオグループの読み込みのエラーもなし
- I wanna Walk Out In The Morning Dew（2026-12-19）：PCで、タイトルの動き → セーブの選択 → 難易度選択の部屋、ステージ1、色の書き込みマスクを使う部屋（lifeThree）までエラーなし。スマホでは、一覧で自己解凍exe（363MB）を取り出し、タイトル → セーブの選択 → 難易度選択の部屋まで動いた。4096×4096 のテクスチャページが8枚あり、スマホのメモリ（PSS）は約1.1GB（うちテクスチャ約850MB）
- I Wanna Vibe With The Gods（2026-12-19）：スマホで、一覧で自己解凍exeを取り出し（0.4秒以内）、タイトル → ゲームの部屋まで動いた。PCでも画面が前と一致
- 2026-12-19 の変更のあとも、sheep100、Soulless、Heavenly Host（600〜1400フレーム目）、Vibe With The Gods の画面は前とファイルが一致。Crimson Needle 3 のタイトルは毎回変わる（同じビルドを2回動かしても違う）ので比べられない
- 本物に合わせたあと（2026-12-19 夜）も、sheep100（GM8）と Soulless の画面は前とファイルが一致
- スマホ（Pixel 7、2026-12-19 夜）：Crimson Needle 3 のテスト用のコピーで、タイトル → 難易度の選択 → 最初の部屋。画面を録画して主人公の高さを測ると、1回のジャンプは約98ピクセル、ジャンプ中にもう一度押すと約150ピクセルまで上がった（二段ジャンプが使える）。メニューの「キーを押す」で F2 を選ぶと、タイトルに戻った（テスト用のコピーはそのあと消した）
- 2026-12-20（本物に合わせる7回のテストのあと）：sheep100（GM8）、Soulless、Heavenly Host のタイトルの画面は、前とファイルが一致。Heavenly Host のパスワードを打つ画面で、キーを押すとエラー（keyboard_lastchar がない）で止まっていたのを直し、文字を打てることを確かめた（前と画面が違うのは主人公のアニメーションの絵だけで、draw_sprite の絵の番号を本物と同じく切り捨てるようにしたため）。Crimson Needle 3 は、ジャンプ（420フレーム目）と二段ジャンプ（436フレーム目）の効果音が、前と同じフレームで鳴る（とうもろこし畑は毎回ちがう並びになるので、画面は比べられない）
- I Wanna Pamper that Amber Glamour（2026-12-20）：最初の部屋から右へ歩いて次のステージに入ると、主人公がちゃんと左端に出る（前は消えていた）。PCと、スマホのテスト用のコピーで確かめた（テスト用のコピーはそのあと消した）
- 2026-12-22〜23（描く順番と描き方を本物に合わせたあと）：Heavenly Host の r_cherry の入り口で、主人公がドアの手前に出て、暗い部分のふちの細い線も消えた。元のゲームの動画の同じ場面と同じ。PCと、スマホのテスト用のコピーで確かめ、スマホの絵はPCの絵と1ピクセルも違わなかった（テスト用のコピーはそのあと消した）。sheep100（GM8）、Soulless、Heavenly Host のタイトル、Amber Glamour の画面は前とファイルが一致
- 2026-12-23（`draw_set_alpha` を、draw_sprite、draw_background、draw_surface とその _part、_stretched、_tiled にも効かせたあと。GM8では効かない）：前はこれを無視していて、薄く重ねるはずの絵が濃く出ていた。元のゲームの動画と見比べて見つけた（それまでの本物との比較テストには入っていなかった）。Heavenly Host のろうそくとランプの明かりが、動画と同じ弱さになった。ほかに変わったのは Harvest の空と、Heavenly Host の水、アイテムの表示、題字など。Crimson Needle 3 は223部屋すべてが前と同じ絵
- 2026-12-23（9回目のテストに合わせたあと）：直す前の版と、同じ操作・同じ乱数で全部の部屋の絵を比べた。変わったのは、本物に合わせたところだけだった。
  - Heavenly Host（52部屋のうち4部屋）と Amber Glamour（35部屋のうち8部屋）：死んだときの血しぶきが、ブロックに当たる場所（当たり判定を、位置を整数に丸めてから調べるようにしたため。この直しだけを外すと、全部の部屋が前と同じ絵になる）
  - Crimson Needle 3：粒の散り方と雲の位置（パーティクルが使う乱数の数）、「点」のステージで主人公を囲む輪と、いくつかの背景の色（make_color_hsv。最大で12段階）
  - Harvest：死んだときの血しぶき、最後のほうの部屋の星と、でたらめな絵のブロック（パーティクルが使う乱数の数が変わり、そのあとの乱数がずれるため）、空などの色の1〜2段階（透明度を8ビットに丸めてから使うため）
  - GM8 の10本（350場面）と GameMaker 8.2 の6本（37場面）は、すべて前と同じ絵
  - スマホ（Pixel 7）：Crimson Needle 3 と Harvest のテスト用のコピーで、粒や星の出る部屋などを6つ開いた。粒の絵もゲームのexeから読めていて、エラーはなし（テスト用のコピーはそのあと消した）

まだできないこと：

- スマホで、水中の表現（プロローグの終わり）をまだ見ていない
- セーブはゲームのフォルダに書く（GM8と同じ。Windowsの GameMaker: Studio は %LOCALAPPDATA% に書く）。Windowsで遊んだセーブを、ゲームのフォルダに写して続けられるかは、実際のゲームではまだ試していない。Heavenly Host のように json_encode と base64 で書くゲームは、形が同じなので読めるはず。Crimson Needle 3 のように ds_map_secure_save で書くゲームは、9回目のテストで本物が書いたファイルから形がわかり、読めるようにした（base64 の中身は、そのPCに結びついた60バイト、JSON、0が1つ。60バイトは確かめずに読む）。逆に、このプレイヤーが書いたものは、本物では読めない
- ビューの表示先が application_surface 全体でないとき（ビューが複数あるときなど）は、位置がずれる（OpenGMKは、サーフェスに描くときは表示先を無視するDX8の動きをまねているため）。Heavenly Host と Crimson Needle 3 は、全部の部屋で、窓全体に1つのビュー
- シェーダーにスプライトのテクスチャを渡す（sprite_get_texture を texture_set_stage に渡す）と、OpenGMKが詰めたテクスチャ全体を読んでしまう。サーフェスは正しい。シェーダーが読むサーフェスの外側は、端をのばさずに反対側をくり返す
- インスタンスの「作成前」のコードと、グローバルスクリプトは、まだ動かさない（Heavenly Host にはない）
- YYC のゲーム（Soulless など）は、コードがないので、このランナーでは動かない。別の仕組みで動かす（[yyc.md](yyc.md)）
- テクスチャページから切り分けた絵を、OpenGMKがまた詰め直しているので、メモリを多く使う（Crimson Needle 3 は 2048×2048 のページが26枚で、切り分けた絵は349MB。Morning Dew は 4096×4096 のページが8枚で、スマホのテクスチャは約850MB。OpenGMKのアトラスは4096×4096から始めて8192×8192まで広げるので、すきまが大きい）

Heavenly Host を最初から、Shift で進めて試すには：

```powershell
.\scripts\run-test.ps1 -GameExe '.\testgames\I Wanna Escape Heavenly Host\I Wanna Escape Heavenly Host.exe' -Name gms_hh -Shots 150,270,600 -Exit 610 -Keys '100:+16,104:-16,160:+16,164:-16,220:+16,224:-16,280:+16,284:-16' -DummyDlls -DummyAudio
```

部屋を直接描いて試すには：

```powershell
$env:GM8DEV_GOTO = "5:r_key_tutorial_1"
.\scripts\run-test.ps1 -GameExe '.\testgames\I Wanna Escape Heavenly Host\I Wanna Escape Heavenly Host.exe' -Name gms_hh_room -Shots 10 -Exit 12 -DummyDlls -DummyAudio
```

音を確かめるには、`-LogAudio` を付けると、鳴らした音・止めた音・音量の変化が `[gms audio]` で記録されます。`-AudioDump -RealTime` で、鳴った音を `audio.f32` に書き出せます。

本物の GameMaker: Studio と比べるには（上の「本物の GameMaker: Studio と比べて合わせたこと」）：

1. テストの中身は `OpenGMK/gmsref/reference.txt`（GMLに近い書き方）。`gmsref` がこれを data.win にする。ゲームのファイルは使わない（絵も `gmsref` が作る。テクスチャページは、IDEが作るのと同じく縦横を2のべき乗にする。そうしないと、本物が違う絵を描いた）
   ```powershell
   cargo run --release -p gmsref --manifest-path .\OpenGMK\Cargo.toml -- .\OpenGMK\gmsref\reference.txt .\testgames\gms_reference_test\data.win
   ```
2. `testgames\gms_reference_test` に、GameMaker: Studio 1.4.1804 で作られたゲームのexe（ここでは `CrimsonNeedle3.exe`。中に本物のランナーが入っている）を置き、ダブルクリックで本物を動かす（黒い窓が出て、30秒ほどで勝手に閉じる。テストがキーを自分で押すので、キーボードには触らず、窓を前に出したままにする）。記録は `%LOCALAPPDATA%\iwannaopen_reftest\reftest.txt` と `reftest2.txt`、絵は同じところの `draw8_*.png` に書かれる。それを `OpenGMK/gmsref/expected/` に写す（今あるのは、9回目に本物で動かしたもの。`draw8_9shapes.png` は、YoYo Games の粒の絵が全部写っているので、gitには入れない。`secure9.dat` は写さない。ds_map_secure_save が書いたもので、動かしたPCに結びついた数が入っている）
3. このプレイヤーで同じものを動かし、グループごとに違う行の数と、違うピクセルの数を出す（10秒ほど。先に `cargo build --release -p gm8emulator` でビルドしておく。記録と絵は `results/reftest_ours/`）。違うピクセルが前より増えた絵があれば、`MORE DIFFERENT THAN BEFORE` と出る。どのマスが違うかは `scripts\compare-pictures.ps1 -Picture draw8_1` で見られる（前に1つずつ見た数は、`compare-pictures.ps1` の `$known` に書いてある）
   ```powershell
   & 'C:\Program Files\Git\bin\bash.exe' scripts/gms-reftest.sh
   ```

本物のランナーは、自作のPC役の中でも動かせます（[yyc.md](yyc.md)。`GM8DEV_PC=1`）。次のコマンドで、3 と同じように比べます（1分半ほど。違いは0行と30ピクセル）。このテストの記録が本物の Windows と1行も違わなかったので、テストを増やすときも、2 で本物を Windows で動かすのは確認のためだけで済みそうです。

```powershell
& 'C:\Program Files\Git\bin\bash.exe' scripts/gms-reftest.sh real
```

データを読んだ結果を見る開発用の道具です。数の一覧と、おかしなところ（知らない命令、参照の鎖の切れ目、命令の途中に飛ぶ分岐など）を出します。exeを渡すと、中のデータを探します。2つ目の引数に `--rooms`（部屋）、`--views`（部屋のビュー）、`--objects`（オブジェクト）、`--events`（使っているイベント）、`--fonts`（フォント）、`--sounds`（音）、`--shaders`（シェーダー。名前を続けるとその中身）、`--vars`（変数）、`--funcs`（関数）を付けるとその一覧、`--instances 部屋の名前` でその部屋のインスタンス、`--where オブジェクトの名前` でそれを置いた部屋、`--texstats` で絵のメモリの量、`--summary` でゲーム一覧が使う簡単な判定、コードの名前を付けるとそのコードの中身（命令の並び）を出します。出力は、とくにコードとシェーダーの中身は作者の作品なので、共有しません。

```powershell
cargo run --release -p gmsdata --example dump --manifest-path .\OpenGMK\Cargo.toml -- '.\testgames\I Wanna Escape Heavenly Host\data.win'
```

Crimson Needle 3、Escape The Manor、Morning Dew、Vibe With The Gods などの配布されているexeは自己解凍形式（IExpress。中身はLZXで圧縮したCAB）です。アプリは自分で取り出せます（[app.md](app.md) の「ゲーム一覧」）。PCで試すときは、`android/archive` の例（`cargo run --offline --release -p iwannaopen-archive --example extract --manifest-path .\android\native\Cargo.toml -- exe 取り出す先`）か、Windowsの `expand.exe` で取り出します（bsdtar ではLZXの展開に失敗する）。

