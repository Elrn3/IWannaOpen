//! Native side of the Android app.
//!
//! The Java side (`io.github.elrn3.iwannaopen.NativeBridge`) calls these functions. The game runs OpenGMK on its own
//! thread; the surface, touch buttons, keys and touches used as the mouse are passed on through ramen's Android
//! backend, which the emulator reads from.

use gm8emulator::{
    game::{
        dialogs::{self, Answer, Dialog},
        registry,
    },
    report,
};
use jni_sys::{
    jboolean, jbyteArray, jclass, jfloat, jfloatArray, jint, jlong, jobject, jsize, jstring, JNIEnv, JNI_FALSE, JNI_TRUE,
};
use ramen::{
    event::Event,
    input::{Key, MouseButton},
    platform::android as surface,
};
use std::{
    ffi::{c_void, CString},
    io::{BufRead, BufReader},
    os::{
        fd::{AsRawFd, FromRawFd},
        raw::{c_char, c_int},
    },
    panic::{self, AssertUnwindSafe},
    path::{Path, PathBuf},
    ptr, slice,
    sync::{
        atomic::{AtomicBool, AtomicI32, AtomicI64, Ordering},
        Condvar, Mutex,
    },
    time::{Duration, SystemTime},
};

#[link(name = "log")]
extern "C" {
    fn __android_log_write(prio: c_int, tag: *const c_char, text: *const c_char) -> c_int;
}

#[link(name = "android")]
extern "C" {
    fn ANativeWindow_fromSurface(env: *mut JNIEnv, surface: jobject) -> *mut c_void;
    fn ANativeWindow_release(window: *mut c_void);
}

const LOG_INFO: c_int = 4;
const LOG_ERROR: c_int = 6;

/// Status of the game thread: `RUNNING` until the game ends.
const RUNNING: i32 = -1;
const ENDED: i32 = 0;
const FAILED: i32 = 1;

static STARTED: AtomicBool = AtomicBool::new(false);
static STATUS: AtomicI32 = AtomicI32::new(RUNNING);
static MESSAGE: Mutex<String> = Mutex::new(String::new());

/// How long the UI thread waits for the game to let go of a surface that is going away.
const SURFACE_RELEASE_TIMEOUT: Duration = Duration::from_millis(1000);

fn log(priority: c_int, text: &str) {
    let text = CString::new(text.replace('\0', " ")).unwrap_or_default();
    unsafe { __android_log_write(priority, b"IWannaOpen\0".as_ptr().cast(), text.as_ptr()) };
}

/// Sends everything the emulator prints to stdout and stderr to logcat (Android discards them otherwise), and keeps the
/// last lines for bug reports.
fn redirect_stdio_to_logcat() {
    unsafe {
        let mut fds = [0; 2];
        if libc::pipe(fds.as_mut_ptr()) != 0 {
            return
        }
        libc::dup2(fds[1], 1);
        libc::dup2(fds[1], 2);
        libc::close(fds[1]);
        let reader = std::fs::File::from_raw_fd(fds[0]);
        let _ = std::thread::Builder::new().name("stdio-logcat".into()).spawn(move || {
            let mut reader = BufReader::new(reader);
            let mut line = Vec::new();
            loop {
                line.clear();
                match reader.read_until(b'\n', &mut line) {
                    Ok(0) | Err(_) => break,
                    Ok(_) => {
                        let line = String::from_utf8_lossy(&line);
                        log(LOG_INFO, line.trim_end());
                        report::log_line(line.trim_end());
                    },
                }
            }
        });
    }
}

unsafe fn jstring_to_string(env: *mut JNIEnv, s: jstring) -> Option<String> {
    if s.is_null() {
        return None
    }
    // As UTF-16 rather than JNI's "modified UTF-8", which isn't quite UTF-8 (e.g. for emoji typed into a dialog)
    let len = usize::try_from((**env).GetStringLength.unwrap()(env, s)).ok()?;
    let chars = (**env).GetStringChars.unwrap()(env, s, ptr::null_mut());
    if chars.is_null() {
        return None
    }
    let result = String::from_utf16_lossy(slice::from_raw_parts(chars, len));
    (**env).ReleaseStringChars.unwrap()(env, s, chars);
    Some(result)
}

