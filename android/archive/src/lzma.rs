//! LZMA and LZMA2, from Igor Pavlov's LZMA specification (lzma-specification.txt, public domain) and the LZMA2
//! chunk format as 7-Zip and xz write it.

use crate::{corrupt, ByteIn, Window};
use std::io::{self, Read};

const PROB_INIT: u16 = 1024;

/// The range decoder; it owns the compressed input (LZMA2 also reads its chunk headers from it)
pub(crate) struct Rc<R> {
    range: u32,
    code: u32,
    pub input: ByteIn<R>,
}

impl<R: Read> Rc<R> {
    pub fn new(input: ByteIn<R>) -> Self {
        Rc { range: 0xFFFF_FFFF, code: 0, input }
    }

    pub fn init(&mut self) -> io::Result<()> {
        let first = self.input.byte()?;
        self.code = 0;
        for _ in 0..4 {
            self.code = (self.code << 8) | u32::from(self.input.byte()?);
        }
        self.range = 0xFFFF_FFFF;
        if first != 0 || self.code == self.range {
            return Err(corrupt("start of LZMA data"))
        }
        Ok(())
    }

    #[inline]
    fn normalize(&mut self) -> io::Result<()> {
        if self.range < 1 << 24 {
            self.range <<= 8;
            self.code = (self.code << 8) | u32::from(self.input.byte()?);
        }
        Ok(())
    }

    #[inline]
    pub fn bit(&mut self, p: &mut u16) -> io::Result<u32> {
        let bound = (self.range >> 11) * u32::from(*p);
        let bit = if self.code < bound {
            self.range = bound;
            *p += (2048 - *p) >> 5;
            0
        } else {
            self.range -= bound;
            self.code -= bound;
            *p -= *p >> 5;
            1
        };
        self.normalize()?;
        Ok(bit)
    }

    fn direct(&mut self, count: u32) -> io::Result<u32> {
        let mut result = 0u32;
        for _ in 0..count {
            self.range >>= 1;
            self.code = self.code.wrapping_sub(self.range);
            let t = 0u32.wrapping_sub(self.code >> 31);
            self.code = self.code.wrapping_add(self.range & t);
            self.normalize()?;
            result = (result << 1).wrapping_add(t.wrapping_add(1));
        }
        Ok(result)
    }

    #[inline]
    fn tree(&mut self, probs: &mut [u16], bits: u32) -> io::Result<u32> {
        let mut m = 1usize;
        for _ in 0..bits {
            m = (m << 1) + self.bit(&mut probs[m])? as usize;
        }
        Ok(m as u32 - (1 << bits))
    }

    fn reverse_tree(&mut self, probs: &mut [u16], bits: u32) -> io::Result<u32> {
        let mut m = 1usize;
        let mut symbol = 0u32;
        for i in 0..bits {
            let bit = self.bit(&mut probs[m])?;
            m = (m << 1) + bit as usize;
            symbol |= bit << i;
        }
        Ok(symbol)
    }
}

struct Len {
    choice: u16,
    choice2: u16,
    low: [[u16; 8]; 16],
    mid: [[u16; 8]; 16],
    high: [u16; 256],
}

impl Len {
    fn new() -> Self {
        Len { choice: PROB_INIT, choice2: PROB_INIT, low: [[PROB_INIT; 8]; 16], mid: [[PROB_INIT; 8]; 16], high: [PROB_INIT; 256] }
    }

    fn decode<R: Read>(&mut self, rc: &mut Rc<R>, pos_state: usize) -> io::Result<u32> {
        if rc.bit(&mut self.choice)? == 0 {
            return rc.tree(&mut self.low[pos_state], 3)
        }
        if rc.bit(&mut self.choice2)? == 0 {
            return Ok(8 + rc.tree(&mut self.mid[pos_state], 3)?)
        }
        Ok(16 + rc.tree(&mut self.high, 8)?)
    }
}

/// The decoder's model and state, apart from the window and the input
pub(crate) struct Lzma {
    lc: u32,
    lp: u32,
    pb: u32,
    literal: Vec<u16>,
    is_match: [u16; 192],
    is_rep: [u16; 12],
    is_rep_g0: [u16; 12],
    is_rep_g1: [u16; 12],
    is_rep_g2: [u16; 12],
    is_rep0_long: [u16; 192],
    pos_slot: [[u16; 64]; 4],
    pos_special: [u16; 115],
    align: [u16; 16],
    len: Len,
    rep_len: Len,
    state: usize,
    reps: [u32; 4],
    /// Bytes of a match still to be copied (decoding stopped in the middle of it)
    pending: usize,
    /// Where in the window the dictionary was last reset (LZMA2); positions count from there
    base: u64,
}

