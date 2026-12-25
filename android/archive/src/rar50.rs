//! RAR 5 compression (RAR 5.0 and later archives): LZ77 with Huffman codes in blocks that say their own size, and
//! four filters (delta, x86 calls and jumps, ARM calls) given by type rather than as code. RAR 7's larger
//! dictionaries add distance codes but nothing else.
//!
//! Written from the format's description, as other free unpackers document it. Positions are kept as counts from
//! the start of the (solid) stream rather than places in the circular window.

use crate::{
    bits::{read_lengths, BitReader, Huffman},
    corrupt, Window,
};
use std::{
    collections::VecDeque,
    io::{self, Read},
};

const NC: usize = 306;
const LDC: usize = 16;
const RC: usize = 44;
const MAX_FILTER_BLOCK: u32 = 0x40_0000;
const MAX_FILTERS: usize = 8192;

#[derive(Clone, Copy)]
enum Kind {
    Delta(usize),
    E8,
    E8E9,
    Arm,
}

struct Pending {
    start: u64,
    len: u32,
    kind: Kind,
}

/// The decoder, kept from file to file of a solid archive
#[derive(Default)]
pub(crate) struct Rar50 {
    win: Option<Window>,
    flushed: u64,
    old_dist: [u64; 4],
    last_length: u32,
    /// Literals and lengths, distances, distances' low bits, lengths of repeated distances
    tables: Option<Box<[Huffman; 4]>>,
    /// Distance codes: 64, or 80 for RAR 7
    dc: usize,
    pending: VecDeque<Pending>,
    /// Where the current block ends, in bits from the start of the file's data
    block_end: u64,
    last_block: bool,
}

impl Rar50 {
    pub fn new() -> Rar50 {
        Rar50::default()
    }

