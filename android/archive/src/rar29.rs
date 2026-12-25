//! RAR 2.9 compression, used by RAR 3.x and 4.x archives: LZ77 with Huffman codes, blocks of PPMd text, and
//! filters (byte code for RAR's virtual machine) that undo transforms applied before compressing. Real archives
//! only ever carry RAR's six standard filters, which are recognised by their code's checksum and run natively.
//!
//! Written from the format's description, as other free unpackers document it, and checked against real archives.
//! Positions are kept as counts from the start of the (solid) stream rather than places in the circular window.

use crate::{
    bits::{read_lengths, BitReader, Huffman},
    corrupt,
    ppmd::{Model, RarCoder, RarRange},
    Window,
};
use std::{
    collections::VecDeque,
    io::{self, Read},
};

const NC: usize = 299;
const DC: usize = 60;
const LDC: usize = 17;
const RC: usize = 28;
const TABLE_SIZE: usize = NC + DC + LDC + RC;
const WINDOW: u64 = 4 << 20;
const VM_MEMSIZE: usize = 0x40000;
const MAX_FILTERS: usize = 8192;
/// How much is decoded at a time before being handed out
const CHUNK: u64 = 1 << 20;

const LENGTH_BASE: [u32; 28] =
    [0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 20, 24, 28, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224];
const LENGTH_BITS: [u8; 28] = [0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5];
const SHORT_BASE: [u32; 8] = [0, 4, 8, 16, 32, 64, 128, 192];
const SHORT_BITS: [u8; 8] = [2, 2, 3, 4, 5, 6, 6, 6];

#[derive(Clone, Copy, PartialEq, Debug)]
enum Kind {
    E8,
    E8E9,
    Itanium,
    Delta,
    Rgb,
    Audio,
}

/// The standard filters, by their code's length and CRC32
fn identify(code: &[u8]) -> Option<Kind> {
    match (code.len(), crc32fast::hash(code)) {
        (53, 0xAD57_6887) => Some(Kind::E8),
        (57, 0x3CD7_E57E) => Some(Kind::E8E9),
        (120, 0x3769_893F) => Some(Kind::Itanium),
        (29, 0x0E06_077D) => Some(Kind::Delta),
        (149, 0x1C2C_5DC8) => Some(Kind::Rgb),
        (216, 0xBC85_E701) => Some(Kind::Audio),
        _ => None,
    }
}

/// A filter waiting for its block of data
struct Pending {
    start: u64,
    len: u32,
    kind: Option<Kind>,
    regs: [u32; 7],
}

/// The decoder, kept from file to file of a solid archive
pub(crate) struct Rar29 {
    win: Window,
    /// Everything before this has been handed out (or dropped)
    flushed: u64,
    dist_base: [u32; DC],
    dist_bits: [u8; DC],
    old_dist: [u32; 4],
    last_length: u32,
    low_rep: u32,
    prev_low: u32,
    /// Literals and lengths, distances, distances' low bits, lengths of repeated distances
    tables: Option<Box<[Huffman; 4]>>,
    old_lengths: [u8; TABLE_SIZE],
    tables_read: bool,
    ppm: Option<Box<Model>>,
    rc: RarRange,
    esc: u8,
    ppm_block: bool,
    /// The filters defined so far (`None` for one that isn't standard), and the block length each last had
    kinds: Vec<Option<Kind>>,
    old_filter_lengths: Vec<u32>,
    last_filter: usize,
    pending: VecDeque<Pending>,
    /// The virtual machine's memory, which filters work in
    vm: Box<[u8]>,
    used: bool,
}

impl Rar29 {
    pub fn new() -> io::Result<Rar29> {
        let mut dist_base = [0u32; DC];
        let mut dist_bits = [0u8; DC];
        // 4 distances of 0 extra bits, 2 each of 1 to 15 bits, 14 of 16 bits and 12 of 18
        let counts = [4u32, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 14, 0, 12];
        let (mut slot, mut dist) = (0, 0u32);
        for (bits, &n) in counts.iter().enumerate() {
            for _ in 0..n {
                dist_base[slot] = dist;
                dist_bits[slot] = bits as u8;
                slot += 1;
                dist += 1 << bits;
            }
        }
        Ok(Rar29 {
            win: Window::try_new(WINDOW)?,
            flushed: 0,
            dist_base,
            dist_bits,
            old_dist: [0; 4],
            last_length: 0,
            low_rep: 0,
            prev_low: 0,
            tables: None,
            old_lengths: [0; TABLE_SIZE],
            tables_read: false,
            ppm: None,
            rc: RarRange::default(),
            esc: 2,
            ppm_block: false,
            kinds: Vec::new(),
            old_filter_lengths: Vec::new(),
            last_filter: 0,
            pending: VecDeque::new(),
            vm: vec![0; VM_MEMSIZE + 4].into_boxed_slice(),
            used: false,
        })
    }

