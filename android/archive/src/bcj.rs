//! 7z's filters for executables and other data, which undo what their encoders did before compression: x86 call
//! and jump addresses (BCJ, and BCJ2 with its separate streams) and byte deltas. From 7-Zip's descriptions of
//! the methods (7zFormat.txt, Methods.txt) and the behaviour of the public-domain LZMA SDK's filters.

use crate::{corrupt, ByteIn};
use std::io::{self, Read};

/// x86 BCJ: the operands of E8/E9 (call/jump) instructions were turned from relative into absolute addresses
pub(crate) struct X86<R> {
    inner: R,
    buf: Box<[u8]>,
    /// Handed out up to `start`; converted up to `ready`; filled up to `len`
    start: usize,
    ready: usize,
    len: usize,
    ip: u32,
    state: u32,
    eof: bool,
}

impl<R: Read> X86<R> {
    pub fn new(inner: R) -> Self {
        X86 { inner, buf: vec![0; 1 << 16].into_boxed_slice(), start: 0, ready: 0, len: 0, ip: 0, state: 0, eof: false }
    }
}

impl<R: Read> Read for X86<R> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        loop {
            if self.start < self.ready {
                let n = (self.ready - self.start).min(out.len());
                out[..n].copy_from_slice(&self.buf[self.start..self.start + n]);
                self.start += n;
                return Ok(n)
            }
            self.buf.copy_within(self.start..self.len, 0);
            self.len -= self.start;
            self.start = 0;
            self.ready = 0;
            if self.eof {
                // The last few bytes can't start a whole instruction, so they were left as they are
                if self.len == 0 {
                    return Ok(0)
                }
                self.ready = self.len;
                continue
            }
            let n = self.inner.read(&mut self.buf[self.len..])?;
            if n == 0 {
                self.eof = true;
                continue
            }
            self.len += n;
            let done = x86_decode(&mut self.buf[..self.len], self.ip, &mut self.state);
            self.ip = self.ip.wrapping_add(done as u32);
            self.ready = done;
        }
    }
}

/// Converts what it can of `data` (whose first byte is at address `ip`) and returns how many bytes are final; the
/// rest (at most 4) must be passed again with what follows. `state` remembers recent E8/E9 bytes between calls.
fn x86_decode(data: &mut [u8], ip: u32, state: &mut u32) -> usize {
    const ALLOWED: [bool; 8] = [true, true, true, false, true, false, false, false];
    const BIT_NUMBER: [u32; 8] = [0, 1, 2, 2, 3, 3, 3, 3];
    let is_ms_byte = |b: u8| b == 0 || b == 0xFF;
    let size = data.len();
    if size < 5 {
        return 0
    }
    let ip = ip.wrapping_add(5);
    let limit = size - 4;
    let mut pos = 0usize;
    let mut prev_pos = usize::MAX;
    let mut prev_mask = *state & 7;
    loop {
        while pos < limit && data[pos] & 0xFE != 0xE8 {
            pos += 1;
        }
        if pos >= limit {
            break
        }
        let gap = pos.wrapping_sub(prev_pos);
        if gap > 3 {
            prev_mask = 0;
        } else {
            prev_mask = (prev_mask << (gap as u32 - 1)) & 7;
            if prev_mask != 0 {
                let b = data[pos + 4 - BIT_NUMBER[prev_mask as usize] as usize];
                if !ALLOWED[prev_mask as usize] || is_ms_byte(b) {
                    prev_pos = pos;
                    prev_mask = ((prev_mask << 1) & 7) | 1;
                    pos += 1;
                    continue
                }
            }
        }
        prev_pos = pos;
        if is_ms_byte(data[pos + 4]) {
            let mut src = u32::from_le_bytes([data[pos + 1], data[pos + 2], data[pos + 3], data[pos + 4]]);
            let mut dest;
            loop {
                dest = src.wrapping_sub(ip.wrapping_add(pos as u32));
                if prev_mask == 0 {
                    break
                }
                let index = BIT_NUMBER[prev_mask as usize] * 8;
                if !is_ms_byte((dest >> (24 - index)) as u8) {
                    break
                }
                src = dest ^ ((1u32 << (32 - index)) - 1);
            }
            data[pos + 4] = !(((dest >> 24) & 1).wrapping_sub(1)) as u8;
            data[pos + 3] = (dest >> 16) as u8;
            data[pos + 2] = (dest >> 8) as u8;
            data[pos + 1] = dest as u8;
            pos += 5;
        } else {
            prev_mask = ((prev_mask << 1) & 7) | 1;
            pos += 1;
        }
    }
    let gap = pos.wrapping_sub(prev_pos);
    *state = if gap > 3 { 0 } else { (prev_mask << (gap as u32 - 1)) & 7 };
    pos
}

