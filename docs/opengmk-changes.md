# OpenGMK、udon、ramen に加えた変更

ゲームを動かすところは [OpenGMK](https://github.com/OpenGMK/OpenGMK) がもとで、窓（ramen）と音（udon）のライブラリも、それぞれを変えたものを使っています（`OpenGMK/Cargo.toml` の `[patch]`）。何を変えたかの一覧です。くわしい履歴は、それぞれのリポジトリにあります。

## OpenGMK

- `gm8emulator/src/devtest.rs`：検証用の仕組み。環境変数を設定したときだけ動く（決まったフレームで画面写真を保存、キーとマウスの入力の自動化、DLL呼び出しの記録、DLLの代用、音を鳴らさずにファイルへ書き出す、関数呼び出しの記録、好きな部屋へ移動、イベントを止める、描く順番の一覧、keyboard_wait とポップアップへの答え、GMLの書き出し、バグレポートの保存と再生。部屋に置かれたインスタンスは位置も出す）
- `gm8emulator/src/report.rs`：バグレポート（[app.md](app.md) の「バグレポート」）。遊んでいるあいだ、起動してからの操作（キーとタッチを、入力の読み取り何回目に来たかと一緒に）、動かすたびに変わりうる答え（時計、乱数の種、ポップアップへの答え、音がまだ鳴っているか、など）、起動したときのセーブ、最後の数秒の画面・音・ログを覚えておき、頼まれたとき、ゲームがエラーで止まったとき、プレイヤー自身が落ちたときにフォルダに書く。同じゲームで再生すると、保存したところまで同じ動きをする（50フレームごとの、部屋・乱数・全インスタンスの位置のチェックサムで確かめる）。そのために、時計（`GameClock::SpoofedNanos`。1フレームに1フレーム分ずつ進む）、`randomize`、`sound_isplaying` など、答えが動かすたびに変わる関数をここを通すようにした。YYC のゲームでは、PC役の時計・入力・ダイアログの答えを覚え、命令の数・時計・レジスタのチェックサムで確かめる。どこにも送らない
  - 画面の写真は、GPUの中で小さくしたものを、描画を待たせずに数フレーム後に受け取る（`render/opengl.rs` の `start_snapshot`）。Pixel 7 で、記録しながらでも速さは落ちない（rukimin で60fpsのまま、1フレームはふつう16.7ミリ秒、最長23.5ミリ秒）
- `game/runtime_errors.rs`、`game/action.rs`、`gml/runtime.rs`：実行時エラーで止めずに、GM8と同じく、エラーの出たアクションの残りを飛ばして続ける（ゲームの設定が「すべてのエラーで中断」でないとき。Androidと検証用の実行だけで、TAS用のふだんのOpenGMKは今までどおり止まる）。存在しない部屋への移動もエラーとして扱う（I wanna be the scare は、一度もセーブしていないのにロードすると部屋 2097151 に行こうとする）。`unimplemented!`／`todo!` だった263の関数も、止まらずにエラーになる
- `game/registry.rs`：registry_* 関数の代わり。値は本物のレジストリではなくファイル（Androidは `files/registry.txt`、Windowsの検証は `GM8DEV_REGISTRY`）に保存する。全ゲームで共通で、名前に _ext のない関数は、GM8と同じくゲームごとのキー（HKEY_CURRENT_USER の `Software\GameMaker\GM{ゲームID}`）を使う（IWTTT2 が起動に使う）
- `game.rs`（`request_close`）：ウィンドウを閉じるとき、ゲームの設定「閉じるボタンをEscキーとして扱う」に従う。Escを押したことにして1秒たってもゲームが終わらなければ閉じる
- `game/audio/bgm.rs`：bGM.exe（ゲームが execute_program で呼ぶ音楽プレイヤー。rukimin や I wanna Classic が使う）の作り直し。exeは動かさず、渡されたコマンド（再生、一時停止、停止、音量、パン、速さ、ループ）を処理する
- `game/programs.rs`：execute_program で呼ばれるプログラムの代わり。bGM.exe のほか、GM8のゲームが呼ばれたときは（I wanna Classic は、Escで中身のゲームを取り出して起動する。元のexeは、取り出されたゲームが起動時に消す）、今のゲームを終わらせ、次にそのゲームを起動するよう伝える（`launch::take_next_game`）。プログラムのパスは、GM8と同じく空白を含んでもそのまま使う
- `gml/kernel.rs`：ファイル名を受け取る関数（file_text_open_*、file_delete、file_copy、sound_add など31個）が、ファイル名をUTF-8ではなくゲームの文字コード（Shift-JIS）で読むようにした（元のOpenGMKの file_exists と同じ。I wanna Classic が日本語の名前のファイルを作れず、その先の処理が止まっていた）。keyboard_key_press／release（rukimin のキーコンフィグが使う）は、GM8と同じく次の入力の読み取りでキーを押した／離したことにする。file_text_close は、もう閉じたファイルでも番号が範囲内ならエラーにしない（元のOpenGMKのコメントにあるGM8の動きのとおりだが、その前のバッファの書き出しでエラーになっていた。I Wanna Kill The Guy はセーブを読むたびに2回閉じるので、その先の処理が飛ばされ、「Continue」・Rでのやり直し・死んだときの処理が止まっていた）
- `game/dialogs.rs` と `gml/kernel.rs`：GM8のポップアップ（show_message、show_message_ext、show_question、get_string、get_integer。「メッセージを表示」「質問の答えで分岐」のアクションもこれを使う）を作った。元のOpenGMKでは未実装で、ゲームが止まっていた（I Wanna See The Moon の看板や一時停止のメッセージ、Kamilia 3 のステージ2のパスワード入力）。ゲームはGM8と同じく、プレイヤーが閉じるまで待つ。表示は使う側（Androidアプリ）が受け持ち（`dialogs::set_handler`）、ないとき（PCの検証）は `GM8DEV_ANSWERS` の答えか、最初のボタンを押したことにして続ける。文章の `#` は改行、`\#` は `#` にし、ボタン名の `&`（ショートカットキーの印）は消す。入力された文字はゲームの文字コード（Shift-JIS など）に直し、直せない文字は `?` にする。見た目の設定（message_background など）は今までどおり無視する
- `game/audio/adpcm.rs`：Windowsが内蔵のコーデックで鳴らす ADPCM（Microsoft ADPCM と IMA ADPCM）と GSM 6.10 のWAVを、読み込むときに普通のPCMに直す（rukimin の効果音、I wanna be the scare に残っている没ボスの曲）。GSM 6.10 の復号は `game/audio/gsm610.rs` で、規格の固定小数点の計算をそのまま書いた。どちらも ffmpeg の復号（GSMは libgsm とも）と1サンプルも違わないことを確かめた。それでも鳴らせないWAVは、警告に形式を出す
- `game/programs.rs` のパスの処理は、OpenGMKが固定している Rust 1.77（Windows 7対応のため）でもビルドできるように書いた（`std::path::absolute` は1.79から）。下のビルドのコマンドは `IWannaOpen` のフォルダで実行するので新しいRustが使われ、`OpenGMK` のフォルダの中で実行すると1.77が使われる
- `gm8emulator/src/game/external/emulated.rs`：WindowsのDLLを読めない環境向けの代わりの処理（crypt.dll、CleanMem.dll、supersound.dll、GMFMODSimple.dll）
- `gm8emulator/src/game/audio/dll_audio.rs`（と `dll_audio/`）：音のDLLの作り直しに共通の部分。OGG・WAV・MP3を鳴らしながら復号し、ループの位置も扱う。MIDIは、スマホではAndroidに入っているシンセ（NDKの AMediaExtractor）で、読み込んだときに裏で音にしておき、できたところから鳴らす（`dll_audio/midi.rs`、`dll_audio/rendered.rs`。PCでは鳴らない）
- `gm8emulator/src/game/audio/supersound.rs`：supersound.dll（音楽用DLL）の作り直し。詳しくは [supersound-notes.md](supersound-notes.md)
- `gm8emulator/src/game/audio/gmfmod.rs`：GMFMODSimple.dll（FMOD Ex を使う、曲と効果音用のDLL。Kamilia 3 など）の作り直し。詳しくは [gmfmod-notes.md](gmfmod-notes.md)
- `game/audio/mixer.rs` と `audio.rs`：DLLの作り直し用の「外部の音」の列をミキサーに追加（GMの sound_stop_all や全体音量の影響を受けない）。OGGの復号に lewton（MIT/Apache-2.0、MITとして利用）と ogg（BSD-3-Clause）、MP3の復号に rmp3（CC0）を追加
- `game.rs` と `external.rs`：上を呼び出すための変更。Androidでは、代わりの処理がないDLL関数は何もしない（警告をログに出す）。DLLのパスが `\` 区切りでも名前を判定できるようにした。Androidでは、画面のタッチの位置をゲームの画面の位置に直す（ゲームは縦横比を保って拡大し、真ん中に表示しているため）
- `lib.rs` と `launch.rs`：OpenGMKをライブラリとしても使えるようにした（`launch::play(exeのパス, レジストリのファイル)` でゲームを1本動かす。そのゲームが次に起動させたいゲームは `launch::take_next_game` で受け取る）
- `render/opengl/egl.rs`：Android用の画面（EGL / OpenGL ES 3.0）。アプリが裏に回って画面が消えても、戻ったら続きから描ける
- `render/opengl.rs` とシェーダー：OpenGL ES 3.0でも動くようにした。あわせて次の点を直した（Windows版にも効く）
  - シェーダーに渡す設定データの並び（std140）がずれていた（霧の色の位置。データも12バイト足りなかった）
  - 使用中のフレームバッファを削除しないようにした（Androidエミュレータでは、これで画面が真っ黒になっていた）
  - GPUが報告するテクスチャの最大サイズが2の累乗でないと、起動時に止まっていた（Pixel 7のMaliは16383を返す）。2の累乗に切り下げて使うようにした
  - 作ったサーフェスを透明な黒で消しておく（`create_surface`）。OpenGLでは新しいテクスチャの中身は決まっておらず、Windowsのドライバーは消してあるものを返すが、スマホのGPUは前に使っていたメモリのまま返すことがある。消さずに描くゲームがあり、Escape The Manor のハブの部屋は、Pixel 7 で黒いブロックだらけになっていた
  - 色を塗ったスプライトや背景を作る `create_sprite_colour` が、作ったテクスチャではなく、そのとき描いていたところを塗りつぶしていた（読み込み用にフレームバッファをつないで消していたが、消すのは描き込み用のほう）
- `zoom.rs`、`render/opengl.rs`、`render/opengl/egl.rs`、`game.rs`：Androidでの画面の拡大（1〜4倍）。拡大率と位置は `zoom.rs` が持ち、窓への描画（`present`）とタッチの位置の計算（`display_rect`）の両方が同じものを使う。拡大は画面の上から下へ数える座標で、OpenGLへの描画は下から数えるので、描くときに上下を直す。メニューを開いて止めているあいだに拡大を変えると、止めた画面をその位置に描き直す（`egl.rs` の `swap_buffers` が false を返したら、`present` がもう一度描いて `show_paused` で出す。止まっている描画のループは、`forks/ramen` の `platform/android.rs` に足した `wake()` で起こす）
- `game.rs`（`on_display`）：タッチがゲームの画面の上かどうかを、アプリのボタンの処理に教える（画面の上なら、ボタンに触れていないかぎりマウスにする。I Wanna Go The Parallel World は、矢印のボタンのすぐ隣からブロックを運ぶ）
- `gml/kernel.rs`（`ask`）：ポップアップを閉じたら、出ているあいだに離したキーを、次のフレームを待たずにゲームに伝える。GM8の keyboard_check_direct はその時のキーボードを読むが、OpenGMKは入力を1フレームに1回まとめて取り込むため。I Wanna See The Moon の看板は、上キーを直接調べてアラームからメッセージを出すので、閉じたあとも上キーが押されたままに見え、同じメッセージがもう一度出ていた
- `build.rs`：ビルドする先のOS（ビルドしているPCのOSではなく）でWindows・Linux用の処理を切り替える
- `gm8exe/src/reader.rs` と `gamedata.rs`、`gamedata/gm81.rs`：ゲーム一覧のために、ゲームを読み込まずに「OpenGMKで開けるゲームか」とアイコンを調べる `reader::inspect_exe` を追加。形式の判定は `from_exe` と同じ手順だが、暗号を解かないので、exeのごく一部しか読まない（Kamilia 3 で1ミリ秒以下）。そのために `gm81::check` と `check_lazy` を、読むだけの部分（`locate`、`locate_lazy`）と暗号を解く部分に分けた（ゲームを読み込むときの動きは同じ）
- `gmsdata/`（新しいクレート）、`gm8emulator/src/gms.rs` と `gms/`、`launch.rs`、`main.rs`：GameMaker: Studio 1.4 のゲームを読み込んで動かす（[gamemaker-studio.md](gamemaker-studio.md)）。そのために次のところも変えた
  - `gml/runtime.rs`：バイトコードを動かす命令 `Instruction::Gms` を追加
  - `instance.rs`：GameMaker: Studio のゲームの変数を入れる `gms_vars` を追加（セーブステートには入らない）
  - `game.rs`：`Game::gms` を追加。「描画イベントを持つオブジェクト」の一覧を、描画イベントそのもの（番号0）だけで作るようにした（Draw GUI イベントしかないオブジェクトは、GameMaker: Studio ではスプライトを描くため）。GM8には番号0しかないので、GM8のゲームは変わらない。毎フレームの最初に、GameMaker: Studio の音のフェードを進める（`gms_frame`）
  - `game/events.rs`：GameMaker: Studio のゲームでは、「その他」のイベント（部屋の開始など）を、描く順ではなくオブジェクトの順に動かす（[gamemaker-studio.md](gamemaker-studio.md)）。GM8のゲームは変わらない
  - `game/draw.rs`：GameMaker: Studio のゲームでは、部屋を application_surface に描いてから窓に載せ、そのあと Draw GUI イベントを描く
  - `game/audio.rs`：GameMaker: Studio の音もDLLの音と同じミキサーで鳴らすため、`dll_audio` をクレートの中から使えるようにし、出力を渡す `output()` を追加
  - `render.rs` と `render/opengl.rs`：GameMaker: Studio のシェーダーのために、`create_shader`、`set_shader`、`shader_uniform`、`set_shader_uniform`、`set_shader_texture` を追加。draw_set_colour_write_enable のために、色の書き込みのマスク（`set_colour_mask`）を追加。消す処理と窓への表示は、Direct3Dと同じくマスクに関係なく全部の色を書く。GM8のゲームは呼ばないので変わらない（sheep100 の画面が一致）
  - `game.rs`（`load_room`）：GameMaker: Studio のゲームでは、部屋を移るとき、部屋をまたいで残るインスタンスを部屋のインスタンスより先に戻す（GM8はあと。[gamemaker-studio.md](gamemaker-studio.md)）
  - `devtest.rs`：`GM8DEV_LOG_AUDIO` で、GameMaker: Studio のゲームが鳴らした音も記録する。`GM8DEV_TRACE` に名前を書いた関数は、バイトコードからの呼び出しも記録する
- `gm8emulator/src/gm82.rs` と `gm82/`、`render/direct3d.rs`、`render/d3d9_shader.rs`、`render/opengl/direct3d.rs` ほか：GameMaker 8.2 のゲーム（[gamemaker-8.2.md](gamemaker-8.2.md)）
- `gm8exe/src/upx.rs`：UPX で圧縮されたexeを開く（NRV2B・2D・2E と LZMA）。元のOpenGMKが使えるのは一部の形だけで、I Wanna Be The Brothers は読み込みで落ちていた
- `launch.rs`：Androidが裏で終わらせたゲームの一時ファイル（`gm_ttt_…`）が残っていたら、次にゲームを起動したときに消す（GameMaker 8.2 のゲームは、1回で約17MBになるものがある）
- `game/user_folders.rs`：Windowsのユーザーのフォルダの代わり（Androidだけ）。AppData にセーブするゲームには `C:\Users\Player\AppData\Roaming\…` のような名前を渡し、実際にはゲームのフォルダの中の `AppData` に保存する（ゲームを削除すると一緒に消える）
- `render/opengl.rs`（速さ）：何度も描くモデルの頂点を、GPUのメモリに置いたままにする（`draw_model_copy`）。ふつうの2Dの描画には、霧・光・繰り返しなどの処理を省いたシェーダーを使う（`choose_program`。シェーダーの `PLAIN`）。色を混ぜて拡大するテクスチャは、端にかからないところではGPUの機能に任せる
- `numbermap.rs`：変数やオブジェクトの番号で引く表に、標準より速いハッシュを使う（決まった順番には頼らない）
- `gml/runtime.rs`（`call_with_args`）：引数の少ない関数の呼び出しで、使わない引数の場所を用意しない

## udon と ramen

- `src/session/aaudio.rs`：Android用の音声出力（AAudio）。一時停止のあいだ（アプリが裏にいるとき、ゲームのメニューを開いているとき）は出力のストリームを閉じておき、続けるときに新しく開く。裏で一時停止したままのストリームは、エラーの通知もなく切られていることがあり、再開できなかったため（Pixel 7 では、アプリが裏で数分凍結されたあとに起きた）。動いているストリームでも、切断された、開始できなかった、音のデータを求めてこなくなった（1秒）ときは開き直す。うまくいかないときはログ（`adb logcat -s IWannaOpen`）に `AAudio:` で始まる行が出る
- 同じく `aaudio.rs`：音が途切れた回数、音を作るのにかかった最長の時間、バッファの大きさを数え、`session.rs` の `output_stats()` で渡す（バグレポートに入る）。バッファは、遅れが小さくなるよう一番小さいところから始め、途切れるたびに少しずつ（最大で4回分）大きくする。Pixel 7 で rukimin のボス戦1回（約67秒）を測ると、途切れたのは読み込み中の最初の2秒だけだった
- `src/session.rs`：一時停止を伝える `set_output_paused` を追加し、Androidでは上の出力を使う
- `Cargo.toml`：Androidでは libsoundio を使わない

