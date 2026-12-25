//! Cabinet files (.cab), and the IExpress self-extracting exes that carry one. IExpress is Windows' own packager:
//! its exe unpacks the cabinet into a temporary folder and runs the game from there, and some games are shared
//! that way.
//!
//! Written from Microsoft's open specification of the format ([MS-CAB]) and, to find the cabinet in an exe, the
//! resource directory as Microsoft's PE format documentation describes it. Stored, MSZIP and LZX data; Quantum
//! isn't supported (nothing seems to have used it since the 1990s).

use crate::{corrupt, lzx::Lzx, names, read_at, read_exact_at, Error, Output, Part};
use flate2::read::DeflateDecoder;
use std::{
    fs::File,
    io::{self, Read},
};

fn u16_at(b: &[u8], i: usize) -> u16 {
    u16::from_le_bytes([b[i], b[i + 1]])
}

fn u32_at(b: &[u8], i: usize) -> u32 {
    u32::from_le_bytes([b[i], b[i + 1], b[i + 2], b[i + 3]])
}

/// The RCDATA resource called "CABINET" that an IExpress exe keeps its cabinet in: its position in the file and
/// its size. `None` if the file isn't such an exe.
pub(crate) fn find_in_exe(file: &File) -> io::Result<Option<(u64, u64)>> {
    let len = file.metadata()?.len();
    let mut dos = [0u8; 64];
    if read_at(file, &mut dos, 0)? < 64 || dos[..2] != *b"MZ" {
        return Ok(None)
    }
    let pe = u64::from(u32_at(&dos, 0x3C));
    let mut head = [0u8; 24 + 112 + 24];
    if pe + head.len() as u64 > len {
        return Ok(None)
    }
    read_exact_at(file, &mut head, pe)?;
    if head[..4] != *b"PE\0\0" {
        return Ok(None)
    }
    let sections = usize::from(u16_at(&head, 6));
    let optional = u64::from(u16_at(&head, 20));
    // The data directories come after the optional header's fixed part, which is longer in 64-bit exes
    let directories = match u16_at(&head, 24) {
        0x10B => 24 + 96,
        0x20B => 24 + 112,
        _ => return Ok(None),
    };
    let count = u32_at(&head, directories - 4);
    if count < 3 || directories as u64 + 24 > 24 + optional {
        return Ok(None)
    }
    // Directory 2 is the resources
    let rsrc = u32_at(&head, directories + 16);
    if rsrc == 0 || sections > 96 {
        return Ok(None)
    }
    let mut table = vec![0u8; sections * 40];
    read_exact_at(file, &mut table, pe + 24 + optional)?;
    // Where an address in the loaded image is in the file: (virtual address, virtual size, file position, size)
    let places: Vec<(u32, u32, u32, u32)> = table
        .chunks_exact(40)
        .map(|s| (u32_at(s, 12), u32_at(s, 8).max(u32_at(s, 16)), u32_at(s, 20), u32_at(s, 16)))
        .collect();
    let to_file = |rva: u32| -> Option<(u64, u64)> {
        places.iter().find(|&&(va, size, _, _)| rva >= va && rva - va < size).and_then(|&(va, _, raw, raw_size)| {
            let within = rva - va;
            (within < raw_size).then(|| (u64::from(raw) + u64::from(within), u64::from(raw_size - within)))
        })
    };
    let Some((base, _)) = to_file(rsrc) else { return Ok(None) };

    // The resource tree: type, then name, then language
    let read = |offset: u32, buf: &mut [u8]| read_exact_at(file, buf, base + u64::from(offset));
    let entries = |offset: u32| -> io::Result<Vec<(u32, u32)>> {
        let mut dir = [0u8; 16];
        read(offset, &mut dir)?;
        let n = (usize::from(u16_at(&dir, 12)) + usize::from(u16_at(&dir, 14))).min(4096);
        let mut list = vec![0u8; n * 8];
        read(offset + 16, &mut list)?;
        Ok(list.chunks_exact(8).map(|e| (u32_at(e, 0), u32_at(e, 4))).collect())
    };
    const RCDATA: u32 = 10;
    let Some(&(_, types)) = entries(0)?.iter().find(|&&(id, to)| id == RCDATA && to & 1 << 31 != 0) else {
        return Ok(None)
    };
    let mut found = None;
    for (name, to) in entries(types & !(1 << 31))? {
        if name & 1 << 31 == 0 || to & 1 << 31 == 0 {
            continue
        }
        let mut length = [0u8; 2];
        read(name & !(1 << 31), &mut length)?;
        let length = usize::from(u16_at(&length, 0));
        if length != 7 {
            continue
        }
        let mut chars = [0u8; 14];
        read((name & !(1 << 31)) + 2, &mut chars)?;
        let name: String = char::decode_utf16(chars.chunks_exact(2).map(|c| u16_at(c, 0)))
            .map(|c| c.unwrap_or('?'))
            .collect();
        if name.eq_ignore_ascii_case("CABINET") {
            found = Some(to & !(1 << 31));
            break
        }
    }
    let Some(languages) = found else { return Ok(None) };
    let Some(&(_, data)) = entries(languages)?.first() else { return Ok(None) };
    if data & 1 << 31 != 0 {
        return Ok(None)
    }
    let mut entry = [0u8; 16];
    read(data, &mut entry)?;
    let Some((pos, room)) = to_file(u32_at(&entry, 0)) else { return Ok(None) };
    let size = u64::from(u32_at(&entry, 4)).min(room).min(len.saturating_sub(pos));
    let mut signature = [0u8; 4];
    if size < 36 || read_at(file, &mut signature, pos)? < 4 || signature != *b"MSCF" {
        return Ok(None)
    }
    Ok(Some((pos, size)))
}