unsafe fn new_jstring(env: *mut JNIEnv, text: &str) -> jstring {
    let utf16 = text.encode_utf16().collect::<Vec<u16>>();
    let Ok(len) = jsize::try_from(utf16.len()) else { return ptr::null_mut() };
    (**env).NewString.unwrap()(env, utf16.as_ptr(), len)
}

fn set_message(text: String) {
    *MESSAGE.lock().unwrap_or_else(|e| e.into_inner()) = text;
}

/// A pop-up box the game is waiting on (show_message, get_string...: see gm8emulator's game/dialogs.rs). GameActivity
/// looks for it (`nativeGetDialog`), shows it as an Android dialog and sends back the answer (`nativeAnswerDialog`).
struct PendingDialog {
    id: i64,
    dialog: Dialog,
    answer: Option<Answer>,
}

static DIALOG: Mutex<Option<PendingDialog>> = Mutex::new(None);
static DIALOG_ANSWERED: Condvar = Condvar::new();
static NEXT_DIALOG_ID: AtomicI64 = AtomicI64::new(1);
/// Set by `nativeQuit`: from then on boxes are closed straight away, so that nothing holds up the game quitting.
static QUITTING: AtomicBool = AtomicBool::new(false);

/// Shows a box for the game, on the game's thread: waits until the player has closed it, as GM8 does.
fn show_dialog(dialog: &Dialog) -> Answer {
    if QUITTING.load(Ordering::SeqCst) {
        return dialog.closed()
    }
    let id = NEXT_DIALOG_ID.fetch_add(1, Ordering::Relaxed);
    let mut pending = DIALOG.lock().unwrap_or_else(|e| e.into_inner());
    *pending = Some(PendingDialog { id, dialog: dialog.clone(), answer: None });
    loop {
        match pending.as_mut() {
            Some(waiting) if waiting.id == id => {
                if let Some(answer) = waiting.answer.take() {
                    *pending = None;
                    return answer
                }
            },
            // Taken away because the game is quitting
            _ => return dialog.closed(),
        }
        pending = DIALOG_ANSWERED.wait(pending).unwrap_or_else(|e| e.into_inner());
    }
}

/// Whether the game is waiting on a box. Presses don't reach the game meanwhile, as the box has the keys and touches,
/// as on Windows (GameActivity lets go of what was held when the box comes up). Releases still do.
fn waiting_on_dialog() -> bool {
    DIALOG.lock().unwrap_or_else(|e| e.into_inner()).is_some()
}

/// Test switches for the debug app (io.github.elrn3.iwannaopen.dev) only: `GM8DEV_NAME=value` lines in devtest.env,
/// next to registry.txt (see gm8emulator's devtest.rs for what they do). "\n" in a value starts a new line.
fn load_test_switches(cache_dir: &str, registry_file: Option<&Path>) {
    if !cache_dir.contains("/io.github.elrn3.iwannaopen.dev/") {
        return
    }
    let Some(file) = registry_file.and_then(Path::parent).map(|dir| dir.join("devtest.env")) else { return };
    let Ok(text) = std::fs::read_to_string(file) else { return };
    for (name, value) in text.lines().filter_map(|line| line.split_once('=')) {
        if name.starts_with("GM8DEV_") {
            log(LOG_INFO, &format!("test switch {}={}", name, value));
            std::env::set_var(name, value.replace("\\n", "\n"));
        }
    }
}