    /// Starts on a file of `size` bytes whose packed data is `data`; `solid` if it continues from the file before
    pub fn file<R: Read>(&mut self, data: R, size: u64, solid: bool) -> io::Result<File29<'_, R>> {
        if !solid || !self.used {
            self.win.reset();
            self.old_dist = [0; 4];
            self.last_length = 0;
            self.low_rep = 0;
            self.prev_low = 0;
            self.tables = None;
            self.old_lengths = [0; TABLE_SIZE];
            self.tables_read = false;
            self.esc = 2;
            self.ppm_block = false;
            self.kinds.clear();
            self.old_filter_lengths.clear();
            self.last_filter = 0;
        }
        self.used = true;
        // Filters never reach from one file into the next
        self.pending.clear();
        self.flushed = self.win.total;
        let need_tables = !solid || !self.tables_read;
        let start = self.win.total;
        Ok(File29 { d: self, bits: BitReader::new(data), start, end: start + size, out: Vec::new(), out_pos: 0, need_tables, done: false })
    }

    fn read_tables<R: Read>(&mut self, bits: &mut BitReader<R>) -> io::Result<()> {
        bits.align();
        let head = bits.peek(16)?;
        if head & 0x8000 != 0 {
            self.ppm_block = true;
            return self.start_ppm(bits)
        }
        self.ppm_block = false;
        self.prev_low = 0;
        self.low_rep = 0;
        if head & 0x4000 == 0 {
            self.old_lengths = [0; TABLE_SIZE];
        }
        bits.skip(2);
        let table = read_lengths(bits, &self.old_lengths, TABLE_SIZE)?;
        self.tables_read = true;
        self.tables = Some(Box::new([
            Huffman::new(&table[..NC])?,
            Huffman::new(&table[NC..NC + DC])?,
            Huffman::new(&table[NC + DC..NC + DC + LDC])?,
            Huffman::new(&table[NC + DC + LDC..])?,
        ]));
        self.old_lengths.copy_from_slice(&table);
        Ok(())
    }

    fn start_ppm<R: Read>(&mut self, bits: &mut BitReader<R>) -> io::Result<()> {
        let flags = bits.bits(8)?;
        let reset = flags & 0x20 != 0;
        let max_mb = if reset { bits.bits(8)? } else { 0 };
        if !reset && self.ppm.is_none() {
            return Err(corrupt("RAR PPMd data"))
        }
        if flags & 0x40 != 0 {
            self.esc = bits.bits(8)? as u8;
        }
        self.rc.start(|| bits.bits(8).map(|b| b as u8))?;
        if reset {
            let mut order = (flags & 0x1F) + 1;
            if order > 16 {
                order = 16 + (order - 16) * 3;
            }
            if order == 1 {
                self.ppm = None;
                return Err(corrupt("RAR PPMd data"))
            }
            let mem = (max_mb + 1) << 20;
            if self.ppm.as_ref().map_or(true, |m| m.size != mem) {
                self.ppm = None;
                self.ppm = Some(Model::new(mem)?);
            }
            self.ppm.as_mut().unwrap().init(order);
        }
        Ok(())
    }

    fn ppm_char<R: Read>(&mut self, bits: &mut BitReader<R>) -> io::Result<u32> {
        let model = self.ppm.as_mut().ok_or_else(|| corrupt("RAR PPMd data"))?;
        let mut coder = RarCoder { state: &mut self.rc, byte: || bits.bits(8).map(|b| b as u8) };
        let symbol = model.decode_symbol(&mut coder)?;
        if symbol < 0 {
            return Err(corrupt("RAR PPMd data"))
        }
        Ok(symbol as u32)
    }

    fn copy(&mut self, len: u32, dist: u32) -> io::Result<()> {
        if !self.win.reaches(dist as usize) {
            return Err(corrupt("RAR distance"))
        }
        self.win.copy(dist as usize, len as usize);
        Ok(())
    }

    fn insert_dist(&mut self, dist: u32) {
        self.old_dist.copy_within(0..3, 1);
        self.old_dist[0] = dist;
    }

    /// Decodes until `target` bytes in all; `Ok(false)` when the file's data has ended
    fn decode<R: Read>(&mut self, bits: &mut BitReader<R>, target: u64, need_tables: &mut bool) -> io::Result<bool> {
        if *need_tables {
            self.read_tables(bits)?;
            *need_tables = false;
        }
        let room = self.win.capacity() as u64 - 0x1000;
        while self.win.total < target {
            if self.win.total - self.flushed >= room {
                return Ok(true)
            }
            if bits.overrun() {
                return Err(io::ErrorKind::UnexpectedEof.into())
            }
            if self.ppm_block {
                let ch = self.ppm_char(bits)?;
                if ch == u32::from(self.esc) {
                    match self.ppm_char(bits)? {
                        0 => {
                            self.read_tables(bits)?;
                            continue
                        },
                        2 => return Ok(false),
                        3 => {
                            let first = self.ppm_char(bits)?;
                            let mut len = (first & 7) + 1;
                            if len == 7 {
                                len = self.ppm_char(bits)? + 7;
                            } else if len == 8 {
                                len = self.ppm_char(bits)? << 8;
                                len |= self.ppm_char(bits)?;
                            }
                            let mut code = Vec::with_capacity(len as usize);
                            for _ in 0..len {
                                code.push(self.ppm_char(bits)? as u8);
                            }
                            self.add_filter(first as u8, &code)?;
                            continue
                        },
                        4 => {
                            let mut dist = 0;
                            for _ in 0..3 {
                                dist = dist << 8 | self.ppm_char(bits)?;
                            }
                            let len = self.ppm_char(bits)?;
                            self.copy(len + 32, dist + 2)?;
                            continue
                        },
                        5 => {
                            let len = self.ppm_char(bits)?;
                            self.copy(len + 4, 1)?;
                            continue
                        },
                        _ => (),
                    }
                }
                self.win.put(ch as u8);
                continue
            }

            let tables = self.tables.as_ref().ok_or_else(|| corrupt("RAR code table"))?;
            let symbol = tables[0].decode(bits)?;
            if symbol < 256 {
                self.win.put(symbol as u8);
                continue
            }
            if symbol >= 271 {
                let i = (symbol - 271) as usize;
                if i >= LENGTH_BASE.len() {
                    return Err(corrupt("RAR length"))
                }
                let mut len = LENGTH_BASE[i] + 3 + bits.bits(u32::from(LENGTH_BITS[i]))?;
                let slot = tables[1].decode(bits)? as usize;
                let mut dist = self.dist_base[slot] + 1;
                let extra = u32::from(self.dist_bits[slot]);
                if extra > 0 {
                    if slot > 9 {
                        if extra > 4 {
                            dist += bits.bits(extra - 4)? << 4;
                        }
                        if self.low_rep > 0 {
                            self.low_rep -= 1;
                            dist += self.prev_low;
                        } else {
                            let low = tables[2].decode(bits)?;
                            if low == 16 {
                                self.low_rep = 15;
                                dist += self.prev_low;
                            } else {
                                dist += low;
                                self.prev_low = low;
                            }
                        }
                    } else {
                        dist += bits.bits(extra)?;
                    }
                }
                if dist >= 0x2000 {
                    len += 1;
                    if dist >= 0x40000 {
                        len += 1;
                    }
                }
                self.insert_dist(dist);
                self.last_length = len;
                self.copy(len, dist)?;
                continue
            }
            match symbol {
                256 => {
                    // End of a block: a new table follows, or the file ends here
                    let flags = bits.peek(2)?;
                    if flags & 2 != 0 {
                        bits.skip(1);
                        self.tables_read = false;
                        self.read_tables(bits)?;
                        continue
                    }
                    bits.skip(2);
                    self.tables_read = flags & 1 == 0;
                    return Ok(false)
                },
                257 => {
                    let first = bits.bits(8)?;
                    let mut len = (first & 7) + 1;
                    if len == 7 {
                        len = bits.bits(8)? + 7;
                    } else if len == 8 {
                        len = bits.bits(16)?;
                    }
                    if len == 0 {
                        return Err(corrupt("RAR filter"))
                    }
                    let mut code = Vec::with_capacity(len as usize);
                    for _ in 0..len {
                        code.push(bits.bits(8)? as u8);
                    }
                    self.add_filter(first as u8, &code)?;
                },
                258 => {
                    if self.last_length != 0 {
                        self.copy(self.last_length, self.old_dist[0])?;
                    }
                },
                259..=262 => {
                    let n = (symbol - 259) as usize;
                    let dist = self.old_dist[n];
                    self.old_dist.copy_within(0..n, 1);
                    self.old_dist[0] = dist;
                    let slot = tables[3].decode(bits)? as usize;
                    let len = LENGTH_BASE[slot] + 2 + bits.bits(u32::from(LENGTH_BITS[slot]))?;
                    self.last_length = len;
                    self.copy(len, dist)?;
                },
                _ => {
                    let i = (symbol - 263) as usize;
                    let dist = SHORT_BASE[i] + 1 + bits.bits(u32::from(SHORT_BITS[i]))?;
                    self.insert_dist(dist);
                    self.last_length = 2;
                    self.copy(2, dist)?;
                },
            }
        }
        Ok(true)
    }

    /// Reads a filter's definition (`code`, after its first byte) and queues it for its block of data
    fn add_filter(&mut self, first: u8, code: &[u8]) -> io::Result<()> {
        let mut r = CodeBits { data: code, pos: 0 };
        let pos = if first & 0x80 != 0 {
            let n = r.number() as usize;
            if n == 0 {
                self.kinds.clear();
                self.old_filter_lengths.clear();
                self.last_filter = 0;
                self.pending.clear();
                0
            } else {
                n - 1
            }
        } else {
            self.last_filter
        };
        if pos > self.kinds.len() || pos > self.old_filter_lengths.len() || self.pending.len() > MAX_FILTERS {
            return Err(corrupt("RAR filter"))
        }
        self.last_filter = pos;
        let new = pos == self.kinds.len();
        if new {
            if pos > MAX_FILTERS {
                return Err(corrupt("RAR filter"))
            }
            self.kinds.push(None);
            self.old_filter_lengths.push(0);
        }
        let mut start = r.number();
        if first & 0x40 != 0 {
            start = start.wrapping_add(258);
        }
        let len = if first & 0x20 != 0 {
            let len = r.number();
            self.old_filter_lengths[pos] = len;
            len
        } else {
            self.old_filter_lengths[pos]
        };
        let mut regs = [0u32; 7];
        regs[4] = len;
        if first & 0x10 != 0 {
            let mask = r.bits(7);
            for (i, reg) in regs.iter_mut().enumerate() {
                if mask & 1 << i != 0 {
                    *reg = r.number();
                }
            }
        }
        if new {
            let size = r.number() as usize;
            if size == 0 || size >= 0x10000 || r.pos / 8 + size > code.len() {
                return Err(corrupt("RAR filter"))
            }
            let vm_code: Vec<u8> = (0..size).map(|_| r.bits(8) as u8).collect();
            self.kinds[pos] = identify(&vm_code);
        }
        if len as usize > VM_MEMSIZE {
            return Err(corrupt("RAR filter"))
        }
        self.pending.push_back(Pending { start: self.win.total + u64::from(start), len, kind: self.kinds[pos], regs });
        Ok(())
    }

    /// Hands out what has been decoded, through the filters whose blocks are complete, into `out`; bytes past
    /// `end` (the end of the file) are dropped
    fn flush(&mut self, out: &mut Vec<u8>, file_start: u64, end: u64) -> io::Result<()> {
        loop {
            let total = self.win.total;
            let Some(f) = self.pending.front() else { return Ok(self.emit_raw(out, total, end)) };
            if f.start < self.flushed {
                // Its block starts in data already handed out: it never applies
                self.pending.pop_front();
                continue
            }
            if f.start >= total {
                return Ok(self.emit_raw(out, total, end))
            }
            let (start, len) = (f.start, f.len as usize);
            self.emit_raw(out, start, end);
            if start + len as u64 > total {
                // Wait for the rest of the block
                return Ok(())
            }
            let f = self.pending.pop_front().unwrap();
            self.win.read_abs(start, &mut self.vm[..len]);
            let file_pos = (start - file_start) as u32;
            let (mut at, mut size) = run_filter(&mut self.vm, &f, file_pos)?;
            // Filters can be applied one after another to the same block
            while let Some(next) = self.pending.front() {
                if next.start != start || next.len as usize != size {
                    break
                }
                let next = self.pending.pop_front().unwrap();
                self.vm.copy_within(at..at + size, 0);
                (at, size) = run_filter(&mut self.vm, &next, file_pos)?;
            }
            if start < end {
                let keep = size.min((end - start) as usize);
                out.extend_from_slice(&self.vm[at..at + keep]);
            }
            self.flushed = start + len as u64;
        }
    }

    /// Hands out the window's bytes up to `upto` as they are
    fn emit_raw(&mut self, out: &mut Vec<u8>, upto: u64, end: u64) {
        let stop = upto.min(end);
        if stop > self.flushed {
            let n = (stop - self.flushed) as usize;
            let at = out.len();
            out.resize(at + n, 0);
            self.win.read_abs(self.flushed, &mut out[at..]);
        }
        self.flushed = self.flushed.max(upto);
    }
}

