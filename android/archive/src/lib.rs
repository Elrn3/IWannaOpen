//! Unpacks the archives games are shared in (ZIP, 7z, RAR, and the CAB inside IExpress self-extracting exes) for
//! the app.
//!
//! Written for IWannaOpen from the formats' public descriptions (PKWARE's APPNOTE for ZIP, 7-Zip's 7zFormat.txt and
//! Igor Pavlov's public-domain LZMA specification for 7z, RARLAB's technical notes for RAR, Microsoft's open
//! specifications for CAB and LZX) and checked against real archives. No code is taken from other archivers.
//!
//! Everything is read from the file at fixed positions, never by seeking a shared cursor, so several streams of one
//! archive (7z's BCJ2 reads four at once) can be read side by side.

use std::{
    fmt,
    fs::{self, File},
    io::{self, BufReader, BufWriter, Read, Write},
    path::{Path, PathBuf},
    sync::atomic::{AtomicBool, AtomicU64, Ordering},
};

mod bcj;
mod bits;
mod cab;
mod lzx;
mod lzma;
mod names;
mod ppmd;
mod rar;
mod rar29;
mod rar50;
pub mod sevenz;
mod zip;

/// How far an extraction has got, for the app to show while it runs (read from another thread)
#[derive(Default)]
pub struct Progress {
    /// Bytes written so far
    pub done: AtomicU64,
    /// Bytes there are to write in all, once the archive's index has been read (0 until then)
    pub total: AtomicU64,
    /// Set from another thread to stop: the extraction then fails with `Error::Cancelled`
    pub cancel: AtomicBool,
}

impl Progress {
    pub const fn new() -> Self {
        Progress { done: AtomicU64::new(0), total: AtomicU64::new(0), cancel: AtomicBool::new(false) }
    }
}

#[derive(Debug)]
pub enum Error {
    /// Not a ZIP, 7z, RAR or CAB archive or an IExpress exe (or so damaged its index can't be found)
    NotArchive,
    /// The archive or a file in it is encrypted
    Password,
    /// Split into several files (.part1.rar, .7z.001 and so on); only whole archives can be read
    MultiVolume,
    /// A compression method that isn't supported, by name
    Unsupported(String),
    /// The data is damaged: what was wrong, and the file it was in if known
    Corrupt(String),
    Io(io::Error),
    /// Stopped through `Progress::cancel`
    Cancelled,
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::NotArchive => write!(f, "not a ZIP, 7z, RAR or self-extracting exe, or damaged"),
            Error::Password => write!(f, "protected by a password"),
            Error::MultiVolume => write!(f, "split into several files"),
            Error::Unsupported(what) => write!(f, "packed in a way that isn't supported: {}", what),
            Error::Corrupt(what) => write!(f, "damaged: {}", what),
            Error::Io(e) => write!(f, "{}", e),
            Error::Cancelled => write!(f, "stopped"),
        }
    }
}

impl std::error::Error for Error {}

impl From<io::Error> for Error {
    fn from(e: io::Error) -> Self {
        // Decoders report damaged data as InvalidData errors carrying an `Error::Corrupt` message
        if e.kind() == io::ErrorKind::InvalidData {
            return Error::Corrupt(e.to_string())
        }
        if e.kind() == io::ErrorKind::Unsupported {
            return Error::Unsupported(e.to_string())
        }
        if e.kind() == io::ErrorKind::UnexpectedEof {
            return Error::Corrupt("it ends too early".into())
        }
        Error::Io(e)
    }
}

pub(crate) fn corrupt(what: impl Into<String>) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, what.into())
}

/// Unpacks the archive in `file` into the folder `target` (made if needed). Returns how many files were written.
pub fn extract(file: &File, target: &Path, progress: &Progress) -> Result<usize, Error> {
    let mut signature = [0u8; 8];
    let n = read_at(file, &mut signature, 0)?;
    let signature = &signature[..n];
    let mut out = Output::new(target, progress)?;
    if signature.starts_with(b"7z\xBC\xAF\x27\x1C") {
        sevenz::extract(file, &mut out)?;
    } else if signature.starts_with(b"Rar!\x1A\x07\x00") {
        rar::extract(file, &mut out, rar::Version::Rar4)?;
    } else if signature.starts_with(b"Rar!\x1A\x07\x01\x00") {
        rar::extract(file, &mut out, rar::Version::Rar5)?;
    } else if signature.starts_with(b"MSCF") {
        cab::extract(file, 0, file.metadata()?.len(), &mut out)?;
    } else if let Some((pos, len)) = cab::find_in_exe(file)? {
        cab::extract(file, pos, len, &mut out)?;
    } else {
        // Also self-extracting ZIPs, whose exe part is in front of an ordinary ZIP
        zip::extract(file, &mut out)?;
    }
    Ok(out.files)
}