/// Starts the game in `exe_path` on its own thread. `cache_dir` is used as the temp folder, and `registry_file` keeps
/// what games write to the registry (see gm8emulator's game/registry.rs). Bug reports (see gm8emulator's report.rs) go
/// into the folder `report_dir`; `game_name` and the lines in `about`, about the app and the device, are for them, and
/// so are `unpacked`, when the game had been unpacked in milliseconds since 1970, or 0 if that isn't known, and
/// `known_saves`, the paths of files that are saves even if they're older, one on each line. `language` is the code of
/// the device's language, such as "ja-JP". Only works once per process.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeStart(
    env: *mut JNIEnv,
    _class: jclass,
    exe_path: jstring,
    cache_dir: jstring,
    registry_file: jstring,
    report_dir: jstring,
    game_name: jstring,
    about: jstring,
    unpacked: jlong,
    known_saves: jstring,
    language: jstring,
) -> jboolean {
    if STARTED.swap(true, Ordering::SeqCst) {
        return JNI_FALSE
    }
    let (Some(exe_path), Some(cache_dir)) = (jstring_to_string(env, exe_path), jstring_to_string(env, cache_dir)) else {
        return JNI_FALSE
    };
    let registry_file = jstring_to_string(env, registry_file).map(PathBuf::from);
    let game_name = jstring_to_string(env, game_name).unwrap_or_default();
    registry::set_game(&game_name);
    let reports = jstring_to_string(env, report_dir).map(|dir| report::Settings {
        dir: dir.into(),
        game: game_name,
        about: format!(
            "{}\nbuild: {}",
            jstring_to_string(env, about).unwrap_or_default().trim_end(),
            option_env!("IWANNAOPEN_BUILD").unwrap_or("?"),
        ),
        unpacked: u64::try_from(unpacked)
            .ok()
            .filter(|&ms| ms > 0)
            .map(|ms| SystemTime::UNIX_EPOCH + Duration::from_millis(ms)),
        known_saves: jstring_to_string(env, known_saves).unwrap_or_default().lines().map(PathBuf::from).collect(),
    });
    gm8emulator::gm82::core::set_language(&jstring_to_string(env, language).unwrap_or_default());
    redirect_stdio_to_logcat();
    // OpenGMK extracts DLLs and included files to the temp folder. Android's default (/data/local/tmp) isn't writable.
    std::env::set_var("TMPDIR", &cache_dir);
    dialogs::set_handler(show_dialog);
    load_test_switches(&cache_dir, registry_file.as_deref());

    log(LOG_INFO, &format!("starting {}", exe_path));
    let path = PathBuf::from(exe_path);
    let spawned = std::thread::Builder::new()
        .name("game".into())
        // GML scripts can recurse deeply and the interpreter recurses with them
        .stack_size(64 * 1024 * 1024)
        .spawn(move || {
            let result = std::panic::catch_unwind(move || gm8emulator::launch::play(&path, registry_file, reports));
            match result {
                Ok(Ok(())) => {
                    log(LOG_INFO, "game ended");
                    STATUS.store(ENDED, Ordering::SeqCst);
                },
                Ok(Err(e)) => {
                    log(LOG_ERROR, &e);
                    set_message(e);
                    STATUS.store(FAILED, Ordering::SeqCst);
                },
                Err(panic) => {
                    let text = panic
                        .downcast_ref::<String>()
                        .cloned()
                        .or_else(|| panic.downcast_ref::<&str>().map(|s| s.to_string()))
                        .unwrap_or_else(|| "unknown error".into());
                    log(LOG_ERROR, &format!("game crashed: {}", text));
                    report::save_without_game(&format!("the emulator crashed: {}", text));
                    set_message(text);
                    STATUS.store(FAILED, Ordering::SeqCst);
                },
            }
        });
    if let Err(e) = spawned {
        set_message(format!("could not start the game thread: {}", e));
        STATUS.store(FAILED, Ordering::SeqCst);
    }
    JNI_TRUE
}

/// The game's surface was created or changed size.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeSurfaceChanged(
    env: *mut JNIEnv,
    _class: jclass,
    java_surface: jobject,
    width: jint,
    height: jint,
) {
    let window = ANativeWindow_fromSurface(env, java_surface);
    if window.is_null() {
        return
    }
    let size = (width.clamp(1, u16::MAX.into()) as u16, height.clamp(1, u16::MAX.into()) as u16);
    if surface::surface().window == window {
        // Same window, only the size changed. Drop the extra reference fromSurface gave us.
        ANativeWindow_release(window);
        surface::set_window(window, size);
        return
    }
    let (old, generation) = surface::set_window(window, size);
    if !old.is_null() {
        surface::wait_renderer(generation, SURFACE_RELEASE_TIMEOUT);
        ANativeWindow_release(old);
    }
}

/// The game's surface is going away. The game must stop drawing into it before this returns.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeSurfaceDestroyed(
    _env: *mut JNIEnv,
    _class: jclass,
) {
    let size = surface::surface().size;
    let (old, generation) = surface::set_window(ptr::null_mut(), size);
    if !old.is_null() {
        if !surface::wait_renderer(generation, SURFACE_RELEASE_TIMEOUT) {
            log(LOG_INFO, "game did not release the surface in time");
        }
        ANativeWindow_release(old);
    }
}