struct Folder {
    /// Where its first data block is in the file
    start: u64,
    blocks: u16,
    method: u16,
}

struct Entry {
    name: String,
    size: u64,
    /// Where the file starts in its folder's unpacked data
    offset: u64,
    folder: usize,
}

struct Cabinet {
    folders: Vec<Folder>,
    files: Vec<Entry>,
    /// Bytes reserved in each data block's header, and where the cabinet ends in the file
    data_reserve: u64,
    end: u64,
}

/// Reads the cabinet's index: its folders (streams of data, each compressed as one) and the files in them
fn read_index(file: &File, base: u64, len: u64) -> Result<Cabinet, Error> {
    let mut h = [0u8; 36];
    if len < 36 {
        return Err(Error::NotArchive)
    }
    read_exact_at(file, &mut h, base)?;
    if h[..4] != *b"MSCF" {
        return Err(Error::NotArchive)
    }
    let size = u64::from(u32_at(&h, 8));
    if size < 36 || size > len {
        return Err(Error::Corrupt("CAB size".into()))
    }
    let files_at = u64::from(u32_at(&h, 16));
    if h[25] != 1 {
        return Err(Error::Unsupported(format!("CAB {}.{}", h[25], h[24])))
    }
    let folder_count = usize::from(u16_at(&h, 26));
    let file_count = usize::from(u16_at(&h, 28));
    let flags = u16_at(&h, 30);
    // Part of a set of cabinets, continued from or into another
    if flags & 3 != 0 {
        return Err(Error::MultiVolume)
    }
    let (mut at, mut folder_reserve, mut data_reserve) = (36u64, 0u64, 0u64);
    if flags & 4 != 0 {
        let mut r = [0u8; 4];
        read_exact_at(file, &mut r, base + 36)?;
        at = 40 + u64::from(u16_at(&r, 0));
        folder_reserve = u64::from(r[2]);
        data_reserve = u64::from(r[3]);
    }
    let entry = 8 + folder_reserve as usize;
    if at + (folder_count * entry) as u64 > size || files_at >= size {
        return Err(Error::Corrupt("CAB index".into()))
    }
    let mut table = vec![0u8; folder_count * entry];
    read_exact_at(file, &mut table, base + at)?;
    let folders: Vec<Folder> = table
        .chunks_exact(entry)
        .map(|f| Folder { start: base + u64::from(u32_at(f, 0)), blocks: u16_at(f, 4), method: u16_at(f, 6) })
        .collect();

    let mut list = Part::buffered(file, base + files_at, size - files_at);
    let mut raw = Vec::with_capacity(file_count);
    for _ in 0..file_count {
        let mut f = [0u8; 16];
        list.read_exact(&mut f)?;
        let mut name = Vec::new();
        loop {
            let mut b = [0u8];
            list.read_exact(&mut b)?;
            if b[0] == 0 {
                break
            }
            if name.len() == 1024 {
                return Err(Error::Corrupt("CAB file name".into()))
            }
            name.push(b[0]);
        }
        let folder = u16_at(&f, 8);
        if folder >= 0xFFFD {
            return Err(Error::MultiVolume)
        }
        if usize::from(folder) >= folders.len() {
            return Err(Error::Corrupt("CAB index".into()))
        }
        let utf8 = u16_at(&f, 14) & 0x80 != 0;
        raw.push((name, utf8, u64::from(u32_at(&f, 0)), u64::from(u32_at(&f, 4)), usize::from(folder)));
    }
    // Names are UTF-8 if marked so, else in the code page of the Windows they were packed on
    let page = names::guess(raw.iter().filter(|r| !r.1).map(|r| &r.0[..]));
    let mut files: Vec<Entry> = raw
        .into_iter()
        .map(|(name, utf8, size, offset, folder)| Entry {
            name: if utf8 { String::from_utf8_lossy(&name).into_owned() } else { page.decode(&name) },
            size,
            offset,
            folder,
        })
        .collect();
    unflatten_gamemaker_folders(&mut files);
    Ok(Cabinet { folders, files, data_reserve, end: base + size })
}

