//! LZX, the compression in CAB files that IExpress self-extractors (and Microsoft's installers) are made with.
//!
//! Written from Microsoft's published descriptions of the format (the Cabinet SDK's LZX notes and the [MS-PATCH]
//! open specification, whose LZX DELTA extends it): LZ77 over a window of 2^15 to 2^21 bytes, with matches and
//! literals coded by canonical Huffman codes that are sent as differences from the previous block's, three
//! repeated offsets, and x86 CALL instructions (E8) turned back from absolute to relative addresses.
//!
//! The input is read as 16-bit little-endian words, each taken from its most significant bit. Output comes in
//! frames of 32 KB; each frame's input ends on a word boundary, and no match crosses a frame's end.

use crate::corrupt;
use std::io::{self, Read};

pub const FRAME: usize = 32768;

/// Symbols of the main code: 256 literals, then 8 match lengths for each position slot
const LITERALS: usize = 256;
/// Symbols of the length code, for match lengths past the 7 the main code holds
const LENGTHS: usize = 249;
/// Runs in the code-length codes can write a little past the end they were asked for (as Microsoft's decoder
/// allows); the tables have this much room for that
const SPARE: usize = 64;

/// Position slots for each window size, from 2^15 to 2^21 bytes
const SLOTS: [usize; 7] = [30, 32, 34, 36, 38, 42, 50];

/// How many extra bits each position slot's offsets take
const EXTRA: [u8; 50] = {
    let mut extra = [0u8; 50];
    let mut i = 4;
    while i < 50 {
        let bits = (i / 2 - 1) as u8;
        extra[i] = if bits > 17 { 17 } else { bits };
        i += 1;
    }
    extra
};

/// The first offset (plus 2) of each position slot
const BASE: [u32; 50] = {
    let mut base = [0u32; 50];
    let mut i = 1;
    while i < 50 {
        base[i] = base[i - 1] + (1 << EXTRA[i - 1]);
        i += 1;
    }
    base
};

/// Reads 16-bit little-endian words, most significant bit first; zero words after the input ends
struct Bits<R> {
    src: R,
    buf: Box<[u8]>,
    pos: usize,
    len: usize,
    ended: bool,
    /// Bits not taken yet, the next one at the top. Always whole words, less what has been taken of the first.
    acc: u64,
    count: u32,
    /// The second byte of a word whose first byte `raw` has handed out
    half: Option<u8>,
    /// Bytes the input had, and bits (counting raw bytes as 8) taken so far
    real: u64,
    taken: u64,
}

impl<R: Read> Bits<R> {
    fn new(src: R) -> Self {
        Bits {
            src,
            buf: vec![0; 1 << 16].into_boxed_slice(),
            pos: 0,
            len: 0,
            ended: false,
            acc: 0,
            count: 0,
            half: None,
            real: 0,
            taken: 0,
        }
    }

    #[inline]
    fn byte(&mut self) -> io::Result<u8> {
        if self.pos == self.len {
            if self.ended {
                return Ok(0)
            }
            self.load()?;
            if self.pos == self.len {
                return Ok(0)
            }
        }
        self.pos += 1;
        self.real += 1;
        Ok(self.buf[self.pos - 1])
    }