/// The app went to the background (`true`) or came back (`false`).
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeSetPaused(
    _env: *mut JNIEnv,
    _class: jclass,
    paused: jboolean,
) {
    let paused = paused != JNI_FALSE;
    surface::set_paused(paused);
    udon::session::set_output_paused(paused);
}

/// A key (Windows virtual-key code, as GameMaker uses) was pressed or released.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeKey(
    _env: *mut JNIEnv,
    _class: jclass,
    vk: jint,
    down: jboolean,
) {
    let down = down != JNI_FALSE;
    if down && waiting_on_dialog() {
        return
    }
    if let Some(key) = vk_to_key(vk) {
        surface::push_event(if down { Event::KeyboardDown(key) } else { Event::KeyboardUp(key) });
    }
}

/// `nativeMouse` actions (see NativeBridge.java); anything else only moves the mouse.
const MOUSE_DOWN: jint = 1;
const MOUSE_UP: jint = 2;

/// A touch that works as the mouse: it moves to (x, y), in the surface's pixels, and the left button may be pressed
/// or released there. The emulator maps the position to the game's own pixels (see `Game::window_to_game`).
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeMouse(
    _env: *mut JNIEnv,
    _class: jclass,
    action: jint,
    x: jint,
    y: jint,
) {
    let position = (x.clamp(0, u16::MAX.into()) as u16, y.clamp(0, u16::MAX.into()) as u16);
    surface::push_event(Event::MouseMove(position));
    match action {
        MOUSE_DOWN if !waiting_on_dialog() => surface::push_event(Event::MouseDown(MouseButton::Left)),
        MOUSE_UP => surface::push_event(Event::MouseUp(MouseButton::Left)),
        _ => (),
    }
}

/// Whether a point on the surface, in its pixels, is on the game's picture rather than beside it
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeOnGame(
    _env: *mut JNIEnv,
    _class: jclass,
    x: jint,
    y: jint,
) -> jboolean {
    if gm8emulator::game::on_display(x, y) { JNI_TRUE } else { JNI_FALSE }
}

/// Quits the game the way players do on Windows: press Esc, then close the window. Many games quit on Esc and tidy up
/// first (e.g. delete a file that otherwise makes the next start carry on from the last save), and the window being
/// closed straight after ends the games that don't.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeQuit(
    _env: *mut JNIEnv,
    _class: jclass,
) {
    surface::push_event(Event::KeyboardDown(Key::Escape));
    surface::push_event(Event::KeyboardUp(Key::Escape));
    surface::push_event(Event::CloseRequest);
    // A game waiting on a pop-up box goes on as if it had been closed, so that it sees the above
    QUITTING.store(true, Ordering::SeqCst);
    if DIALOG.lock().unwrap_or_else(|e| e.into_inner()).take().is_some() {
        DIALOG_ANSWERED.notify_all();
    }
}

/// The pop-up box the game is waiting on, or null: its id, kind ("message", "buttons", "question", "text" or
/// "number"), text, three button labels (empty where there's no button) and default text, separated by NULs.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeGetDialog(
    env: *mut JNIEnv,
    _class: jclass,
) -> jstring {
    let pending = DIALOG.lock().unwrap_or_else(|e| e.into_inner());
    let Some(waiting) = pending.as_ref().filter(|waiting| waiting.answer.is_none()) else { return ptr::null_mut() };
    let none = [None, None, None];
    let numbers;
    let (kind, text, buttons, default) = match &waiting.dialog {
        Dialog::Message { text } => ("message", text, &none, ""),
        Dialog::Buttons { text, buttons } => ("buttons", text, buttons, ""),
        Dialog::MessageBox { text, buttons } => {
            numbers = buttons.map(|button| button.map(|number| number.to_string()));
            ("message_box", text, &numbers, "")
        },
        Dialog::Question { text } => ("question", text, &none, ""),
        Dialog::Input { text, default, number } => (if *number { "number" } else { "text" }, text, &none, default.as_str()),
    };
    let [b1, b2, b3] = buttons.each_ref().map(|button| button.as_deref().unwrap_or_default());
    let id = waiting.id.to_string();
    let fields: [&str; 7] = [&id, kind, text, b1, b2, b3, default];
    // NUL can't be in the fields themselves: the game's strings end at one
    new_jstring(env, &fields.map(|field| field.replace('\0', " ")).join("\0"))
}