/// BCJ2: the operands of calls and jumps were moved into streams of their own (calls, jumps), and a range-coded
/// stream says which of the E8/E9/Jcc bytes in the main stream had theirs moved
pub(crate) struct Bcj2<R> {
    main: ByteIn<R>,
    call: ByteIn<R>,
    jump: ByteIn<R>,
    rc: ByteIn<R>,
    range: u32,
    code: u32,
    probs: [u16; 258],
    prev: u8,
    /// Bytes output so far
    pos: u32,
    /// An operand's bytes still to output
    operand: [u8; 4],
    operand_left: usize,
    started: bool,
}

impl<R: Read> Bcj2<R> {
    pub fn new(mut streams: Vec<R>) -> io::Result<Self> {
        if streams.len() != 4 {
            return Err(corrupt("BCJ2"))
        }
        let rc = ByteIn::new(streams.pop().unwrap());
        let jump = ByteIn::new(streams.pop().unwrap());
        let call = ByteIn::new(streams.pop().unwrap());
        let main = ByteIn::new(streams.pop().unwrap());
        Ok(Bcj2 {
            main,
            call,
            jump,
            rc,
            range: 0xFFFF_FFFF,
            code: 0,
            probs: [1024; 258],
            prev: 0,
            pos: 0,
            operand: [0; 4],
            operand_left: 0,
            started: false,
        })
    }

    fn bit(&mut self, i: usize) -> io::Result<u32> {
        let p = self.probs[i];
        let bound = (self.range >> 11) * u32::from(p);
        let bit = if self.code < bound {
            self.range = bound;
            self.probs[i] = p + ((2048 - p) >> 5);
            0
        } else {
            self.range -= bound;
            self.code -= bound;
            self.probs[i] = p - (p >> 5);
            1
        };
        if self.range < 1 << 24 {
            self.range <<= 8;
            self.code = (self.code << 8) | u32::from(self.rc.byte()?);
        }
        Ok(bit)
    }

    fn next(&mut self) -> io::Result<Option<u8>> {
        if self.operand_left > 0 {
            let b = self.operand[4 - self.operand_left];
            self.operand_left -= 1;
            return Ok(Some(b))
        }
        let Some(b) = self.main.try_byte()? else { return Ok(None) };
        self.pos = self.pos.wrapping_add(1);
        let is_jump = b & 0xFE == 0xE8 || (self.prev == 0x0F && b & 0xF0 == 0x80);
        if !is_jump {
            self.prev = b;
            return Ok(Some(b))
        }
        let prob = match b {
            0xE8 => self.prev as usize,
            0xE9 => 256,
            _ => 257,
        };
        if self.bit(prob)? == 0 {
            self.prev = b;
            return Ok(Some(b))
        }
        let stream = if b == 0xE8 { &mut self.call } else { &mut self.jump };
        let mut src = [0u8; 4];
        stream.read_into(&mut src)?;
        let dest = u32::from_be_bytes(src).wrapping_sub(self.pos.wrapping_add(4));
        self.operand = dest.to_le_bytes();
        self.operand_left = 4;
        self.pos = self.pos.wrapping_add(4);
        self.prev = (dest >> 24) as u8;
        Ok(Some(b))
    }
}

impl<R: Read> Read for Bcj2<R> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if !self.started {
            self.started = true;
            for _ in 0..5 {
                self.code = (self.code << 8) | u32::from(self.rc.byte()?);
            }
        }
        let mut n = 0;
        while n < out.len() {
            match self.next()? {
                Some(b) => {
                    out[n] = b;
                    n += 1;
                },
                None => break,
            }
        }
        Ok(n)
    }
}

/// Delta: each byte was stored as its difference from the byte `distance` before it
pub(crate) struct Delta<R> {
    inner: R,
    distance: usize,
    history: [u8; 256],
    pos: usize,
}

impl<R: Read> Delta<R> {
    pub fn new(inner: R, distance: usize) -> Self {
        Delta { inner, distance: distance.clamp(1, 256), history: [0; 256], pos: 0 }
    }
}

impl<R: Read> Read for Delta<R> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        let n = self.inner.read(out)?;
        for b in &mut out[..n] {
            *b = b.wrapping_add(self.history[(self.pos + 256 - self.distance) & 255]);
            self.history[self.pos & 255] = *b;
            self.pos = (self.pos + 1) & 255;
        }
        Ok(n)
    }
}