/// If `file` is an IExpress self-extracting exe, the files it holds (names and sizes), which `extract` unpacks
pub fn self_extractor(file: &File) -> Result<Option<Vec<(String, u64)>>, Error> {
    match cab::find_in_exe(file)? {
        Some((pos, len)) => cab::list(file, pos, len).map(Some),
        None => Ok(None),
    }
}

/// A folder for unpacking `exe` into, next to it and named after it, that doesn't exist yet ("Name", else
/// "Name (2)" and so on)
pub fn folder_for(exe: &Path) -> PathBuf {
    let parent = exe.parent().unwrap_or(Path::new("."));
    let stem = exe.file_stem().map_or_else(|| "game".into(), |s| s.to_string_lossy().into_owned());
    let mut folder = parent.join(&stem);
    let mut n = 2;
    while folder.exists() {
        folder = parent.join(format!("{} ({})", stem, n));
        n += 1;
    }
    folder
}

/// Unpacks the IExpress self-extracting exes among the files `extract` has just put in `folder`, each into a folder
/// next to it (see `folder_for`), and deletes the exe once that has worked: on Windows such an exe unpacks the game
/// into a temporary folder each time and runs it there, which can't be done here. An exe that can't be unpacked is
/// left as it is. Returns how many were unpacked.
pub fn unpack_self_extractors(folder: &Path, progress: &Progress) -> Result<usize, Error> {
    fn exes(dir: &Path, depth: u32, out: &mut Vec<PathBuf>) {
        let Ok(list) = fs::read_dir(dir) else { return };
        for entry in list.flatten() {
            let path = entry.path();
            let Ok(kind) = entry.file_type() else { continue };
            if kind.is_dir() && depth < 4 {
                exes(&path, depth + 1, out);
            } else if kind.is_file() && path.extension().map_or(false, |e| e.eq_ignore_ascii_case("exe")) {
                out.push(path);
            }
        }
    }
    let mut found = Vec::new();
    exes(folder, 0, &mut found);
    found.sort();
    let mut unpacked = 0;
    for exe in found {
        let file = File::open(&exe)?;
        let Some((pos, len)) = cab::find_in_exe(&file)? else { continue };
        let target = folder_for(&exe);
        progress.done.store(0, Ordering::Relaxed);
        let result = Output::new(&target, progress).map_err(Error::from).and_then(|mut out| cab::extract(&file, pos, len, &mut out));
        drop(file);
        match result {
            Ok(()) => {
                fs::remove_file(&exe)?;
                unpacked += 1;
            },
            Err(e) => {
                let _ = fs::remove_dir_all(&target);
                if matches!(e, Error::Cancelled) {
                    return Err(e)
                }
            },
        }
    }
    Ok(unpacked)
}

/// Reads at an absolute position in the file, without moving any shared cursor that matters
pub(crate) fn read_at(file: &File, buf: &mut [u8], pos: u64) -> io::Result<usize> {
    loop {
        #[cfg(unix)]
        let result = std::os::unix::fs::FileExt::read_at(file, buf, pos);
        #[cfg(windows)]
        let result = std::os::windows::fs::FileExt::seek_read(file, buf, pos);
        match result {
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            other => return other,
        }
    }
}

pub(crate) fn read_exact_at(file: &File, buf: &mut [u8], mut pos: u64) -> io::Result<()> {
    let mut done = 0;
    while done < buf.len() {
        let n = read_at(file, &mut buf[done..], pos)?;
        if n == 0 {
            return Err(io::ErrorKind::UnexpectedEof.into())
        }
        done += n;
        pos += n as u64;
    }
    Ok(())
}

/// A part of the file, from `pos` to `end`, as a stream
pub(crate) struct Part<'f> {
    file: &'f File,
    pos: u64,
    end: u64,
}

impl<'f> Part<'f> {
    pub fn new(file: &'f File, pos: u64, len: u64) -> Self {
        Part { file, pos, end: pos.saturating_add(len) }
    }

    pub fn buffered(file: &'f File, pos: u64, len: u64) -> BufReader<Self> {
        BufReader::with_capacity(1 << 16, Self::new(file, pos, len))
    }
}

impl Read for Part<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let max = (self.end - self.pos).min(buf.len() as u64) as usize;
        if max == 0 {
            return Ok(0)
        }
        let n = read_at(self.file, &mut buf[..max], self.pos)?;
        self.pos += n as u64;
        Ok(n)
    }
}