/// The player closed the pop-up box `id` with the button `button` (counting from 1; 0 if it was closed without one),
/// having typed `text` into it.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeAnswerDialog(
    env: *mut JNIEnv,
    _class: jclass,
    id: jlong,
    button: jint,
    text: jstring,
) {
    let text = jstring_to_string(env, text).unwrap_or_default();
    let mut pending = DIALOG.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(waiting) = pending.as_mut().filter(|waiting| waiting.id == id && waiting.answer.is_none()) {
        waiting.answer = Some(Answer { button: button.clamp(0, 3) as u8, text });
        DIALOG_ANSWERED.notify_all();
    }
}

/// How long a bug report waits for the game to be done with its frame. A game that takes longer hangs.
const REPORT_WAIT: Duration = Duration::from_secs(4);

/// Saves a bug report (see gm8emulator's report.rs), once the game is done with the frame it's on. If it doesn't get
/// there, the report is saved without the state the game is in.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeSaveReport(
    _env: *mut JNIEnv,
    _class: jclass,
) {
    report::request();
    let _ = std::thread::Builder::new().name("report-wait".into()).spawn(|| {
        std::thread::sleep(REPORT_WAIT);
        report::stop_waiting("the game didn't get to the end of its frame");
    });
}

/// The folder of a bug report that was saved, or "!" and why it couldn't be, once for each. Null if there's no news.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeTakeReport(
    env: *mut JNIEnv,
    _class: jclass,
) -> jstring {
    match report::take_saved() {
        Some(Ok(path)) => new_jstring(env, &path.to_string_lossy()),
        Some(Err(why)) => new_jstring(env, &format!("!{}", why)),
        None => ptr::null_mut(),
    }
}

/// -1 while the game is running, 0 when it ended normally, 1 when it failed (see `nativeGetMessage`).
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeGetStatus(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jint {
    STATUS.load(Ordering::SeqCst)
}

/// After the game ended: the exe of another game that it started to take over from it, or null.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeTakeNextGame(
    env: *mut JNIEnv,
    _class: jclass,
) -> jstring {
    let Some(next) = gm8emulator::launch::take_next_game() else { return ptr::null_mut() };
    if !next.args.is_empty() {
        // Only the exe is passed on (games that take over haven't needed their arguments so far)
        log(LOG_INFO, &format!("next game's arguments left out: {:?}", next.args));
    }
    let Ok(text) = CString::new(next.path.to_string_lossy().into_owned()) else { return ptr::null_mut() };
    (**env).NewStringUTF.unwrap()(env, text.as_ptr())
}

/// The error message if the game failed.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeGetMessage(
    env: *mut JNIEnv,
    _class: jclass,
) -> jstring {
    let text = MESSAGE.lock().unwrap_or_else(|e| e.into_inner()).clone();
    let text = CString::new(text.replace('\0', " ")).unwrap_or_default();
    (**env).NewStringUTF.unwrap()(env, text.as_ptr())
}

/// A whole file mapped into memory copy-on-write: it can be written to, but the changes never reach the file.
/// Only the parts that are read get loaded, so looking at a few places in a large exe is cheap.
struct MappedFile {
    data: *mut c_void,
    len: usize,
}

impl MappedFile {
    /// None if the file can't be opened or mapped. Empty files can't be mapped either.
    fn open(path: &str) -> Option<Self> {
        let file = std::fs::File::open(path).ok()?;
        let len = usize::try_from(file.metadata().ok()?.len()).ok().filter(|&len| len > 0)?;
        let data = unsafe {
            libc::mmap(ptr::null_mut(), len, libc::PROT_READ | libc::PROT_WRITE, libc::MAP_PRIVATE, file.as_raw_fd(), 0)
        };
        // The mapping stays valid after the file is closed
        if data == libc::MAP_FAILED { None } else { Some(Self { data, len }) }
    }

    fn bytes(&mut self) -> &mut [u8] {
        unsafe { slice::from_raw_parts_mut(self.data.cast(), self.len) }
    }
}