/// Runs a standard filter on the block at the start of `vm`; returns where its output is and how long
fn run_filter(vm: &mut [u8], f: &Pending, file_pos: u32) -> io::Result<(usize, usize)> {
    let kind = f.kind.ok_or_else(|| io::Error::new(io::ErrorKind::Unsupported, "custom RAR filter"))?;
    let r = &f.regs;
    let data_size = r[4] as usize;
    let size = data_size & (VM_MEMSIZE - 1);
    match kind {
        Kind::E8 | Kind::E8E9 => {
            if (4..=VM_MEMSIZE).contains(&data_size) {
                let second = if kind == Kind::E8E9 { 0xE9 } else { 0xE8 };
                const FILE_SIZE: u32 = 0x100_0000;
                let mut pos = 0;
                while pos < data_size - 4 {
                    let b = vm[pos];
                    pos += 1;
                    if b == 0xE8 || b == second {
                        let offset = (pos as u32).wrapping_add(file_pos);
                        let addr = u32::from_le_bytes(vm[pos..pos + 4].try_into().unwrap());
                        if addr & 0x8000_0000 != 0 {
                            if addr.wrapping_add(offset) & 0x8000_0000 == 0 {
                                vm[pos..pos + 4].copy_from_slice(&addr.wrapping_add(FILE_SIZE).to_le_bytes());
                            }
                        } else if addr.wrapping_sub(FILE_SIZE) & 0x8000_0000 != 0 {
                            vm[pos..pos + 4].copy_from_slice(&addr.wrapping_sub(offset).to_le_bytes());
                        }
                        pos += 4;
                    }
                }
            }
            Ok((0, size))
        },
        Kind::Itanium => {
            if (21..=VM_MEMSIZE).contains(&data_size) {
                const MASKS: [u8; 16] = [4, 4, 6, 6, 0, 0, 7, 7, 4, 4, 0, 0, 4, 4, 0, 0];
                let mut file_offset = file_pos >> 4;
                let mut pos = 0;
                while pos < data_size - 21 {
                    let b = i32::from(vm[pos] & 0x1F) - 0x10;
                    if b >= 0 {
                        let mask = MASKS[b as usize];
                        for i in 0..3 {
                            if mask & 1 << i != 0 {
                                let start = i * 41 + 5;
                                if itanium_bits(&vm[pos..], start + 37, 4) == 5 {
                                    let offset = itanium_bits(&vm[pos..], start + 13, 20);
                                    set_itanium_bits(&mut vm[pos..], offset.wrapping_sub(file_offset) & 0xF_FFFF, start + 13, 20);
                                }
                            }
                        }
                    }
                    pos += 16;
                    file_offset = file_offset.wrapping_add(1);
                }
            }
            Ok((0, size))
        },
        Kind::Delta => {
            let channels = r[0] as usize;
            if data_size > VM_MEMSIZE / 2 || channels == 0 || channels > 1024 {
                return Ok((0, size))
            }
            let mut src = 0;
            for channel in 0..channels {
                let mut prev = 0u8;
                let mut dest = data_size + channel;
                while dest < 2 * data_size {
                    prev = prev.wrapping_sub(vm[src]);
                    vm[dest] = prev;
                    src += 1;
                    dest += channels;
                }
            }
            Ok((output_at(size), size))
        },
        Kind::Rgb => {
            let width = r[0].wrapping_sub(3) as usize;
            let pos_r = r[1] as usize;
            if data_size > VM_MEMSIZE / 2 || data_size < 3 || width > data_size || pos_r > 2 {
                return Ok((0, size))
            }
            let mut src = 0;
            for channel in 0..3 {
                let mut prev: u32 = 0;
                let mut i = channel;
                while i < data_size {
                    let predicted = if i >= width + 3 {
                        let upper = u32::from(vm[data_size + i - width]);
                        let upper_left = u32::from(vm[data_size + i - width - 3]);
                        let predicted = prev.wrapping_add(upper).wrapping_sub(upper_left);
                        let pa = (predicted.wrapping_sub(prev) as i32).abs();
                        let pb = (predicted.wrapping_sub(upper) as i32).abs();
                        let pc = (predicted.wrapping_sub(upper_left) as i32).abs();
                        if pa <= pb && pa <= pc {
                            prev
                        } else if pb <= pc {
                            upper
                        } else {
                            upper_left
                        }
                    } else {
                        prev
                    };
                    let b = (predicted as u8).wrapping_sub(vm[src]);
                    vm[data_size + i] = b;
                    prev = u32::from(b);
                    src += 1;
                    i += 3;
                }
            }
            let mut i = pos_r;
            while i + 2 < data_size {
                let g = vm[data_size + i + 1];
                vm[data_size + i] = vm[data_size + i].wrapping_add(g);
                vm[data_size + i + 2] = vm[data_size + i + 2].wrapping_add(g);
                i += 3;
            }
            Ok((output_at(size), size))
        },
        Kind::Audio => {
            let channels = r[0] as usize;
            if data_size > VM_MEMSIZE / 2 || channels == 0 || channels > 128 {
                return Ok((0, size))
            }
            let mut src = 0;
            for channel in 0..channels {
                let (mut prev_byte, mut prev_delta) = (0u32, 0u32);
                let mut dif = [0u32; 7];
                let (mut d1, mut d2) = (0i32, 0i32);
                let mut d3: i32;
                let (mut k1, mut k2, mut k3) = (0i32, 0i32, 0i32);
                let mut i = channel;
                let mut count = 0u32;
                while i < data_size {
                    d3 = d2;
                    d2 = (prev_delta as i32).wrapping_sub(d1);
                    d1 = prev_delta as i32;
                    let predicted = (8u32.wrapping_mul(prev_byte))
                        .wrapping_add((k1.wrapping_mul(d1)) as u32)
                        .wrapping_add((k2.wrapping_mul(d2)) as u32)
                        .wrapping_add((k3.wrapping_mul(d3)) as u32);
                    let predicted = (predicted >> 3) & 0xFF;
                    let cur = u32::from(vm[src]);
                    src += 1;
                    let predicted = predicted.wrapping_sub(cur);
                    vm[data_size + i] = predicted as u8;
                    prev_delta = i32::from((predicted.wrapping_sub(prev_byte)) as u8 as i8) as u32;
                    prev_byte = predicted & 0xFF;
                    let d = (i32::from(cur as u8 as i8) as u32).wrapping_shl(3) as i32;
                    dif[0] = dif[0].wrapping_add(d.unsigned_abs());
                    dif[1] = dif[1].wrapping_add(d.wrapping_sub(d1).unsigned_abs());
                    dif[2] = dif[2].wrapping_add(d.wrapping_add(d1).unsigned_abs());
                    dif[3] = dif[3].wrapping_add(d.wrapping_sub(d2).unsigned_abs());
                    dif[4] = dif[4].wrapping_add(d.wrapping_add(d2).unsigned_abs());
                    dif[5] = dif[5].wrapping_add(d.wrapping_sub(d3).unsigned_abs());
                    dif[6] = dif[6].wrapping_add(d.wrapping_add(d3).unsigned_abs());
                    if count & 0x1F == 0 {
                        let (mut min, mut which) = (dif[0], 0);
                        dif[0] = 0;
                        for j in 1..7 {
                            if dif[j] < min {
                                min = dif[j];
                                which = j;
                            }
                            dif[j] = 0;
                        }
                        match which {
                            1 if k1 >= -16 => k1 -= 1,
                            2 if k1 < 16 => k1 += 1,
                            3 if k2 >= -16 => k2 -= 1,
                            4 if k2 < 16 => k2 += 1,
                            5 if k3 >= -16 => k3 -= 1,
                            6 if k3 < 16 => k3 += 1,
                            _ => (),
                        }
                    }
                    i += channels;
                    count += 1;
                }
            }
            Ok((output_at(size), size))
        },
    }
}

