# ビルドのしかた

Windows 11 の PowerShell で確かめています。コマンドは、どれもこのリポジトリのフォルダで実行します。

## ソースを取ってくる

ゲームを動かすところ（`OpenGMK/`）と、窓・音のライブラリ（`forks/ramen/`、`forks/udon/`）は別のリポジトリで、サブモジュールとして入っています。

```powershell
git clone --recurse-submodules https://github.com/Elrn3/IWannaOpen
```

## 必要なもの

| もの | 使うところ | 確かめた版 |
|---|---|---|
| [Rust](https://rustup.rs/)（MSVC 用） | 全部 | `OpenGMK/` の中は 1.77（`rust-toolchain.toml` で自動で決まる）、アプリは 1.100.1 |
| Visual Studio Build Tools（C++ によるデスクトップ開発） | 全部 | 2022 |
| [CMake](https://cmake.org/download/) | Windows 版 | 4.5.1 |
| JDK | アプリ | 21 |
| Android SDK（platform-tools、platforms;android-36、build-tools;36.1.0、NDK 29） | アプリ | `%LOCALAPPDATA%\Android\Sdk`（ほかの場所なら `ANDROID_HOME`） |

JDK は、`tools\jdk-…` に置けばそれを使い、なければ `JAVA_HOME` のものを使います。CMake は PATH に入れておきます。アプリのビルドには、次の2つも要ります。

```powershell
rustup target add aarch64-linux-android x86_64-linux-android
```

```powershell
cargo install cargo-ndk --version 4.1.2 --locked
```

## アプリ

```powershell
.\android\build-apk.ps1
```

できあがりは `android\build\IWannaOpen-debug.apk` です（スマホ用の arm64 と、エミュレータ用の x86_64 の両方入り）。Gradle は使いません。

- エミュレータだけなら `-Abis x86_64`、スマホだけなら `-Abis arm64-v8a` で速くなります。Java だけ直したときは `-SkipNative` を付けます
- `-Profiling` を付けると、どの処理に時間がかかっているかを simpleperf（NDK に入っている）で測れる APK になります。関数の名前を残すだけで、速さはふつうの APK と同じです
- 署名は、その PC だけで使うテスト用の鍵（`android\debug.keystore`、自動で作られる）です。名前は「IWannaOpen (dev)」、パッケージ名は `io.github.elrn3.iwannaopen.dev` で、公開版とは別のアプリとして入ります
- 公開する版の作り方は [releasing.md](releasing.md) です

スマホやエミュレータに入れて試すには、[testing.md](testing.md) を見てください。

## Windows 版

開発とテストのためのものです（窓が1つ出て、ゲームが動くだけ）。

```powershell
cargo build --release -p gm8emulator --manifest-path .\OpenGMK\Cargo.toml
```

できあがりは `OpenGMK\target\release\gm8emulator.exe` です。`gm8emulator.exe ゲーム.exe` で動きます。スクリーンショットを撮りながら動かすスクリプトなどは [testing.md](testing.md) にあります。

コンパイラの警告が30個ほど出ますが、どれも、もとのプロジェクト（OpenGMK、ramen、udon）にあった所のものです。

フォルダの名前が長いと、音のライブラリ（libsoundio）のビルドが `MSB3491` などのエラーで失敗します（Windows のパスの長さの上限のため）。`C:\src\IWannaOpen` のような短い場所に置くか、環境変数 `CARGO_TARGET_DIR` に短い場所（`C:\t` など）を設定してください。

**信用できないゲームの DLL は動かさないでください。** Windows 版は、ゲームに付いている DLL を本当に読み込みます。`-DummyDlls`（環境変数 `GM8DEV_DUMMY_DLLS=1`）を付けると、アプリと同じように、DLL を一切動かさずに代わりの処理を使います。

## フォルダ構成

| フォルダ | 中身 |
|---|---|
| `android/app/` | アプリ（Java。外部のライブラリは使わない） |
| `android/native/` | アプリと OpenGMK をつなぐ Rust のライブラリ（`libiwannaopen.so`） |
| `android/archive/` | 圧縮ファイル（ZIP・7z・RAR）と自己解凍形式の exe（IExpress。中身は CAB）を取り出す Rust のクレート。形式の資料をもとに書いた（unRAR、7-Zip、libmspack のコードは使っていない） |
| `android/tests/` | アプリの、画面を使わない部分のテスト |
| `OpenGMK/` | ゲームを動かすところ。もとの OpenGMK に加えた変更は [opengmk-changes.md](opengmk-changes.md) |
| `OpenGMK/gmsdata/`、`OpenGMK/minipc/`、`OpenGMK/gmsref/` | このプロジェクトで足したクレート：GameMaker: Studio のデータを読む、YYC のゲームを動かす小さな PC 役、本物と比べるテスト |
| `forks/ramen/`、`forks/udon/` | 窓と音のライブラリ。Android への対応を足した |
| `scripts/` | テストのためのスクリプト |
| `tools/ssprobe/` | supersound.dll の動きを調べたプログラム（DLL は入っていない） |
| `docs/` | 文書 |

git に入れないもの：`testgames/`（テストに使うゲーム。各自が持っているものを置く。**公開・再配布しない**）、`results/`（テストの結果）、`tools/` の CMake と JDK。