    /// Starts on a file of `size` bytes whose packed data is `data`; `solid` if it continues from the file before.
    /// `window` is the most the matches can reach back; `v7` for RAR 7's distance codes.
    pub fn file<R: Read>(&mut self, data: R, size: u64, solid: bool, window: u64, v7: bool) -> io::Result<File50<'_, R>> {
        let keep = solid && self.win.as_ref().map_or(false, |w| w.capacity() as u64 >= window);
        if !keep {
            self.win = None;
            self.win = Some(Window::try_new(window)?);
            self.old_dist = [0; 4];
            self.last_length = 0;
            self.tables = None;
        }
        self.dc = if v7 { 80 } else { 64 };
        self.pending.clear();
        let total = self.win.as_ref().unwrap().total;
        self.flushed = total;
        Ok(File50 { d: self, bits: BitReader::new(data), start: total, end: total + size, out: Vec::new(), out_pos: 0, need_block: true, done: false })
    }

    fn read_block_header<R: Read>(&mut self, bits: &mut BitReader<R>) -> io::Result<()> {
        bits.align();
        let flags = bits.bits(8)?;
        let count = ((flags >> 3) & 3) + 1;
        if count == 4 {
            return Err(corrupt("RAR block"))
        }
        let check = bits.bits(8)?;
        let mut size = 0u32;
        for i in 0..count {
            size |= bits.bits(8)? << (8 * i);
        }
        if (0x5A ^ flags ^ size ^ (size >> 8) ^ (size >> 16)) as u8 != check as u8 {
            return Err(corrupt("RAR block"))
        }
        let start = bits.taken() / 8;
        self.block_end = (start + u64::from(size)) * 8 - 8 + u64::from((flags & 7) + 1);
        self.last_block = flags & 0x40 != 0;
        if flags & 0x80 != 0 {
            let lengths = read_lengths(bits, &[], NC + self.dc + LDC + RC)?;
            let (dist, low) = (NC + self.dc, NC + self.dc + LDC);
            self.tables = Some(Box::new([
                Huffman::new(&lengths[..NC])?,
                Huffman::new(&lengths[NC..dist])?,
                Huffman::new(&lengths[dist..low])?,
                Huffman::new(&lengths[low..])?,
            ]));
        } else if self.tables.is_none() {
            return Err(corrupt("RAR code table"))
        }
        Ok(())
    }

    fn copy(&mut self, len: u32, dist: u64) -> io::Result<()> {
        let win = self.win.as_mut().unwrap();
        let dist = usize::try_from(dist).map_err(|_| corrupt("RAR distance"))?;
        if !win.reaches(dist) {
            return Err(corrupt("RAR distance"))
        }
        win.copy(dist, len as usize);
        Ok(())
    }

    /// Decodes until `target` bytes in all; `Ok(false)` when the file's data has ended
    fn decode<R: Read>(&mut self, bits: &mut BitReader<R>, target: u64, need_block: &mut bool) -> io::Result<bool> {
        if *need_block {
            self.read_block_header(bits)?;
            *need_block = false;
        }
        let room = self.win.as_ref().unwrap().capacity() as u64 - 0x2000;
        loop {
            let total = self.win.as_ref().unwrap().total;
            if total >= target || total - self.flushed >= room {
                return Ok(true)
            }
            while bits.taken() >= self.block_end {
                if self.last_block {
                    return Ok(false)
                }
                self.read_block_header(bits)?;
            }
            if bits.overrun() {
                return Err(io::ErrorKind::UnexpectedEof.into())
            }
            let tables = self.tables.as_ref().unwrap();
            let main = tables[0].decode(bits)?;
            if main < 256 {
                self.win.as_mut().unwrap().put(main as u8);
                continue
            }
            if main >= 262 {
                let mut len = slot_to_length(bits, main - 262)?;
                let slot = tables[1].decode(bits)?;
                let mut dist: u64 = 1;
                let extra;
                if slot < 4 {
                    extra = 0;
                    dist += u64::from(slot);
                } else {
                    extra = slot / 2 - 1;
                    dist += u64::from(2 | (slot & 1)) << extra;
                }
                if extra > 0 {
                    if extra >= 4 {
                        if extra > 4 {
                            dist += bits.bits64(extra - 4)? << 4;
                        }
                        dist += u64::from(tables[2].decode(bits)?);
                    } else {
                        dist += u64::from(bits.bits(extra)?);
                    }
                }
                if dist > 0x100 {
                    len += 1;
                    if dist > 0x2000 {
                        len += 1;
                        if dist > 0x40000 {
                            len += 1;
                        }
                    }
                }
                self.old_dist.copy_within(0..3, 1);
                self.old_dist[0] = dist;
                self.last_length = len;
                self.copy(len, dist)?;
                continue
            }
            match main {
                256 => {
                    let start = filter_number(bits)?;
                    let mut len = filter_number(bits)?;
                    if len > MAX_FILTER_BLOCK {
                        len = 0;
                    }
                    let kind = match bits.bits(3)? {
                        0 => Kind::Delta(bits.bits(5)? as usize + 1),
                        1 => Kind::E8,
                        2 => Kind::E8E9,
                        3 => Kind::Arm,
                        _ => return Err(corrupt("RAR filter")),
                    };
                    if self.pending.len() >= MAX_FILTERS {
                        return Err(corrupt("RAR filter"))
                    }
                    let total = self.win.as_ref().unwrap().total;
                    self.pending.push_back(Pending { start: total + u64::from(start), len, kind });
                },
                257 => {
                    if self.last_length != 0 {
                        self.copy(self.last_length, self.old_dist[0])?;
                    }
                },
                _ => {
                    let n = (main - 258) as usize;
                    let dist = self.old_dist[n];
                    self.old_dist.copy_within(0..n, 1);
                    self.old_dist[0] = dist;
                    let slot = tables[3].decode(bits)?;
                    let len = slot_to_length(bits, slot)?;
                    self.last_length = len;
                    self.copy(len, dist)?;
                },
            }
        }
    }

    /// Hands out what has been decoded, through the filters whose blocks are complete, into `out`; bytes past
    /// `end` (the end of the file) are dropped
    fn flush(&mut self, out: &mut Vec<u8>, file_start: u64, end: u64) -> io::Result<()> {
        loop {
            let total = self.win.as_ref().unwrap().total;
            let Some(f) = self.pending.front() else { return Ok(self.emit_raw(out, total, end)) };
            if f.start < self.flushed {
                self.pending.pop_front();
                continue
            }
            if f.start >= total {
                return Ok(self.emit_raw(out, total, end))
            }
            let (start, len) = (f.start, u64::from(f.len));
            self.emit_raw(out, start, end);
            if start + len > total {
                return Ok(())
            }
            let f = self.pending.pop_front().unwrap();
            if len > 0 {
                let mut data = vec![0u8; len as usize];
                self.win.as_ref().unwrap().read_abs(start, &mut data);
                let data = apply(data, f.kind, (start - file_start) as u32);
                if start < end {
                    let keep = (len.min(end - start)) as usize;
                    out.extend_from_slice(&data[..keep]);
                }
            }
            self.flushed = start + len;
        }
    }

    fn emit_raw(&mut self, out: &mut Vec<u8>, upto: u64, end: u64) {
        let stop = upto.min(end);
        if stop > self.flushed {
            let n = (stop - self.flushed) as usize;
            let at = out.len();
            out.resize(at + n, 0);
            self.win.as_ref().unwrap().read_abs(self.flushed, &mut out[at..]);
        }
        self.flushed = self.flushed.max(upto);
    }
}