/// Where the files go: makes safe paths inside the target folder and counts what is written
pub(crate) struct Output<'p> {
    root: PathBuf,
    progress: &'p Progress,
    pub files: usize,
}

impl<'p> Output<'p> {
    fn new(root: &Path, progress: &'p Progress) -> io::Result<Self> {
        fs::create_dir_all(root)?;
        Ok(Output { root: root.to_path_buf(), progress, files: 0 })
    }

    pub fn set_total(&self, total: u64) {
        self.progress.total.store(total, Ordering::Relaxed);
    }

    /// The path for a name from the archive, which may use either slash. Names that would leave the folder ("..",
    /// a drive or a leading slash) are kept inside it, and characters Windows wouldn't allow in a name are replaced,
    /// as Android's shared storage may refuse them too. `None` if nothing is left of the name.
    fn path(&self, name: &str) -> Option<PathBuf> {
        let mut path = self.root.clone();
        let mut any = false;
        // What macOS adds to the archives it makes isn't part of the game
        if name.split(|c| c == '/' || c == '\\').any(|part| part == "__MACOSX" || part == ".DS_Store") {
            return None
        }
        for part in name.split(|c| c == '/' || c == '\\') {
            let part: String =
                part.chars().map(|c| if c < ' ' || "<>:\"|?*".contains(c) { '_' } else { c }).collect();
            let part = part.trim_end_matches([' ', '.']);
            if part.is_empty() || part == "." || part == ".." {
                continue
            }
            path.push(part);
            any = true;
        }
        any.then_some(path)
    }

    pub fn dir(&mut self, name: &str) -> io::Result<()> {
        if let Some(path) = self.path(name) {
            fs::create_dir_all(path)?;
        }
        Ok(())
    }

    /// Writes one file from `data`, which must give exactly `size` bytes; checks them against `crc` if known
    pub fn file(&mut self, name: &str, data: &mut dyn Read, size: u64, crc: Option<u32>) -> Result<(), Error> {
        let path = self.path(name);
        let mut sink: Box<dyn Write> = match &path {
            Some(path) => {
                if let Some(parent) = path.parent() {
                    fs::create_dir_all(parent)?;
                }
                Box::new(BufWriter::with_capacity(1 << 16, File::create(path)?))
            },
            None => Box::new(io::sink()),
        };
        let mut hasher = crc32fast::Hasher::new();
        let mut buf = vec![0u8; 1 << 16];
        let mut left = size;
        while left > 0 {
            if self.progress.cancel.load(Ordering::Relaxed) {
                return Err(Error::Cancelled)
            }
            let want = left.min(buf.len() as u64) as usize;
            let n = data.read(&mut buf[..want]).map_err(|e| with_name(e, name))?;
            if n == 0 {
                return Err(Error::Corrupt(format!("{}: it ends too early", name)))
            }
            hasher.update(&buf[..n]);
            sink.write_all(&buf[..n])?;
            left -= n as u64;
            self.progress.done.fetch_add(n as u64, Ordering::Relaxed);
        }
        sink.flush()?;
        if let Some(expected) = crc {
            if hasher.finalize() != expected {
                return Err(Error::Corrupt(format!("{}: wrong checksum", name)))
            }
        }
        if path.is_some() {
            self.files += 1;
        }
        Ok(())
    }
}

/// Puts the file's name into an error about damaged data
fn with_name(e: io::Error, name: &str) -> Error {
    match Error::from(e) {
        Error::Corrupt(what) => Error::Corrupt(format!("{}: {}", name, what)),
        other => other,
    }
}

/// Reads bytes one at a time from a stream, quickly (the decoders' input)
pub(crate) struct ByteIn<R> {
    inner: R,
    buf: Box<[u8]>,
    pos: usize,
    len: usize,
    /// Bytes taken so far
    pub taken: u64,
}

impl<R: Read> ByteIn<R> {
    pub fn new(inner: R) -> Self {
        ByteIn { inner, buf: vec![0; 1 << 16].into_boxed_slice(), pos: 0, len: 0, taken: 0 }
    }

    #[inline]
    pub fn byte(&mut self) -> io::Result<u8> {
        if self.pos == self.len {
            self.fill()?;
        }
        let b = self.buf[self.pos];
        self.pos += 1;
        self.taken += 1;
        Ok(b)
    }

    /// The next byte, or `None` at the end of the stream
    #[inline]
    pub fn try_byte(&mut self) -> io::Result<Option<u8>> {
        if self.pos == self.len {
            match self.inner.read(&mut self.buf) {
                Ok(0) => return Ok(None),
                Ok(n) => {
                    self.pos = 0;
                    self.len = n;
                },
                Err(e) if e.kind() == io::ErrorKind::Interrupted => return self.try_byte(),
                Err(e) => return Err(e),
            }
        }
        self.byte().map(Some)
    }