/// Where delta, RGB and audio filters leave their output: after their input, if it fits
fn output_at(size: usize) -> usize {
    if 2 * size > VM_MEMSIZE {
        0
    } else {
        size
    }
}

fn itanium_bits(data: &[u8], bit_pos: usize, count: u32) -> u32 {
    let at = bit_pos / 8;
    let v = u32::from_le_bytes(data[at..at + 4].try_into().unwrap()) >> (bit_pos & 7);
    v & (u32::MAX >> (32 - count))
}

fn set_itanium_bits(data: &mut [u8], value: u32, bit_pos: usize, count: u32) {
    let at = bit_pos / 8;
    let shift = bit_pos & 7;
    let mut and_mask = !((u32::MAX >> (32 - count)) << shift);
    let mut value = value << shift;
    for i in 0..4 {
        data[at + i] &= and_mask as u8;
        data[at + i] |= value as u8;
        and_mask = and_mask >> 8 | 0xFF00_0000;
        value >>= 8;
    }
}

/// Reads a filter's definition: bits most significant first, and numbers in RAR's variable-length form
struct CodeBits<'a> {
    data: &'a [u8],
    pos: usize,
}

impl CodeBits<'_> {
    fn peek16(&self) -> u32 {
        let at = self.pos / 8;
        let byte = |i: usize| u32::from(self.data.get(at + i).copied().unwrap_or(0));
        ((byte(0) << 16 | byte(1) << 8 | byte(2)) >> (8 - (self.pos & 7))) & 0xFFFF
    }

    fn bits(&mut self, n: u32) -> u32 {
        let v = self.peek16() >> (16 - n);
        self.pos += n as usize;
        v
    }

    fn number(&mut self) -> u32 {
        let v = self.peek16();
        match v & 0xC000 {
            0 => {
                self.pos += 6;
                (v >> 10) & 0xF
            },
            0x4000 => {
                if v & 0x3C00 == 0 {
                    self.pos += 14;
                    0xFFFF_FF00 | ((v >> 2) & 0xFF)
                } else {
                    self.pos += 10;
                    (v >> 6) & 0xFF
                }
            },
            0x8000 => {
                self.pos += 2;
                self.bits(16)
            },
            _ => {
                self.pos += 2;
                let high = self.bits(16);
                high << 16 | self.bits(16)
            },
        }
    }
}