impl Lzma {
    pub fn new(props: u8) -> io::Result<Self> {
        let mut lzma = Lzma {
            lc: 0,
            lp: 0,
            pb: 0,
            literal: Vec::new(),
            is_match: [PROB_INIT; 192],
            is_rep: [PROB_INIT; 12],
            is_rep_g0: [PROB_INIT; 12],
            is_rep_g1: [PROB_INIT; 12],
            is_rep_g2: [PROB_INIT; 12],
            is_rep0_long: [PROB_INIT; 192],
            pos_slot: [[PROB_INIT; 64]; 4],
            pos_special: [PROB_INIT; 115],
            align: [PROB_INIT; 16],
            len: Len::new(),
            rep_len: Len::new(),
            state: 0,
            reps: [0; 4],
            pending: 0,
            base: 0,
        };
        lzma.set_props(props)?;
        lzma.reset();
        Ok(lzma)
    }

    pub fn set_props(&mut self, props: u8) -> io::Result<()> {
        if props >= 9 * 5 * 5 {
            return Err(corrupt("LZMA properties"))
        }
        let props = u32::from(props);
        self.lc = props % 9;
        self.lp = (props / 9) % 5;
        self.pb = props / 45;
        self.literal.resize(0x300 << (self.lc + self.lp), PROB_INIT);
        Ok(())
    }

    /// Back to the starting probabilities and state (LZMA2's state reset)
    pub fn reset(&mut self) {
        self.literal.fill(PROB_INIT);
        self.is_match = [PROB_INIT; 192];
        self.is_rep = [PROB_INIT; 12];
        self.is_rep_g0 = [PROB_INIT; 12];
        self.is_rep_g1 = [PROB_INIT; 12];
        self.is_rep_g2 = [PROB_INIT; 12];
        self.is_rep0_long = [PROB_INIT; 192];
        self.pos_slot = [[PROB_INIT; 64]; 4];
        self.pos_special = [PROB_INIT; 115];
        self.align = [PROB_INIT; 16];
        self.len = Len::new();
        self.rep_len = Len::new();
        self.state = 0;
        self.reps = [0; 4];
        self.pending = 0;
    }

    /// Nothing before this point in the window may be referred to any more (LZMA2's dictionary reset)
    pub fn dict_reset(&mut self, window_total: u64) {
        self.base = window_total;
    }

    fn distance<R: Read>(&mut self, rc: &mut Rc<R>, len: u32) -> io::Result<u32> {
        let slot = rc.tree(&mut self.pos_slot[len.min(3) as usize], 6)?;
        if slot < 4 {
            return Ok(slot)
        }
        let direct = (slot >> 1) - 1;
        let mut dist = (2 | (slot & 1)) << direct;
        if slot < 14 {
            dist += rc.reverse_tree(&mut self.pos_special[(dist - slot) as usize..], direct)?;
        } else {
            dist += rc.direct(direct - 4)? << 4;
            dist += rc.reverse_tree(&mut self.align, 4)?;
        }
        Ok(dist)
    }

