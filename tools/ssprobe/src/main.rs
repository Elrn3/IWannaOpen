//! Black-box probe of supersound.dll (32-bit): runs SS_ calls from a script file and prints what they return,
//! so a re-implementation can match the behaviour.
//! Usage: ssprobe <supersound.dll> <script.txt> <folder with the sounds>
//! The scripts here (t2.txt to t4.txt) use Title.ogg and Death.ogg from the Data\Music folder of i wanna sheep 100, and
//! probe2.txt to probe4.txt are what came out. Neither the DLL nor the sounds are in this repository.
//! Script lines (tab-separated; `$h` = handle from the last `load`, `$s` = handle saved with `save`):
//!   load <file> <stream>     SS_LoadSound, remembers the handle as $h
//!   save                     copies $h to $s
//!   0 <func>                 call with no arguments
//!   1 <func> <a>             call with one string argument
//!   2 <func> <a> <b>         call with two string arguments
//!   show [label]             prints playing/looping/paused/position/vol/pan/freq of $h
//!   sleep <ms>
//!   # comment

use std::{
    ffi::{c_char, c_void, CStr, CString},
    io::Write,
    thread::sleep,
    time::Duration,
};

#[link(name = "kernel32")]
extern "system" {
    fn LoadLibraryA(name: *const c_char) -> *mut c_void;
    fn GetProcAddress(module: *mut c_void, name: *const c_char) -> *mut c_void;
    fn GetLastError() -> u32;
    fn IsBadStringPtrA(p: *const c_char, max: usize) -> i32;
}

type F0 = extern "stdcall" fn() -> *const c_char;
type F1 = extern "stdcall" fn(*const c_char) -> *const c_char;
type F2 = extern "stdcall" fn(*const c_char, *const c_char) -> *const c_char;

struct Dll(*mut c_void);

impl Dll {
    fn sym(&self, name: &str) -> Option<*mut c_void> {
        let c = CString::new(name).unwrap();
        let p = unsafe { GetProcAddress(self.0, c.as_ptr()) };
        (!p.is_null()).then_some(p)
    }
    fn s(p: *const c_char) -> String {
        if (p as usize) < 0x10000 {
            return format!("<int {}>", p as usize)
        }
        if unsafe { IsBadStringPtrA(p, 256) } != 0 {
            return format!("<bad ptr {:p}>", p)
        }
        format!("{:?}", unsafe { CStr::from_ptr(p) }.to_string_lossy())
    }
    fn call(&self, name: &str, args: &[&str]) -> String {
        let Some(p) = self.sym(name) else { return format!("<no export {}>", name) };
        let c: Vec<CString> = args.iter().map(|a| CString::new(*a).unwrap()).collect();
        let r = unsafe {
            match c.len() {
                0 => std::mem::transmute::<_, F0>(p)(),
                1 => std::mem::transmute::<_, F1>(p)(c[0].as_ptr()),
                _ => std::mem::transmute::<_, F2>(p)(c[0].as_ptr(), c[1].as_ptr()),
            }
        };
        Self::s(r)
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let c = CString::new(args[1].as_str()).unwrap();
    let module = unsafe { LoadLibraryA(c.as_ptr()) };
    if module.is_null() {
        panic!("LoadLibrary failed: {}", unsafe { GetLastError() });
    }
    let d = Dll(module);
    let script = std::fs::read_to_string(&args[2]).unwrap();
    let (mut h, mut saved) = (String::new(), String::new());
    let out = std::io::stdout();
    for line in script.lines() {
        let line = line.trim_end();
        if line.is_empty() || line.starts_with('#') {
            continue
        }
        let parts: Vec<String> =
            line.split('\t').map(|p| p.replace("$h", &h).replace("$s", &saved)).collect();
        let p: Vec<&str> = parts.iter().map(|s| s.as_str()).collect();
        match p[0] {
            "load" => {
                let r = d.call("SS_LoadSound", &[&format!("{}\\{}", args[3], p[1]), p[2]]);
                println!("LoadSound({}, {}) = {}", p[1], p[2], r);
                h = r.trim_matches('"').to_string();
            },
            "save" => saved = h.clone(),
            "0" | "1" | "2" => println!("{}({}) = {}", p[1], p[2..].join(", "), d.call(p[1], &p[2..])),
            // (SS_GetSoundVol and SS_GetSoundBytesPerSecond end the process in this probe, so they're left out)
            "show" => println!(
                "  [{}] playing={} looping={} paused={} pos={} pan={} freq={}",
                p.get(1).unwrap_or(&""),
                d.call("SS_IsSoundPlaying", &[&h]),
                d.call("SS_IsSoundLooping", &[&h]),
                d.call("SS_IsSoundPaused", &[&h]),
                d.call("SS_GetSoundPosition", &[&h]),
                d.call("SS_GetSoundPan", &[&h]),
                d.call("SS_GetSoundFreq", &[&h]),
            ),
            // Mutes $h; stops the probe unless the DLL reports success, so nothing is heard
            "mute" => {
                let r = d.call("SS_SetSoundVol", &[&h, "-10000"]);
                println!("SetSoundVol(-10000) = {}", r);
                if r != "\"1\"" {
                    println!("mute not confirmed, stopping");
                    std::process::exit(1);
                }
            },
            "sleep" => sleep(Duration::from_millis(p[1].parse().unwrap())),
            // x87 control word: "fpu" prints it, "fpu 037F" sets it (this program's own maths uses SSE2)
            "fpu" => {
                if let Some(v) = p.get(1) {
                    let cw = u16::from_str_radix(v, 16).unwrap();
                    unsafe { std::arch::asm!("fldcw [{0}]", in(reg) &cw, options(nostack)) };
                }
                let mut cw: u16 = 0;
                unsafe { std::arch::asm!("fnstcw [{0}]", in(reg) &mut cw, options(nostack)) };
                println!("x87 control word = {:04X}", cw);
            },
            other => println!("?? unknown command {}", other),
        }
        out.lock().flush().unwrap();
    }
    println!("done");
}