    #[cold]
    fn load(&mut self) -> io::Result<()> {
        loop {
            match self.src.read(&mut self.buf) {
                Ok(0) => {
                    self.ended = true;
                    return Ok(())
                },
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

    #[inline]
    fn refill(&mut self) -> io::Result<()> {
        while self.count <= 48 {
            let lo = self.byte()?;
            let hi = self.byte()?;
            self.acc |= u64::from(u16::from_le_bytes([lo, hi])) << (48 - self.count);
            self.count += 16;
        }
        Ok(())
    }

    /// The next `n` bits (1 to 17) without taking them
    #[inline]
    fn peek(&mut self, n: u32) -> io::Result<u32> {
        if self.count < n {
            self.refill()?;
        }
        Ok((self.acc >> (64 - n)) as u32)
    }

    #[inline]
    fn skip(&mut self, n: u32) {
        self.acc <<= n;
        self.count -= n;
        self.taken += u64::from(n);
    }

    /// Takes `n` bits (0 to 17)
    #[inline]
    fn bits(&mut self, n: u32) -> io::Result<u32> {
        if n == 0 {
            return Ok(0)
        }
        let v = self.peek(n)?;
        self.skip(n);
        Ok(v)
    }

    /// Skips the rest of the word being read, if any of it has been taken (at the end of each frame)
    fn align(&mut self) {
        let n = self.count % 16;
        self.skip(n);
    }

    /// Skips to the start of the next word before an uncompressed block's bytes: 1 to 16 bits, so a whole word if
    /// already at the start of one
    fn align_for_bytes(&mut self) -> io::Result<()> {
        let n = self.count % 16;
        if n != 0 {
            self.skip(n);
        } else {
            self.bits(16)?;
        }
        Ok(())
    }

    /// Takes whole bytes, in the order they are stored, from a point where the bits are at a word's start
    fn raw(&mut self, out: &mut [u8]) -> io::Result<()> {
        let mut i = 0;
        while i < out.len() {
            if let Some(b) = self.half.take() {
                out[i] = b;
                self.taken += 8;
                i += 1;
            } else if self.count >= 16 {
                let w = self.peek(16)?;
                self.skip(16);
                self.taken -= 8; // counted again as the second byte comes out
                out[i] = w as u8;
                self.half = Some((w >> 8) as u8);
                i += 1;
            } else if self.count == 0 {
                // Nothing buffered: straight from the input
                let n = (out.len() - i).min(self.len - self.pos);
                if n == 0 {
                    out[i] = self.byte()?;
                    self.taken += 8;
                    i += 1;
                } else {
                    out[i..i + n].copy_from_slice(&self.buf[self.pos..self.pos + n]);
                    self.pos += n;
                    self.real += n as u64;
                    self.taken += 8 * n as u64;
                    i += n;
                }
            } else {
                return Err(corrupt("LZX uncompressed block"))
            }
        }
        Ok(())
    }

    /// Whether more has been taken than the input had (allowing the one word of padding Microsoft's decoder does)
    fn overrun(&self) -> bool {
        self.taken > (self.real + 2) * 8
    }
}

/// Codes are looked up this many bits at a time first
const QUICK: u32 = 10;

/// A canonical Huffman code: each length's codes numbered in order of their symbols, shorter codes first
struct Code {
    /// For each `QUICK`-bit start: the symbol and its code's length, as `symbol << 5 | length`; 0 if longer
    quick: Box<[u16]>,
    /// For each length: one past the last code of that length or shorter, as 16 bits
    limit: [u32; 17],
    /// For each length: its first code, and where its symbols start in `symbols`
    first: [u32; 17],
    start: [u32; 17],
    symbols: Box<[u16]>,
}

impl Code {
    /// The code with these lengths (0 for symbols that aren't used, else 1 to 16)
    fn new(lengths: &[u8]) -> io::Result<Code> {
        let mut count = [0u32; 17];
        for &l in lengths {
            if l > 16 {
                return Err(corrupt("LZX code table"))
            }
            count[usize::from(l)] += 1;
        }
        count[0] = 0;
        let (mut limit, mut first, mut start) = ([0u32; 17], [0u32; 17], [0u32; 17]);
        let (mut code, mut index) = (0u32, 0u32);
        for l in 1..=16 {
            first[l] = code;
            start[l] = index;
            code += count[l];
            index += count[l];
            if code > 1 << l {
                return Err(corrupt("LZX code table"))
            }
            limit[l] = code << (16 - l);
            code <<= 1;
        }
        let mut next = start;
        let mut symbols = vec![0u16; index as usize];
        for (symbol, &l) in lengths.iter().enumerate() {
            let l = usize::from(l);
            if l != 0 {
                symbols[next[l] as usize] = symbol as u16;
                next[l] += 1;
            }
        }
        let mut quick = vec![0u16; 1 << QUICK];
        for (prefix, entry) in quick.iter_mut().enumerate() {
            let v = (prefix as u32) << (16 - QUICK);
            for l in 1..=QUICK as usize {
                if v < limit[l] {
                    let symbol = symbols[(start[l] + (v >> (16 - l)) - first[l]) as usize];
                    *entry = symbol << 5 | l as u16;
                    break
                }
            }
        }
        Ok(Code { quick: quick.into_boxed_slice(), limit, first, start, symbols: symbols.into_boxed_slice() })
    }

    #[inline]
    fn decode<R: Read>(&self, bits: &mut Bits<R>) -> io::Result<u32> {
        let v = bits.peek(16)?;
        let q = self.quick[(v >> (16 - QUICK)) as usize];
        if q != 0 {
            bits.skip(u32::from(q & 31));
            return Ok(u32::from(q >> 5))
        }
        for l in QUICK as usize + 1..=16 {
            if v < self.limit[l] {
                bits.skip(l as u32);
                return Ok(u32::from(self.symbols[(self.start[l] + (v >> (16 - l)) - self.first[l]) as usize]))
            }
        }
        Err(corrupt("LZX code"))
    }
}

/// Reads the lengths of `lens[first..last]` as differences from what they were: first the 20 lengths (4 bits
/// each) of the code the differences are written in, then the differences, with runs of zeros and of one value
fn read_lengths<R: Read>(bits: &mut Bits<R>, lens: &mut [u8], first: usize, last: usize) -> io::Result<()> {
    let mut pre = [0u8; 20];
    for p in pre.iter_mut() {
        *p = bits.bits(4)? as u8;
    }
    let pre = Code::new(&pre)?;
    let mut x = first;
    while x < last {
        let (run, value) = match pre.decode(bits)? {
            17 => (bits.bits(4)? as usize + 4, 0),
            18 => (bits.bits(5)? as usize + 20, 0),
            19 => {
                let run = bits.bits(1)? as usize + 4;
                let z = pre.decode(bits)? as u8;
                if z > 16 {
                    return Err(corrupt("LZX code table"))
                }
                (run, (lens[x] + 17 - z) % 17)
            },
            z => (1, (lens[x] + 17 - z as u8) % 17),
        };
        if x + run > lens.len() {
            return Err(corrupt("LZX code table"))
        }
        lens[x..x + run].fill(value);
        x += run;
    }
    Ok(())
}

#[derive(Clone, Copy, PartialEq)]
enum Block {
    /// Before the first block
    None,
    Verbatim,
    Aligned,
    Uncompressed,
}

pub struct Lzx<R> {
    bits: Bits<R>,
    window: Box<[u8]>,
    /// Where the next byte goes in the window
    pos: usize,
    /// Bytes decoded in all
    total: u64,
    slots: usize,
    /// The three most recent match offsets
    r: [u32; 3],
    main_lens: Box<[u8]>,
    length_lens: Box<[u8]>,
    main: Option<Code>,
    lengths: Option<Code>,
    aligned: Option<Code>,
    block: Block,
    /// Bytes left in the block, and its size (an odd-sized uncompressed block is followed by a byte of padding)
    left: u32,
    size: u32,
    started: bool,
    /// The size the E8 translation was made with (0 for none), and where it has got
    e8_size: i32,
    e8_pos: i64,
    frames: u32,
}

impl<R: Read> Lzx<R> {
    /// A decoder with a window of 2^`window_bits` bytes (15 to 21)
    pub fn new(src: R, window_bits: u32) -> io::Result<Self> {
        if !(15..=21).contains(&window_bits) {
            return Err(io::Error::new(io::ErrorKind::Unsupported, format!("LZX window {}", window_bits)))
        }
        let slots = SLOTS[(window_bits - 15) as usize];
        let size = 1usize << window_bits;
        let mut window = Vec::new();
        window.try_reserve_exact(size).map_err(|_| io::Error::new(io::ErrorKind::OutOfMemory, "not enough memory"))?;
        window.resize(size, 0);
        Ok(Lzx {
            bits: Bits::new(src),
            window: window.into_boxed_slice(),
            pos: 0,
            total: 0,
            slots,
            r: [1, 1, 1],
            main_lens: vec![0; LITERALS + slots * 8 + SPARE].into_boxed_slice(),
            length_lens: vec![0; LENGTHS + SPARE].into_boxed_slice(),
            main: None,
            lengths: None,
            aligned: None,
            block: Block::None,
            left: 0,
            size: 0,
            started: false,
            e8_size: 0,
            e8_pos: 0,
            frames: 0,
        })
    }

    /// Decodes the next frame, of `frame` bytes (32 KB, or less for the last one), into `out`, replacing what it
    /// held
    pub fn frame(&mut self, frame: usize, out: &mut Vec<u8>) -> io::Result<()> {
        out.clear();
        if frame > FRAME || self.pos + frame > self.window.len() {
            return Err(corrupt("LZX block size"))
        }
        if frame == 0 {
            return Ok(())
        }
        if !self.started {
            if self.bits.bits(1)? == 1 {
                let high = self.bits.bits(16)?;
                let low = self.bits.bits(16)?;
                self.e8_size = (high << 16 | low) as i32;
            }
            self.started = true;
        }
        let start = self.pos;
        let end = start + frame;
        while self.pos < end {
            if self.left == 0 {
                self.next_block()?;
            }
            let run = (self.left as usize).min(end - self.pos);
            match self.block {
                Block::Uncompressed => {
                    let (pos, bits) = (self.pos, &mut self.bits);
                    bits.raw(&mut self.window[pos..pos + run])?;
                    self.pos += run;
                    self.total += run as u64;
                },
                block => self.decode(run, block == Block::Aligned)?,
            }
            self.left -= run as u32;
        }
        self.bits.align();
        if self.bits.overrun() {
            return Err(io::ErrorKind::UnexpectedEof.into())
        }
        out.extend_from_slice(&self.window[start..end]);
        if self.pos == self.window.len() {
            self.pos = 0;
        }
        // E8 translation covers the first 32768 frames (1 GB)
        if self.e8_size != 0 && self.frames < 32768 && frame > 10 {
            self.untranslate(out);
        }
        self.e8_pos += frame as i64;
        self.frames += 1;
        Ok(())
    }

    fn next_block(&mut self) -> io::Result<()> {
        if self.block == Block::Uncompressed && self.size & 1 == 1 {
            let mut pad = [0u8];
            self.bits.raw(&mut pad)?;
        }
        let kind = self.bits.bits(3)?;
        let high = self.bits.bits(16)?;
        let low = self.bits.bits(8)?;
        self.size = high << 8 | low;
        self.left = self.size;
        match kind {
            1 | 2 => {
                if kind == 2 {
                    let mut lens = [0u8; 8];
                    for l in lens.iter_mut() {
                        *l = self.bits.bits(3)? as u8;
                    }
                    self.aligned = Some(Code::new(&lens)?);
                }
                let main_end = LITERALS + self.slots * 8;
                read_lengths(&mut self.bits, &mut self.main_lens, 0, LITERALS)?;
                read_lengths(&mut self.bits, &mut self.main_lens, LITERALS, main_end)?;
                self.main = Some(Code::new(&self.main_lens[..main_end])?);
                read_lengths(&mut self.bits, &mut self.length_lens, 0, LENGTHS)?;
                // The length code may be empty, if no match is longer than the main code's lengths reach
                self.lengths = if self.length_lens[..LENGTHS].iter().any(|&l| l != 0) {
                    Some(Code::new(&self.length_lens[..LENGTHS])?)
                } else {
                    None
                };
                self.block = if kind == 1 { Block::Verbatim } else { Block::Aligned };
            },
            3 => {
                self.bits.align_for_bytes()?;
                let mut r = [0u8; 12];
                self.bits.raw(&mut r)?;
                for (i, v) in r.chunks_exact(4).enumerate() {
                    self.r[i] = u32::from_le_bytes([v[0], v[1], v[2], v[3]]);
                }
                self.block = Block::Uncompressed;
            },
            _ => return Err(corrupt("LZX block type")),
        }
        Ok(())
    }

    /// Decodes literals and matches until `run` more bytes are in the window
    fn decode(&mut self, run: usize, aligned_block: bool) -> io::Result<()> {
        let main = self.main.as_ref().ok_or_else(|| corrupt("LZX code"))?;
        let bits = &mut self.bits;
        let window = &mut self.window;
        let size = window.len();
        let end = self.pos + run;
        let mut pos = self.pos;
        let mut r = self.r;
        while pos < end {
            let symbol = main.decode(bits)? as usize;
            if symbol < LITERALS {
                window[pos] = symbol as u8;
                pos += 1;
                continue
            }
            let symbol = symbol - LITERALS;
            let mut length = symbol & 7;
            if length == 7 {
                let lengths = self.lengths.as_ref().ok_or_else(|| corrupt("LZX length code"))?;
                length += lengths.decode(bits)? as usize;
            }
            length += 2;
            let slot = symbol >> 3;
            let offset = match slot {
                0 => r[0],
                1 => {
                    r.swap(0, 1);
                    r[0]
                },
                2 => {
                    r.swap(0, 2);
                    r[0]
                },
                _ => {
                    let extra = u32::from(EXTRA[slot]);
                    let mut offset = BASE[slot] - 2;
                    if aligned_block && extra >= 3 {
                        let aligned = self.aligned.as_ref().ok_or_else(|| corrupt("LZX code"))?;
                        offset += bits.bits(extra - 3)? << 3;
                        offset += aligned.decode(bits)?;
                    } else {
                        offset += bits.bits(extra)?;
                    }
                    r[2] = r[1];
                    r[1] = r[0];
                    r[0] = offset;
                    offset
                },
            } as usize;
            let written = self.total + (pos - self.pos) as u64;
            if length > end - pos || offset == 0 || offset as u64 > written || offset > size {
                return Err(corrupt("LZX match"))
            }
            let from = if pos >= offset { pos - offset } else { pos + size - offset };
            if from + length <= size && (from + length <= pos || from >= pos) {
                // Doesn't wrap, and doesn't read what it writes: one copy
                window.copy_within(from..from + length, pos);
            } else {
                for i in 0..length {
                    window[pos + i] = window[(from + i) & (size - 1)];
                }
            }
            pos += length;
        }
        self.total += run as u64;
        self.pos = pos;
        self.r = r;
        Ok(())
    }

    /// Turns the operands of x86 CALL instructions (E8) back from the absolute addresses the compressor made them
    fn untranslate(&self, out: &mut [u8]) {
        let size = i64::from(self.e8_size);
        let mut i = 0;
        while i < out.len() - 10 {
            if out[i] != 0xE8 {
                i += 1;
                continue
            }
            let at = self.e8_pos + i as i64;
            let absolute = i64::from(i32::from_le_bytes([out[i + 1], out[i + 2], out[i + 3], out[i + 4]]));
            if absolute >= -at && absolute < size {
                let relative = if absolute >= 0 { absolute - at } else { absolute + size };
                out[i + 1..i + 5].copy_from_slice(&(relative as i32).to_le_bytes());
            }
            i += 5;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Writes bits most significant first into 16-bit little-endian words, as the decoder reads them
    struct Writer {
        words: Vec<u16>,
        acc: u32,
        count: u32,
    }

    impl Writer {
        fn new() -> Self {
            Writer { words: Vec::new(), acc: 0, count: 0 }
        }

        fn put(&mut self, value: u32, n: u32) {
            for i in (0..n).rev() {
                self.acc = self.acc << 1 | (value >> i & 1);
                self.count += 1;
                if self.count == 16 {
                    self.words.push(self.acc as u16);
                    self.acc = 0;
                    self.count = 0;
                }
            }
        }

        fn align(&mut self) {
            if self.count != 0 {
                self.put(0, 16 - self.count);
            }
        }

        fn bytes(mut self) -> Vec<u8> {
            self.align();
            self.words.iter().flat_map(|w| w.to_le_bytes()).collect()
        }
    }

    #[test]
    fn tables() {
        assert_eq!(&EXTRA[..8], &[0, 0, 0, 0, 1, 1, 2, 2]);
        assert_eq!(EXTRA[36], 17);
        assert_eq!(EXTRA[49], 17);
        assert_eq!(&BASE[..8], &[0, 1, 2, 3, 4, 6, 8, 12]);
        assert_eq!(BASE[30], 32768);
        assert_eq!(BASE[49], 1966080);
    }

    #[test]
    fn uncompressed_block() {
        // No E8 translation; an uncompressed block of 5 bytes with R0..R2 = 1
        let mut w = Writer::new();
        w.put(0, 1);
        w.put(3, 3);
        w.put(0, 16);
        w.put(5, 8);
        w.align(); // 4 bits of padding up to the word's end
        let mut data = w.bytes();
        for r in [1u32, 1, 1] {
            data.extend_from_slice(&r.to_le_bytes());
        }
        data.extend_from_slice(b"hello\0");
        let mut lzx = Lzx::new(&data[..], 15).unwrap();
        let mut out = Vec::new();
        lzx.frame(5, &mut out).unwrap();
        assert_eq!(out, b"hello");
    }

    #[test]
    fn verbatim_block_with_a_match() {
        // Main code: every symbol of 'a', 'b' and the match "length 3, repeat offset R0 (1)" ... written with a
        // code where 'a', 'b' and symbol 256 + 1 (length 3, slot 0) have 2-bit codes, and 256 + 0*8 + 0 too
        let main_end = LITERALS + 30 * 8;
        let mut lens = vec![0u8; main_end];
        lens[b'a' as usize] = 2;
        lens[b'b' as usize] = 2;
        lens[256] = 2; // slot 0 (R0), length 2
        lens[257] = 2; // slot 0 (R0), length 3
        let mut w = Writer::new();
        w.put(0, 1); // no E8
        w.put(1, 3); // verbatim
        w.put(0, 16);
        w.put(7, 8); // 7 bytes
        // Each part of the main code's lengths: a pre-code where symbol z has a 5-bit code z (only 0..=15, 17, 18
        // used); writing lengths as differences from 0: (0 - l) mod 17
        let write_part = |w: &mut Writer, part: &[u8]| {
            // Pre-code: lengths 5 for symbols 0..=19 would oversubscribe; use 5 bits for 0..16 (17 symbols) plus
            // 17, 18 ... simpler: all 20 symbols get length 5 (20 <= 32 codes)
            for _ in 0..20 {
                w.put(5, 4);
            }
            for &l in part {
                let z = (17 - u32::from(l)) % 17;
                w.put(z, 5);
            }
        };
        write_part(&mut w, &lens[..256]);
        write_part(&mut w, &lens[256..]);
        // Length code: all zero (no long matches)
        let length_lens = vec![0u8; LENGTHS];
        write_part(&mut w, &length_lens);
        // Codes: canonical order 'a' (97), 'b' (98), 256, 257 -> 00, 01, 10, 11
        w.put(0b00, 2); // a
        w.put(0b01, 2); // b
        w.put(0b11, 2); // match length 3 at R0 = 1: "bbb"
        w.put(0b00, 2); // a
        w.put(0b01, 2); // b
        let data = w.bytes();
        let mut lzx = Lzx::new(&data[..], 15).unwrap();
        let mut out = Vec::new();
        lzx.frame(7, &mut out).unwrap();
        assert_eq!(out, b"abbbbab");
    }

    #[test]
    fn e8_translation() {
        let lzx = Lzx { e8_size: 1000, e8_pos: 0, ..Lzx::new(&[][..], 15).unwrap() };
        // A CALL at 2 to address 100: relative 100 - 2 = 98 after untranslating
        let mut out = vec![0u8; 20];
        out[2] = 0xE8;
        out[3..7].copy_from_slice(&100i32.to_le_bytes());
        lzx.untranslate(&mut out);
        assert_eq!(i32::from_le_bytes([out[3], out[4], out[5], out[6]]), 98);
    }
}