fn slot_to_length<R: Read>(bits: &mut BitReader<R>, slot: u32) -> io::Result<u32> {
    if slot < 8 {
        return Ok(2 + slot)
    }
    let extra = slot / 4 - 1;
    Ok(2 + ((4 | (slot & 3)) << extra) + bits.bits(extra)?)
}

/// A filter's position or length: 1 to 4 bytes, low first, after 2 bits giving how many
fn filter_number<R: Read>(bits: &mut BitReader<R>) -> io::Result<u32> {
    let count = bits.bits(2)? + 1;
    let mut v = 0u32;
    for i in 0..count {
        v |= bits.bits(8)? << (8 * i);
    }
    Ok(v)
}

/// Undoes a filter on its block, which starts `file_pos` bytes into the file
fn apply(mut data: Vec<u8>, kind: Kind, file_pos: u32) -> Vec<u8> {
    match kind {
        Kind::E8 | Kind::E8E9 => {
            const FILE_SIZE: u32 = 0x100_0000;
            let second = if matches!(kind, Kind::E8E9) { 0xE9 } else { 0xE8 };
            let mut pos = 0;
            while pos + 4 < data.len() {
                let b = data[pos];
                pos += 1;
                if b == 0xE8 || b == second {
                    let offset = (pos as u32).wrapping_add(file_pos) % FILE_SIZE;
                    let addr = u32::from_le_bytes(data[pos..pos + 4].try_into().unwrap());
                    if addr & 0x8000_0000 != 0 {
                        if addr.wrapping_add(offset) & 0x8000_0000 == 0 {
                            data[pos..pos + 4].copy_from_slice(&addr.wrapping_add(FILE_SIZE).to_le_bytes());
                        }
                    } else if addr.wrapping_sub(FILE_SIZE) & 0x8000_0000 != 0 {
                        data[pos..pos + 4].copy_from_slice(&addr.wrapping_sub(offset).to_le_bytes());
                    }
                    pos += 4;
                }
            }
            data
        },
        Kind::Arm => {
            let mut pos = 0;
            while pos + 3 < data.len() {
                if data[pos + 3] == 0xEB {
                    let offset = u32::from(data[pos]) | u32::from(data[pos + 1]) << 8 | u32::from(data[pos + 2]) << 16;
                    let offset = offset.wrapping_sub(file_pos.wrapping_add(pos as u32) / 4);
                    data[pos] = offset as u8;
                    data[pos + 1] = (offset >> 8) as u8;
                    data[pos + 2] = (offset >> 16) as u8;
                }
                pos += 4;
            }
            data
        },
        Kind::Delta(channels) => {
            let mut out = vec![0u8; data.len()];
            let mut src = 0;
            for channel in 0..channels {
                let mut prev = 0u8;
                let mut dest = channel;
                while dest < data.len() {
                    prev = prev.wrapping_sub(data[src]);
                    out[dest] = prev;
                    src += 1;
                    dest += channels;
                }
            }
            out
        },
    }
}

/// One file's data, as it is decoded
pub(crate) struct File50<'d, R> {
    d: &'d mut Rar50,
    bits: BitReader<R>,
    start: u64,
    end: u64,
    out: Vec<u8>,
    out_pos: usize,
    need_block: bool,
    done: bool,
}

impl<R: Read> File50<'_, R> {
    fn step(&mut self) -> io::Result<()> {
        let chunk = (self.d.win.as_ref().unwrap().capacity() as u64 / 4).clamp(1 << 16, 1 << 20);
        let before = self.d.win.as_ref().unwrap().total;
        let finished = match self.d.decode(&mut self.bits, before + chunk, &mut self.need_block) {
            Ok(more) => !more,
            Err(_) if self.d.win.as_ref().unwrap().total >= self.end => true,
            Err(e) => return Err(e),
        };
        let flushed = self.d.flushed;
        self.d.flush(&mut self.out, self.start, self.end)?;
        if finished {
            self.done = true;
        } else if self.d.win.as_ref().unwrap().total == before && self.d.flushed == flushed {
            return Err(corrupt("RAR filter"))
        }
        Ok(())
    }

    /// Reads on to the end of the file's data, for the next file of a solid archive
    pub fn finish(mut self) {
        while !self.done && self.d.win.as_ref().unwrap().total < self.end + (1 << 20) {
            self.out.clear();
            if self.step().is_err() {
                break
            }
        }
    }
}

impl<R: Read> Read for File50<'_, R> {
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
