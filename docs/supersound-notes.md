# supersound.dll の作り直し

i wanna sheep 100 などのアイワナが音楽に使う「Super Sound System」DLL（DirectSound で OGG/WAV を鳴らす）を、OpenGMK の中で作り直した。
Android では Windows の DLL が動かないので、これがないと音楽が鳴らない。

- 作り直したもの：`OpenGMK/gm8emulator/src/game/audio/supersound.rs`。復号と再生は GMFMODSimple.dll の作り直し（[gmfmod-notes.md](gmfmod-notes.md)）と共通で、`dll_audio.rs`（と `dll_audio/decode.rs`、`dll_audio/voice.rs`）にある
- 本物の DLL の動きは、32ビットの調査プログラム `tools/ssprobe/` から直接呼んで確かめた（音量を -10000 にして無音で再生）。台本が `t2.txt`〜`t4.txt`、結果が `probe2.txt`〜`probe4.txt`

## sheep100 の使い方（GM8DEV_LOG_AUDIO=1 で記録）

- 起動直後（20フレーム目）に `SS_LoadSound(フルパス, "0")` を13回：Death, Null, Title, 存在しない 001.ogg, 0001〜0009.ogg（すべて stream="0"）
- パスは `<ゲームのフォルダ>\Data\Music\xxx.ogg`（`\` 区切り）
- タイトル画面（72フレーム目）で `SS_IsSoundPlaying(0001)` → `SS_SetSoundVol(0001, "-1200")` → `SS_LoopSound(0001)`
- R（やり直し）で `SS_StopSound(Death)`
- 引数も戻り値もすべて文字列（stdcall）。ゲームの包み込みスクリプトは `is_real(ハンドル)` なら何もしないので、ハンドルは必ず文字列で返すこと
- ゲーム終了時に `SS_Init` がもう一度呼ばれる（標準の包み込みスクリプトの不具合で SS_Unload が SS_Init を呼ぶ。DLL自体には SS_Unload がある）
- DLLはゲームに埋め込まれた拡張機能で、実行時に `%TEMP%\gm_ttt_*\temp279\supersound.dll` に書き出される。OpenGMK（Windows版）では `external_define("supersound.dll")` がこれを見つけられず（エラー126）、本物のDLLでは動かない。OpenGMK はこのフォルダを消さないので、テストのたびに残る

## 本物のDLLの動き

数値の引数（ハンドルも）は C の `atoi` と同じ読み方：先頭の空白と符号のあと、数字でない文字までを読む（"2500.7"→2500、"12abc"→12、"1e3"→1、"0x10"→0、"abc"→0）。

| 関数 | 戻り値・動き |
|---|---|
| SS_Init | "Yes" |
| SS_LoadSound | ハンドル＝ポインタの10進文字列（例 "27985352"）。解放後に同じ値が再利用される。ファイルがないと **"No"** |
| SS_PlaySound | **"0"**。いつでも位置0から1回再生（再生中・一時停止中でも最初から。停止中に位置を設定しても0から）。一時停止は解除 |
| SS_LoopSound | **"0"**。いつでも位置0からループ再生 |
| SS_StopSound | "0"。停止して位置を0に。playing/paused/looping すべて0 |
| SS_PauseSound | 一時停止できたら "1"（位置は保持）。すでに一時停止中なら "0"。**停止中でも "1" を返し paused=1 になる** |
| SS_ResumeSound | 一時停止中なら再開して "1"（位置とループ設定はそのまま）。停止中に paused=1 にした音は位置0から1回再生。一時停止中でなければ "0" で何もしない（最後まで鳴り終わったあとも） |
| SS_IsSoundPlaying | "1"/"0"。一時停止中は "0" |
| SS_IsSoundLooping | 再生中かつループのとき "1"。一時停止中は "0"（再開すると戻る） |
| SS_IsSoundPaused | 一時停止の印 |
| 1回再生が最後まで鳴ったあと | playing=0、位置0 |
| ループ再生の位置 | 長さで折り返す |
| SS_GetSoundPosition | 16ビットPCMのバイト数（ステレオなら1秒＝176400）。一時停止中は止めた位置 |
| SS_SetSoundPosition | 常に "1"。ブロック境界に切り下げ（353→352）。0未満・長さ以上は無視。一時停止中は効かない。停止中は表示上の位置だけ変わる（PlaySound は0から） |
| SS_GetSoundLength | バイト数（Title.ogg = 16130056 = 91.4秒、Death.ogg = 377856） |
| SS_SetSoundVol | どんな値でも "1"（DirectSound の1/100dB、-10000〜0） |
| SS_GetSoundVol, SS_GetSoundBytesPerSecond | 調査プログラムから呼ぶとプロセスが終了コード0で即終了する（FPU設定を変えても同じ）。sheep100 は呼んでいない |
| SS_SetSoundPan | "1"。±10000に丸める（20000→10000） |
| SS_SetSoundFreq | "1"。100〜200000Hz なら設定、それ以外は無視（50・99・300000は前の値のまま）。0や"abc"は元の周波数 |
| SS_FreeSound | "0" |
| 無効なハンドル・解放後 | IsSoundPlaying/IsSoundLooping/GetSoundPosition/GetSoundFreq が "-1"、IsSoundPaused/GetSoundPan は "0" |
| 解放済みのハンドルをもう一度 FreeSound、無効なハンドルで PlaySound | プロセスが終了する |

stream="1" で読み込んだ音：

- SS_GetSoundLength は "65536"（ストリーミング用の輪っか状のバッファの大きさ）で、位置もその中で折り返す
- 再生中は PlaySound でも SS_IsSoundLooping が "1"
- SS_SetSoundPosition は 65536 未満なら受け付ける（バッファの中の位置が変わるだけ）。停止中は効かない

## 作り直しの仕組み

- **復号**：OGG は lewton（MIT/Apache-2.0 の二重ライセンスを MIT として利用。依存する ogg クレートは BSD-3-Clause）で、GPL-2.0-only と両立する。WAV（8/16/24/32ビット整数、32/64ビット浮動小数）は自前
- **メモリ**：stream の値に関係なく、ファイルをそのままメモリに持ち、鳴らしながら復号する（全部を展開すると sheep100 だけで300MB以上になる。この方法なら約31MB）
- **再生**：OpenGMK のミキサーに、GM の sound_stop_all や全体音量の影響を受けない「外部の音」の列を追加した。音ごとに音量・パン・周波数・一時停止・位置を共有アトミック変数でオーディオスレッドとやりとりする。周波数の変更と出力の周波数（48kHzなど）への変換は線形補間、音量の変化は1回の出力分（約10ms）で滑らかにつなぐ
- **位置の移動**：ogg のページの一覧（ページの位置と、そこまでのサンプル数）を読み込み時に作り、目的の位置より前のページから復号し始めて端数を読み捨てる
- **lewton の癖**：長いブロックの次が短いブロックのとき、lewton は (長いブロック−短いブロック)/4 サンプル（sheep100 の曲では448）を、Vorbis の仕様より1パケット早く出す。合計と中身は同じだが、ページのサンプル数（granule position）とずれるので、位置は仕様どおりに数えて補正している。またストリームの最初のパケットの分を lewton は出さないので、最初に足りない分は無音で埋める（このとき最大約10ms）
- **終わり**：ストリームの最後のページの granule position で長さを決め、そこで切る（libvorbis と同じ）。Title.ogg・Death.ogg の長さは本物の DLL と一致した
- **ファイル名**：Windows 以外では、そのままで見つからなければ大文字・小文字を区別せずに探す
- Windows 版でも `GM8DEV_EMULATE=1`（`run-test.ps1 -Emulate`）で作り直したほうを使える

## 確かめたこと（2026-12-07）

- 単体テスト（`cargo test --release -p gm8emulator --lib supersound`）：
  - 調査プログラムと同じ手順を流して、本物の DLL の結果（probe3.txt）と同じになること（位置は時間で決まる分を計算で確かめる）
  - 1回再生が鳴り終わったあと・ループの折り返し・stream="1"・音量とパンが出力に効くこと・GM の sound_stop_all で止まらないこと
  - `GM8_TEST_OGG` に OGG のフォルダを指定すると、そのすべてで「最初から復号した結果」と「途中に移動して復号した結果」が一致すること（sheep100 の12曲、約3000か所）
- Windows で sheep100 を `-Emulate -LogAudio -AudioDump` で動かし、呼び出しの流れと、タイトル曲が実際に出力されていることを確かめた
- Pixel 7 で sheep100 を起動し、すべての曲が読み込まれ（001.ogg だけ "No"、本物と同じ）、曲が実際に聞こえることを確かめた

## まだのこと

- 本物の DLL でも分からなかったこと：SS_GetSoundVol・SS_GetSoundBytesPerSecond の戻り値（作り直しでは保存した音量、周波数×ブロックの大きさ）、範囲外の音量の扱い（作り直しでは -10000〜0 に丸める）、stream="1" の音を PlaySound したときに最後で止まるか（作り直しでは止まる）
- 鎖状につないだ OGG（途中で別のストリームが始まるもの）は最初のストリームだけ鳴らす