impl Drop for MappedFile {
    fn drop(&mut self) {
        unsafe { libc::munmap(self.data, self.len) };
    }
}

/// Looks at an exe for the game list, without loading the game: whether it's a game OpenGMK can open, and its icon.
/// Returns null if the file couldn't be read. Otherwise the first byte is 1 for a game it can open, 0 for an exe that
/// isn't a game, or for a GameMaker: Studio game it can't open yet, why not: 2 built with YYC for another processor
/// than usual, 3 made with GameMaker Studio 2 or later, 4 made with an early GameMaker: Studio; or 5 for a
/// self-extractor. The rest is the exe's icon as an .ico file (nothing if it has none).
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeInspectExe(
    env: *mut JNIEnv,
    _class: jclass,
    exe_path: jstring,
) -> jbyteArray {
    let Some(path) = jstring_to_string(env, exe_path) else { return ptr::null_mut() };
    let (info, kind) = if std::fs::metadata(&path).map_or(false, |metadata| metadata.len() == 0) {
        // Can't be mapped, and certainly isn't a game
        (gm8exe::reader::ExeInfo { is_game: false, icon: None }, 0)
    } else {
        let Some(mut file) = MappedFile::open(&path) else { return ptr::null_mut() };
        // A broken exe could make the reader panic; that only means we can't tell
        match panic::catch_unwind(AssertUnwindSafe(|| {
            let info = gm8exe::reader::inspect_exe(file.bytes());
            if info.is_game {
                return (info, 1)
            }
            // A GameMaker: Studio game (its data next to the exe, or built in)?
            use gm8emulator::gms::{support, Support};
            let exe = Path::new(&path);
            let kind = match support(exe, file.bytes()) {
                // Packed into an IExpress self-extractor, which has to be unpacked first
                None if self_extractor_size(&path).is_some() => 5,
                None => 0,
                Some(Support::Plays) => 1,
                // Played by running the exe itself (see gm8emulator's pc.rs)
                Some(Support::Yyc) if gm8emulator::pc::is_game(exe, file.bytes()) => 1,
                Some(Support::Yyc) => 2,
                Some(Support::Newer) => 3,
                Some(Support::Older) => 4,
            };
            (info, kind)
        })) {
            Ok(info) => info,
            Err(_) => return ptr::null_mut(),
        }
    };
    let mut result = Vec::with_capacity(1 + info.icon.as_ref().map_or(0, Vec::len));
    result.push(kind);
    result.extend_from_slice(info.icon.as_deref().unwrap_or_default());
    let Ok(len) = jsize::try_from(result.len()) else { return ptr::null_mut() };
    let array = (**env).NewByteArray.unwrap()(env, len);
    if !array.is_null() {
        (**env).SetByteArrayRegion.unwrap()(env, array, 0, len, result.as_ptr().cast());
    }
    array
}

/// A pinch or drag while zooming: scales the game's picture by `factor` around the point (`fx`, `fy`) of the
/// surface, then moves it by (`dx`, `dy`) pixels (see gm8emulator's zoom.rs). Shown even while the game is paused.
#[no_mangle]
pub extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeZoom(
    _env: *mut JNIEnv,
    _class: jclass,
    factor: jfloat,
    fx: jfloat,
    fy: jfloat,
    dx: jfloat,
    dy: jfloat,
) {
    gm8emulator::zoom::change(factor, fx, fy, dx, dy);
}

/// Zooms in just enough for the picture to fill the screen
#[no_mangle]
pub extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeZoomFill(_env: *mut JNIEnv, _class: jclass) {
    gm8emulator::zoom::fill();
}

/// The zoom, to keep: how many times bigger than fitted to the screen, and the point of the picture (0 to 1 across
/// and down) in the middle
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeGetZoom(
    env: *mut JNIEnv,
    _class: jclass,
) -> jfloatArray {
    let (scale, cx, cy) = gm8emulator::zoom::get();
    let values = [scale, cx, cy];
    let array = (**env).NewFloatArray.unwrap()(env, 3);
    if !array.is_null() {
        (**env).SetFloatArrayRegion.unwrap()(env, array, 0, 3, values.as_ptr());
    }
    array
}