/// One file's data, as it is decoded
pub(crate) struct File29<'d, R> {
    d: &'d mut Rar29,
    bits: BitReader<R>,
    start: u64,
    end: u64,
    out: Vec<u8>,
    out_pos: usize,
    need_tables: bool,
    done: bool,
}

impl<R: Read> File29<'_, R> {
    fn step(&mut self) -> io::Result<()> {
        let before = self.d.win.total;
        let target = before + CHUNK;
        let finished = match self.d.decode(&mut self.bits, target, &mut self.need_tables) {
            Ok(more) => !more,
            // What follows the end of the file doesn't matter
            Err(_) if self.d.win.total >= self.end => true,
            Err(e) => return Err(e),
        };
        let flushed = self.d.flushed;
        self.d.flush(&mut self.out, self.start, self.end)?;
        if finished {
            self.done = true;
        } else if self.d.win.total == before && self.d.flushed == flushed {
            // Neither decoding nor handing out can go on: a filter's block is longer than the window
            return Err(corrupt("RAR filter"))
        }
        Ok(())
    }

    /// Reads on to the end of the file's data, for the next file of a solid archive
    pub fn finish(mut self) {
        while !self.done && self.d.win.total < self.end + CHUNK {
            self.out.clear();
            if self.step().is_err() {
                break
            }
        }
    }
}

impl<R: Read> Read for File29<'_, R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        while self.out_pos == self.out.len() {
            if self.done {
                return Ok(0)
            }
            self.out.clear();
            self.out_pos = 0;
            self.step()?;
        }
        let n = (self.out.len() - self.out_pos).min(buf.len());
        buf[..n].copy_from_slice(&self.out[self.out_pos..self.out_pos + n]);
        self.out_pos += n;
        Ok(n)
    }
}