/// A cabinet can't hold folders, so when GameMaker: Studio packs a game into an IExpress exe it puts "@" in the
/// names for the slashes: "Music@title.ogg" is what its data.win asks for as "Music/title.ogg". The exe runs the game
/// straight after unpacking, so GameMaker's runner finds the files under their real paths, and this unpacks them
/// there. Only for GameMaker's packages, which have a data.win.
fn unflatten_gamemaker_folders(files: &mut [Entry]) {
    if files.iter().any(|f| f.name.eq_ignore_ascii_case("data.win")) {
        for f in files.iter_mut().filter(|f| f.name.contains('@')) {
            f.name = f.name.replace('@', "/");
        }
    }
}

/// The files in a cabinet: their names and sizes
pub(crate) fn list(file: &File, base: u64, len: u64) -> Result<Vec<(String, u64)>, Error> {
    Ok(read_index(file, base, len)?.files.into_iter().map(|f| (f.name, f.size)).collect())
}

pub(crate) fn extract(file: &File, base: u64, len: u64, out: &mut Output) -> Result<(), Error> {
    let cab = read_index(file, base, len)?;
    out.set_total(cab.files.iter().map(|f| f.size).sum());
    for index in 0..cab.folders.len() {
        let mut files: Vec<&Entry> = cab.files.iter().filter(|f| f.folder == index).collect();
        if files.is_empty() {
            continue
        }
        files.sort_by_key(|f| f.offset);
        let mut stream = FolderStream::new(file, &cab, &cab.folders[index])?;
        for f in files {
            if f.offset < stream.pos {
                // Two files share some data: unpack the folder again from its start
                stream = FolderStream::new(file, &cab, &cab.folders[index])?;
            }
            stream.skip_to(f.offset)?;
            out.file(&f.name, &mut (&mut stream).take(f.size), f.size, None)?;
        }
    }
    Ok(())
}

/// One block of compressed data
#[derive(Clone, Copy)]
struct Block {
    /// Where its data is in the file, and how many bytes it has packed and unpacked
    pos: u64,
    packed: u16,
    size: u16,
    /// 0 if not given
    checksum: u32,
}

/// The checksum of a data block: its bytes taken as little-endian 32-bit numbers, all XORed, with the 1 to 3
/// bytes left over taken first-byte-highest; then the block's two sizes the same way, starting from that
fn checksum(data: &[u8], seed: u32) -> u32 {
    let mut sum = seed;
    let mut words = data.chunks_exact(4);
    for w in &mut words {
        sum ^= u32_at(w, 0);
    }
    let mut last = 0u32;
    for &b in words.remainder() {
        last = last << 8 | u32::from(b);
    }
    sum ^ last
}