    /// Decodes until the window has `limit` bytes in all, or the end marker. Returns whether it was the marker.
    pub fn decode<R: Read>(&mut self, rc: &mut Rc<R>, win: &mut Window, limit: u64) -> io::Result<bool> {
        if self.pending > 0 {
            let n = self.pending.min((limit - win.total) as usize);
            win.copy(self.reps[0] as usize + 1, n);
            self.pending -= n;
        }
        let pb_mask = (1u64 << self.pb) - 1;
        let lp_mask = (1u64 << self.lp) - 1;
        while win.total < limit {
            let pos = win.total - self.base;
            let pos_state = (pos & pb_mask) as usize;
            let s = self.state;
            if rc.bit(&mut self.is_match[(s << 4) + pos_state])? == 0 {
                // A literal byte, coded with the one before (and after a match, with the byte at the last distance)
                let prev = if pos > 0 { win.get(1) } else { 0 };
                let base = 0x300 * ((((pos & lp_mask) as usize) << self.lc) + ((prev as usize) >> (8 - self.lc)));
                let probs = &mut self.literal[base..base + 0x300];
                let mut symbol = 1usize;
                if s >= 7 {
                    let mut match_byte = win.get(self.reps[0] as usize + 1) as usize;
                    loop {
                        let match_bit = (match_byte >> 7) & 1;
                        match_byte <<= 1;
                        let bit = rc.bit(&mut probs[((1 + match_bit) << 8) + symbol])? as usize;
                        symbol = (symbol << 1) | bit;
                        if match_bit != bit || symbol >= 0x100 {
                            break
                        }
                    }
                }
                while symbol < 0x100 {
                    symbol = (symbol << 1) | rc.bit(&mut probs[symbol])? as usize;
                }
                win.put((symbol - 0x100) as u8);
                self.state = if s < 4 { 0 } else if s < 10 { s - 3 } else { s - 6 };
                continue
            }
            let len;
            if rc.bit(&mut self.is_rep[s])? != 0 {
                if pos == 0 {
                    return Err(corrupt("LZMA"))
                }
                if rc.bit(&mut self.is_rep_g0[s])? == 0 {
                    if rc.bit(&mut self.is_rep0_long[(s << 4) + pos_state])? == 0 {
                        if u64::from(self.reps[0]) >= pos {
                            return Err(corrupt("LZMA distance"))
                        }
                        // One byte from the last distance
                        self.state = if s < 7 { 9 } else { 11 };
                        let b = win.get(self.reps[0] as usize + 1);
                        win.put(b);
                        continue
                    }
                } else {
                    let dist;
                    if rc.bit(&mut self.is_rep_g1[s])? == 0 {
                        dist = self.reps[1];
                    } else {
                        if rc.bit(&mut self.is_rep_g2[s])? == 0 {
                            dist = self.reps[2];
                        } else {
                            dist = self.reps[3];
                            self.reps[3] = self.reps[2];
                        }
                        self.reps[2] = self.reps[1];
                    }
                    self.reps[1] = self.reps[0];
                    self.reps[0] = dist;
                }
                if u64::from(self.reps[0]) >= pos || !win.reaches(self.reps[0] as usize + 1) {
                    return Err(corrupt("LZMA distance"))
                }
                len = self.rep_len.decode(rc, pos_state)?;
                self.state = if s < 7 { 8 } else { 11 };
            } else {
                self.reps[3] = self.reps[2];
                self.reps[2] = self.reps[1];
                self.reps[1] = self.reps[0];
                len = self.len.decode(rc, pos_state)?;
                self.state = if s < 7 { 7 } else { 10 };
                let dist = self.distance(rc, len)?;
                if dist == 0xFFFF_FFFF {
                    return Ok(true)
                }
                self.reps[0] = dist;
                if u64::from(dist) >= pos || !win.reaches(dist as usize + 1) {
                    return Err(corrupt("LZMA distance"))
                }
            }
            let len = len as usize + 2;
            let n = len.min((limit - win.total) as usize);
            win.copy(self.reps[0] as usize + 1, n);
            self.pending = len - n;
        }
        Ok(false)
    }
}

/// How big a window to keep: the dictionary, but no bigger than the data (at least 64 KiB, so the reader can always
/// take a whole step's output)
fn window_size(dict: u64, size: Option<u64>) -> u64 {
    let mut n = dict.max(1 << 16);
    if let Some(size) = size {
        n = n.min(size.max(1 << 16));
    }
    n
}

const STEP: u64 = 1 << 16;

/// An LZMA stream (7z's LZMA coder, ZIP's LZMA method): 5 bytes of properties, then the data
pub(crate) struct LzmaReader<R> {
    rc: Rc<R>,
    lzma: Lzma,
    win: Window,
    end: Option<u64>,
    done: bool,
}

impl<R: Read> LzmaReader<R> {
    pub fn new(input: R, props: &[u8], size: Option<u64>) -> io::Result<Self> {
        if props.len() < 5 {
            return Err(corrupt("LZMA properties"))
        }
        let dict = u32::from_le_bytes([props[1], props[2], props[3], props[4]]);
        let lzma = Lzma::new(props[0])?;
        let win = Window::try_new(window_size(dict.into(), size))?;
        let mut rc = Rc::new(ByteIn::new(input));
        if size != Some(0) {
            rc.init()?;
        }
        Ok(LzmaReader { rc, lzma, win, end: size, done: size == Some(0) })
    }
}