/// Sets a zoom that `nativeGetZoom` gave
#[no_mangle]
pub extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeSetZoom(
    _env: *mut JNIEnv,
    _class: jclass,
    scale: jfloat,
    cx: jfloat,
    cy: jfloat,
) {
    gm8emulator::zoom::set(scale, cx, cy);
}

/// How far the import that's running has got (there's one at a time: the import button waits for it)
static EXTRACT: iwannaopen_archive::Progress = iwannaopen_archive::Progress::new();

/// Unpacks a downloaded archive (ZIP, 7z or RAR) into the folder `target`, for the import button. Takes over `fd`,
/// which it closes. Returns when done, so it's called off the UI thread, with null, or why it failed (see
/// `why_not_extracted`). `cache_dir` is where an archive that can't be read at random places (one that comes as a
/// pipe) is copied to first.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeExtract(
    env: *mut JNIEnv,
    _class: jclass,
    fd: jint,
    target: jstring,
    cache_dir: jstring,
) -> jstring {
    let file = std::fs::File::from_raw_fd(fd);
    let (Some(target), Some(cache_dir)) = (jstring_to_string(env, target), jstring_to_string(env, cache_dir)) else {
        return new_jstring(env, "io")
    };
    EXTRACT.done.store(0, Ordering::Relaxed);
    EXTRACT.total.store(0, Ordering::Relaxed);
    EXTRACT.cancel.store(false, Ordering::Relaxed);
    // A damaged archive could make a decoder panic, which mustn't take the game list down with it
    let message = match panic::catch_unwind(AssertUnwindSafe(|| extract_archive(file, &target, &cache_dir))) {
        Ok(Ok(0)) => Some("empty".to_owned()),
        Ok(Ok(_)) => None,
        Ok(Err(e)) => Some(why_not_extracted(&e)),
        Err(_) => Some("damaged\nthe reader gave up".to_owned()),
    };
    match message {
        Some(message) => new_jstring(env, &message),
        None => ptr::null_mut(),
    }
}

/// Why unpacking failed, for the app to say in its own language (see Problem.java): a word for the kind of reason and,
/// if there's more to know, that in English on a second line
fn why_not_extracted(e: &iwannaopen_archive::Error) -> String {
    use iwannaopen_archive::Error;
    /// "No space left on device"
    const ENOSPC: i32 = 28;
    match e {
        Error::NotArchive => "not_archive".into(),
        Error::Password => "password".into(),
        Error::MultiVolume => "parts".into(),
        Error::Unsupported(what) => format!("unsupported\n{}", what),
        Error::Corrupt(what) => format!("damaged\n{}", what),
        Error::Io(e) if e.raw_os_error() == Some(ENOSPC) => "full".into(),
        Error::Io(e) if e.kind() == std::io::ErrorKind::OutOfMemory => "memory".into(),
        Error::Io(e) => format!("io\n{}", e),
        Error::Cancelled => "stopped".into(),
    }
}

/// What `nativeExtract` does: unpacks the archive, then any IExpress self-extractors that were in it
fn extract_archive(file: std::fs::File, target: &str, cache_dir: &str) -> Result<usize, iwannaopen_archive::Error> {
    let files = extract_one(file, target, cache_dir)?;
    iwannaopen_archive::unpack_self_extractors(std::path::Path::new(target), &EXTRACT)?;
    Ok(files)
}

fn extract_one(mut file: std::fs::File, target: &str, cache_dir: &str) -> Result<usize, iwannaopen_archive::Error> {
    use std::io::{Read, Seek, SeekFrom, Write};
    let target = std::path::Path::new(target);
    // Archives are read at random places. Files from the phone's storage can be; one from a cloud drive or another
    // app may come as a pipe, which can only be read from start to end: that one is copied to a file first.
    if file.metadata().map_or(false, |m| m.is_file()) && file.seek(SeekFrom::End(0)).is_ok() {
        return iwannaopen_archive::extract(&file, target, &EXTRACT)
    }
    let temp = std::path::Path::new(cache_dir).join("import.tmp");
    let result = (|| {
        let mut copy = std::fs::OpenOptions::new().read(true).write(true).create(true).truncate(true).open(&temp)?;
        let mut buf = vec![0u8; 1 << 16];
        loop {
            if EXTRACT.cancel.load(Ordering::Relaxed) {
                return Err(iwannaopen_archive::Error::Cancelled)
            }
            let n = match file.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => n,
                Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(e) => return Err(e.into()),
            };
            copy.write_all(&buf[..n])?;
        }
        iwannaopen_archive::extract(&copy, target, &EXTRACT)
    })();
    let _ = std::fs::remove_file(&temp);
    result
}