/// Reads a block's data into `buf`, checking it against its checksum if it has one (and nothing is reserved in
/// the header, which the checksum would then cover in a way programs don't agree on)
fn read_block(file: &File, block: &Block, check: bool, buf: &mut Vec<u8>) -> io::Result<()> {
    buf.clear();
    buf.resize(usize::from(block.packed), 0);
    read_exact_at(file, buf, block.pos)?;
    if check && block.checksum != 0 {
        let mut sizes = [0u8; 4];
        sizes[..2].copy_from_slice(&block.packed.to_le_bytes());
        sizes[2..].copy_from_slice(&block.size.to_le_bytes());
        if checksum(&sizes, checksum(buf, 0)) != block.checksum {
            return Err(corrupt("CAB checksum"))
        }
    }
    Ok(())
}

/// The data blocks' headers, read all at once so the decoder knows each frame's size before it reads its data
fn blocks(file: &File, cab: &Cabinet, folder: &Folder) -> io::Result<Vec<Block>> {
    let mut blocks = Vec::with_capacity(usize::from(folder.blocks));
    let mut at = folder.start;
    for _ in 0..folder.blocks {
        let mut h = [0u8; 8];
        let pos = at + 8 + cab.data_reserve;
        if pos > cab.end {
            return Err(corrupt("CAB data"))
        }
        read_exact_at(file, &mut h, at)?;
        let block = Block { pos, packed: u16_at(&h, 4), size: u16_at(&h, 6), checksum: u32_at(&h, 0) };
        if usize::from(block.size) > crate::lzx::FRAME || pos + u64::from(block.packed) > cab.end {
            return Err(corrupt("CAB data"))
        }
        blocks.push(block);
        at = pos + u64::from(block.packed);
    }
    Ok(blocks)
}

/// The data blocks' contents one after another, as the LZX decoder reads them
struct Payloads<'f> {
    file: &'f File,
    blocks: Vec<Block>,
    next: usize,
    check: bool,
    buf: Vec<u8>,
    at: usize,
}

impl Read for Payloads<'_> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        while self.at == self.buf.len() {
            let Some(block) = self.blocks.get(self.next) else { return Ok(0) };
            read_block(self.file, block, self.check, &mut self.buf)?;
            self.next += 1;
            self.at = 0;
        }
        let n = (self.buf.len() - self.at).min(out.len());
        out[..n].copy_from_slice(&self.buf[self.at..self.at + n]);
        self.at += n;
        Ok(n)
    }
}

enum Decoder<'f> {
    Stored,
    /// Deflate in each block after "CK", which may refer back to the last 32 KB of the block before (kept here)
    MsZip(Vec<u8>),
    Lzx(Box<Lzx<Payloads<'f>>>),
}

/// A folder's data, unpacked
struct FolderStream<'f> {
    file: &'f File,
    blocks: Vec<Block>,
    next: usize,
    check: bool,
    decoder: Decoder<'f>,
    /// The last block unpacked, how much of it has been read, and where that is in the folder
    frame: Vec<u8>,
    at: usize,
    pos: u64,
    /// For blocks as they are in the file
    packed: Vec<u8>,
}

impl<'f> FolderStream<'f> {
    fn new(file: &'f File, cab: &Cabinet, folder: &Folder) -> Result<Self, Error> {
        let blocks = blocks(file, cab, folder)?;
        let check = cab.data_reserve == 0;
        let decoder = match folder.method & 15 {
            0 => Decoder::Stored,
            1 => Decoder::MsZip(Vec::new()),
            3 => {
                let window = u32::from(folder.method >> 8 & 31);
                let payloads = Payloads { file, blocks: blocks.clone(), next: 0, check, buf: Vec::new(), at: 0 };
                Decoder::Lzx(Box::new(Lzx::new(payloads, window)?))
            },
            2 => return Err(Error::Unsupported("Quantum".into())),
            n => return Err(Error::Unsupported(format!("CAB method {}", n))),
        };
        Ok(FolderStream { file, blocks, next: 0, check, decoder, frame: Vec::new(), at: 0, pos: 0, packed: Vec::new() })
    }