impl<R: Read> Read for LzmaReader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0)
        }
        if self.win.pending() == 0 {
            if self.done {
                return Ok(0)
            }
            let step = (self.win.capacity() as u64).min(STEP);
            let limit = match self.end {
                Some(end) => end.min(self.win.total + step),
                None => self.win.total + step,
            };
            if limit == self.win.total {
                self.done = true;
                return Ok(0)
            }
            if self.lzma.decode(&mut self.rc, &mut self.win, limit)? {
                self.done = true;
                if self.end.is_some_and(|end| end != self.win.total) {
                    return Err(corrupt("LZMA data ends too early"))
                }
            }
        }
        Ok(self.win.take(buf))
    }
}

/// An LZMA2 stream (7z's LZMA2 coder): chunks of LZMA or stored data, each with a small header
pub(crate) struct Lzma2Reader<R> {
    rc: Rc<R>,
    lzma: Lzma,
    win: Window,
    /// Bytes left to produce in the current chunk, whether it's LZMA, and how many compressed bytes it has
    left: u64,
    lzma_chunk: bool,
    packed_end: u64,
    need_dict_reset: bool,
    need_props: bool,
    done: bool,
}

impl<R: Read> Lzma2Reader<R> {
    pub fn new(input: R, dict_prop: u8, size: Option<u64>) -> io::Result<Self> {
        let dict = match dict_prop {
            0..=39 => u64::from(2 | (dict_prop & 1)) << (dict_prop / 2 + 11),
            40 => 0xFFFF_FFFF,
            _ => return Err(corrupt("LZMA2 properties")),
        };
        Ok(Lzma2Reader {
            rc: Rc::new(ByteIn::new(input)),
            lzma: Lzma::new(0)?,
            win: Window::try_new(window_size(dict, size))?,
            left: 0,
            lzma_chunk: false,
            packed_end: 0,
            need_dict_reset: true,
            need_props: true,
            done: false,
        })
    }

    fn next_chunk(&mut self) -> io::Result<()> {
        let control = self.rc.input.byte()?;
        match control {
            0 => self.done = true,
            1 | 2 => {
                if control == 1 {
                    self.lzma.dict_reset(self.win.total);
                    self.need_dict_reset = false;
                } else if self.need_dict_reset {
                    return Err(corrupt("LZMA2"))
                }
                let size = u64::from(self.rc.input.byte()?) << 8 | u64::from(self.rc.input.byte()?);
                self.left = size + 1;
                self.lzma_chunk = false;
            },
            0x80..=0xFF => {
                let mut unpacked = u64::from(control & 0x1F) << 16;
                unpacked |= u64::from(self.rc.input.byte()?) << 8;
                unpacked |= u64::from(self.rc.input.byte()?);
                let packed = (u64::from(self.rc.input.byte()?) << 8 | u64::from(self.rc.input.byte()?)) + 1;
                let mode = (control >> 5) & 3;
                if mode == 3 {
                    self.lzma.dict_reset(self.win.total);
                    self.need_dict_reset = false;
                } else if self.need_dict_reset {
                    return Err(corrupt("LZMA2"))
                }
                if mode >= 2 {
                    let props = self.rc.input.byte()?;
                    self.lzma.set_props(props)?;
                    if self.lzma.lc + self.lzma.lp > 4 {
                        return Err(corrupt("LZMA2 properties"))
                    }
                    self.need_props = false;
                } else if self.need_props {
                    return Err(corrupt("LZMA2"))
                }
                if mode >= 1 {
                    self.lzma.reset();
                }
                self.packed_end = self.rc.input.taken + packed;
                self.rc.init()?;
                self.left = unpacked + 1;
                self.lzma_chunk = true;
            },
            _ => return Err(corrupt("LZMA2")),
        }
        Ok(())
    }
}

impl<R: Read> Read for Lzma2Reader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0)
        }
        while self.win.pending() == 0 {
            if self.done {
                return Ok(0)
            }
            if self.left == 0 {
                self.next_chunk()?;
                continue
            }
            let n = self.left.min(STEP).min(self.win.capacity() as u64);
            if self.lzma_chunk {
                let limit = self.win.total + n;
                if self.lzma.decode(&mut self.rc, &mut self.win, limit)? {
                    return Err(corrupt("LZMA2"))
                }
            } else {
                for _ in 0..n {
                    let b = self.rc.input.byte()?;
                    self.win.put(b);
                }
            }
            self.left -= n;
            if self.left == 0 && self.lzma_chunk && (self.lzma.pending != 0 || self.rc.input.taken != self.packed_end) {
                return Err(corrupt("LZMA2 chunk"))
            }
        }
        Ok(self.win.take(buf))
    }
}