    #[cold]
    fn fill(&mut self) -> io::Result<()> {
        loop {
            match self.inner.read(&mut self.buf) {
                Ok(0) => return Err(io::ErrorKind::UnexpectedEof.into()),
                Ok(n) => {
                    self.pos = 0;
                    self.len = n;
                    return Ok(())
                },
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(e) => return Err(e),
            }
        }
    }

    /// Copies `out.len()` bytes as they are
    pub fn read_into(&mut self, out: &mut [u8]) -> io::Result<()> {
        let mut done = 0;
        while done < out.len() {
            if self.pos == self.len {
                self.fill()?;
            }
            let n = (self.len - self.pos).min(out.len() - done);
            out[done..done + n].copy_from_slice(&self.buf[self.pos..self.pos + n]);
            self.pos += n;
            done += n;
            self.taken += n as u64;
        }
        Ok(())
    }
}

/// The last bytes a decoder wrote, which its matches copy from, and which the reader of its output takes from
pub(crate) struct Window {
    buf: Box<[u8]>,
    /// Where the next byte goes
    pos: usize,
    /// Bytes written in all
    pub total: u64,
    /// Bytes handed to the reader in all
    pub taken: u64,
}

impl Window {
    /// A window of `size` bytes; fails cleanly, rather than aborting, if there isn't the memory for it
    pub fn try_new(size: u64) -> io::Result<Self> {
        let size = usize::try_from(size.max(1)).map_err(|_| io::Error::new(io::ErrorKind::OutOfMemory, "not enough memory"))?;
        let mut buf = Vec::new();
        buf.try_reserve_exact(size).map_err(|_| io::Error::new(io::ErrorKind::OutOfMemory, "not enough memory"))?;
        buf.resize(size, 0);
        Ok(Window { buf: buf.into_boxed_slice(), pos: 0, total: 0, taken: 0 })
    }

    /// Forgets everything written (for a new, unrelated stream)
    pub fn reset(&mut self) {
        self.pos = 0;
        self.total = 0;
        self.taken = 0;
    }

    /// Copies out the bytes at positions `start..start + out.len()` counted from the first byte ever written,
    /// which must still be in the window
    pub fn read_abs(&self, start: u64, out: &mut [u8]) {
        let cap = self.buf.len();
        let at = (start % cap as u64) as usize;
        let first = out.len().min(cap - at);
        out[..first].copy_from_slice(&self.buf[at..at + first]);
        let rest = out.len() - first;
        out[first..].copy_from_slice(&self.buf[..rest]);
    }

    pub fn capacity(&self) -> usize {
        self.buf.len()
    }

    #[inline]
    pub fn put(&mut self, b: u8) {
        self.buf[self.pos] = b;
        self.pos += 1;
        if self.pos == self.buf.len() {
            self.pos = 0;
        }
        self.total += 1;
    }

    /// The byte `dist` bytes back (1 is the last one written)
    #[inline]
    pub fn get(&self, dist: usize) -> u8 {
        let i = if self.pos >= dist { self.pos - dist } else { self.buf.len() + self.pos - dist };
        self.buf[i]
    }

    /// Whether a match may reach `dist` bytes back
    #[inline]
    pub fn reaches(&self, dist: usize) -> bool {
        dist >= 1 && dist <= self.buf.len() && dist as u64 <= self.total
    }

    #[inline]
    pub fn copy(&mut self, dist: usize, len: usize) {
        if dist >= len && self.pos >= dist && self.pos + len <= self.buf.len() {
            // Neither end wraps and the bytes don't overlap: copy them in one go
            self.buf.copy_within(self.pos - dist..self.pos - dist + len, self.pos);
            self.pos += len;
            if self.pos == self.buf.len() {
                self.pos = 0;
            }
            self.total += len as u64;
        } else {
            for _ in 0..len {
                let b = self.get(dist);
                self.put(b);
            }
        }
    }

    /// Bytes written but not yet handed out
    pub fn pending(&self) -> usize {
        (self.total - self.taken) as usize
    }

    /// Hands out written bytes, oldest first
    pub fn take(&mut self, out: &mut [u8]) -> usize {
        let n = self.pending().min(out.len());
        let cap = self.buf.len();
        let back = self.pending();
        let start = (self.pos + cap - back) % cap;
        let first = n.min(cap - start);
        out[..first].copy_from_slice(&self.buf[start..start + first]);
        out[first..n].copy_from_slice(&self.buf[..n - first]);
        self.taken += n as u64;
        n
    }
}