/// How much an IExpress self-extracting exe holds, if it's one
fn self_extractor_size(path: &str) -> Option<u64> {
    let file = std::fs::File::open(path).ok()?;
    let files = iwannaopen_archive::self_extractor(&file).ok()??;
    Some(files.iter().map(|(_, size)| size).sum())
}

/// How many bytes the IExpress self-extracting exe `exe_path` holds, or -1 if it isn't one
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeSelfExtractorSize(
    env: *mut JNIEnv,
    _class: jclass,
    exe_path: jstring,
) -> jlong {
    let Some(path) = jstring_to_string(env, exe_path) else { return -1 };
    match panic::catch_unwind(|| self_extractor_size(&path)) {
        Ok(Some(size)) => size.min(i64::MAX as u64) as jlong,
        _ => -1,
    }
}

/// How far `nativeExtract` has got, in thousandths, or -1 while that isn't known yet
#[no_mangle]
pub extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeExtractProgress(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jint {
    let total = EXTRACT.total.load(Ordering::Relaxed);
    if total == 0 {
        return -1
    }
    (EXTRACT.done.load(Ordering::Relaxed).min(total) as f64 * 1000.0 / total as f64) as jint
}

/// Stops `nativeExtract`, which then returns soon after, saying so
#[no_mangle]
pub extern "system" fn Java_io_github_elrn3_iwannaopen_NativeBridge_nativeExtractCancel(
    _env: *mut JNIEnv,
    _class: jclass,
) {
    EXTRACT.cancel.store(true, Ordering::Relaxed);
}

/// Maps a Windows virtual-key code to the key a desktop keyboard would report for it.
fn vk_to_key(vk: jint) -> Option<Key> {
    const LETTERS: [Key; 26] = [
        Key::A, Key::B, Key::C, Key::D, Key::E, Key::F, Key::G, Key::H, Key::I, Key::J, Key::K, Key::L, Key::M,
        Key::N, Key::O, Key::P, Key::Q, Key::R, Key::S, Key::T, Key::U, Key::V, Key::W, Key::X, Key::Y, Key::Z,
    ];
    const DIGITS: [Key; 10] = [
        Key::Alpha0, Key::Alpha1, Key::Alpha2, Key::Alpha3, Key::Alpha4,
        Key::Alpha5, Key::Alpha6, Key::Alpha7, Key::Alpha8, Key::Alpha9,
    ];
    const KEYPAD: [Key; 10] = [
        Key::Keypad0, Key::Keypad1, Key::Keypad2, Key::Keypad3, Key::Keypad4,
        Key::Keypad5, Key::Keypad6, Key::Keypad7, Key::Keypad8, Key::Keypad9,
    ];
    const FKEYS: [Key; 12] =
        [Key::F1, Key::F2, Key::F3, Key::F4, Key::F5, Key::F6, Key::F7, Key::F8, Key::F9, Key::F10, Key::F11, Key::F12];
    Some(match vk {
        8 => Key::Backspace,
        9 => Key::Tab,
        13 => Key::Return,
        16 | 160 => Key::LeftShift,
        161 => Key::RightShift,
        17 | 162 => Key::LeftControl,
        163 => Key::RightControl,
        18 | 164 => Key::LeftAlt,
        165 => Key::RightAlt,
        19 => Key::Pause,
        20 => Key::CapsLock,
        27 => Key::Escape,
        32 => Key::Space,
        33 => Key::PageUp,
        34 => Key::PageDown,
        35 => Key::End,
        36 => Key::Home,
        37 => Key::LeftArrow,
        38 => Key::UpArrow,
        39 => Key::RightArrow,
        40 => Key::DownArrow,
        45 => Key::Insert,
        46 => Key::Delete,
        48..=57 => DIGITS[(vk - 48) as usize],
        65..=90 => LETTERS[(vk - 65) as usize],
        96..=105 => KEYPAD[(vk - 96) as usize],
        112..=123 => FKEYS[(vk - 112) as usize],
        _ => return None,
    })
}