    /// Unpacks the next block into `frame`; false after the last
    fn next_frame(&mut self) -> io::Result<bool> {
        let Some(&block) = self.blocks.get(self.next) else { return Ok(false) };
        let size = usize::from(block.size);
        match &mut self.decoder {
            Decoder::Stored => {
                read_block(self.file, &block, self.check, &mut self.frame)?;
                if self.frame.len() != size {
                    return Err(corrupt("CAB data"))
                }
            },
            Decoder::MsZip(history) => {
                read_block(self.file, &block, self.check, &mut self.packed)?;
                if !self.packed.starts_with(b"CK") {
                    return Err(corrupt("MSZIP data"))
                }
                // The history goes in front as a stored deflate block, so the block's matches can reach it
                let mut input = Vec::with_capacity(5 + history.len() + self.packed.len());
                if !history.is_empty() {
                    let n = history.len() as u16;
                    input.push(0);
                    input.extend_from_slice(&n.to_le_bytes());
                    input.extend_from_slice(&(!n).to_le_bytes());
                    input.extend_from_slice(history);
                }
                input.extend_from_slice(&self.packed[2..]);
                let mut out = Vec::with_capacity(history.len() + size);
                DeflateDecoder::new(&input[..]).take((history.len() + size + 1) as u64).read_to_end(&mut out)?;
                if out.len() != history.len() + size {
                    return Err(corrupt("MSZIP data"))
                }
                self.frame.clear();
                self.frame.extend_from_slice(&out[history.len()..]);
                history.extend_from_slice(&self.frame);
                let excess = history.len().saturating_sub(32768);
                history.drain(..excess);
            },
            Decoder::Lzx(lzx) => lzx.frame(size, &mut self.frame)?,
        }
        self.next += 1;
        self.at = 0;
        Ok(true)
    }

    fn skip_to(&mut self, offset: u64) -> io::Result<()> {
        while self.pos < offset {
            if self.at == self.frame.len() {
                if !self.next_frame()? {
                    return Err(io::ErrorKind::UnexpectedEof.into())
                }
                continue
            }
            let n = ((self.frame.len() - self.at) as u64).min(offset - self.pos) as usize;
            self.at += n;
            self.pos += n as u64;
        }
        Ok(())
    }
}

impl Read for FolderStream<'_> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        while self.at == self.frame.len() {
            if !self.next_frame()? {
                return Ok(0)
            }
        }
        let n = (self.frame.len() - self.at).min(out.len());
        out[..n].copy_from_slice(&self.frame[self.at..self.at + n]);
        self.at += n;
        self.pos += n as u64;
        Ok(n)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn checksums() {
        // Four bytes are one word; leftovers count first-byte-highest
        assert_eq!(checksum(&[1, 2, 3, 4], 0), 0x04030201);
        assert_eq!(checksum(&[1, 2, 3, 4, 5, 6, 7], 0), 0x04030201 ^ 0x050607);
        assert_eq!(checksum(&[9], 0x100), 0x109);
    }

    #[test]
    fn gamemaker_folders_are_unflattened() {
        let entries = |names: &[&str]| -> Vec<Entry> {
            names.iter().map(|n| Entry { name: n.to_string(), size: 0, offset: 0, folder: 0 }).collect()
        };
        let names = |files: &[Entry]| -> Vec<String> { files.iter().map(|f| f.name.clone()).collect() };

        let mut game = entries(&["data.win", "Music@musTitleScreen.ogg", "a@b@c.txt", "options.ini"]);
        unflatten_gamemaker_folders(&mut game);
        assert_eq!(names(&game), ["data.win", "Music/musTitleScreen.ogg", "a/b/c.txt", "options.ini"]);

        // Anything else keeps its names
        let mut other = entries(&["setup.exe", "mail@example.txt"]);
        unflatten_gamemaker_folders(&mut other);
        assert_eq!(names(&other), ["setup.exe", "mail@example.txt"]);
    }
}
