//! What RAR's compressed data is read with: bits taken most significant first, and canonical Huffman codes (each
//! code length's codes numbered in order of their symbols, shorter codes first).

use crate::corrupt;
use std::io::{self, Read};

pub(crate) struct BitReader<R> {
    src: R,
    buf: Box<[u8]>,
    pos: usize,
    len: usize,
    /// Bits not taken yet, the next one at the top
    acc: u64,
    count: u32,
    /// Whether the input has ended (zero bytes are fed after it)
    ended: bool,
    /// Bytes read from the input
    real: u64,
    /// Bits taken so far
    taken: u64,
}

impl<R: Read> BitReader<R> {
    pub fn new(src: R) -> Self {
        BitReader { src, buf: vec![0; 1 << 16].into_boxed_slice(), pos: 0, len: 0, acc: 0, count: 0, ended: false, real: 0, taken: 0 }
    }

    fn refill(&mut self) -> io::Result<()> {
        while self.count <= 56 {
            if self.pos == self.len && !self.ended {
                self.load()?;
                continue
            }
            let b = if self.pos < self.len {
                self.pos += 1;
                self.real += 1;
                self.buf[self.pos - 1]
            } else {
                0
            };
            self.acc |= u64::from(b) << (56 - self.count);
            self.count += 8;
        }
        Ok(())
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

    /// The next `n` bits (1 to 32) without taking them
    #[inline]
    pub fn peek(&mut self, n: u32) -> io::Result<u32> {
        if self.count < n {
            self.refill()?;
        }
        Ok((self.acc >> (64 - n)) as u32)
    }

    #[inline]
    pub fn skip(&mut self, n: u32) {
        self.acc = if n == 64 { 0 } else { self.acc << n };
        self.count -= n;
        self.taken += u64::from(n);
    }

    /// Takes `n` bits (0 to 32)
    #[inline]
    pub fn bits(&mut self, n: u32) -> io::Result<u32> {
        if n == 0 {
            return Ok(0)
        }
        let v = self.peek(n)?;
        self.skip(n);
        Ok(v)
    }

    /// Takes `n` bits (0 to 64)
    pub fn bits64(&mut self, n: u32) -> io::Result<u64> {
        if n <= 32 {
            return self.bits(n).map(u64::from)
        }
        let high = u64::from(self.bits(n - 32)?);
        Ok(high << 32 | u64::from(self.bits(32)?))
    }

    /// Skips to the start of the next byte, unless already at one
    pub fn align(&mut self) {
        let n = self.count % 8;
        self.skip(n);
    }

    /// Bits taken so far
    pub fn taken(&self) -> u64 {
        self.taken
    }

    /// Whether more bits have been taken than the input had
    #[inline]
    pub fn overrun(&self) -> bool {
        self.taken > self.real * 8
    }
}

/// Codes are looked up this many bits at a time first
const QUICK: u32 = 10;

pub(crate) struct Huffman {
    /// For each `QUICK`-bit start: the symbol and its code's length, packed as `symbol << 4 | length`; 0 if the
    /// code is longer
    quick: Box<[u16]>,
    /// For each length: one past the last code of that length or shorter, as 16 bits
    limit: [u32; 16],
    /// For each length: its first code
    first: [u32; 16],
    /// For each length: where its symbols start in `symbols`
    start: [u32; 16],
    symbols: Box<[u16]>,
}

impl Huffman {
    /// The code with these lengths (0 for symbols that aren't used, else 1 to 15)
    pub fn new(lengths: &[u8]) -> io::Result<Huffman> {
        let mut count = [0u32; 16];
        for &l in lengths {
            count[usize::from(l & 15)] += 1;
        }
        count[0] = 0;
        let (mut limit, mut first, mut start) = ([0u32; 16], [0u32; 16], [0u32; 16]);
        let (mut code, mut index) = (0u32, 0u32);
        for l in 1..16 {
            first[l] = code;
            start[l] = index;
            code += count[l];
            index += count[l];
            if code > 1 << l {
                return Err(corrupt("RAR code table"))
            }
            limit[l] = code << (16 - l);
            code <<= 1;
        }
        let mut next = start;
        let mut symbols = vec![0u16; index as usize];
        for (symbol, &l) in lengths.iter().enumerate() {
            let l = usize::from(l & 15);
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
                    *entry = symbol << 4 | l as u16;
                    break
                }
            }
        }
        Ok(Huffman { quick: quick.into_boxed_slice(), limit, first, start, symbols: symbols.into_boxed_slice() })
    }

    #[inline]
    pub fn decode<R: Read>(&self, bits: &mut BitReader<R>) -> io::Result<u32> {
        let v = bits.peek(16)?;
        let q = self.quick[(v >> (16 - QUICK)) as usize];
        if q != 0 {
            bits.skip(u32::from(q & 15));
            return Ok(u32::from(q >> 4))
        }
        for l in QUICK as usize + 1..16 {
            if v < self.limit[l] {
                bits.skip(l as u32);
                return Ok(u32::from(self.symbols[(self.start[l] + (v >> (16 - l)) - self.first[l]) as usize]))
            }
        }
        Err(corrupt("RAR code"))
    }
}

/// Reads the bit lengths of the code that RAR's code tables are themselves written with (20 symbols, 4 bits each,
/// with 15 followed by a count of zeros), then the table of `size` lengths it describes. RAR 2.9 adds each length
/// to the one before (`old`); RAR 5 doesn't (`old` all zero).
pub(crate) fn read_lengths<R: Read>(bits: &mut BitReader<R>, old: &[u8], size: usize) -> io::Result<Vec<u8>> {
    let mut bl = [0u8; 20];
    let mut i = 0;
    while i < bl.len() {
        let len = bits.bits(4)? as u8;
        if len == 15 {
            let zeros = bits.bits(4)?;
            if zeros == 0 {
                bl[i] = 15;
                i += 1;
            } else {
                for _ in 0..zeros + 2 {
                    if i == bl.len() {
                        break
                    }
                    bl[i] = 0;
                    i += 1;
                }
            }
        } else {
            bl[i] = len;
            i += 1;
        }
    }
    let lengths = Huffman::new(&bl)?;
    let mut table = vec![0u8; size];
    let mut i = 0;
    while i < size {
        let n = lengths.decode(bits)?;
        if n < 16 {
            table[i] = (n as u8 + old.get(i).copied().unwrap_or(0)) & 15;
            i += 1;
        } else {
            let count = if n & 1 == 0 { bits.bits(3)? + 3 } else { bits.bits(7)? + 11 };
            if n < 18 && i == 0 {
                return Err(corrupt("RAR code table"))
            }
            for _ in 0..count {
                if i == size {
                    break
                }
                table[i] = if n < 18 { table[i - 1] } else { 0 };
                i += 1;
            }
        }
    }
    if bits.overrun() {
        return Err(io::ErrorKind::UnexpectedEof.into())
    }
    Ok(table)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decodes_canonical_codes() {
        // Lengths 2, 1, 3, 3: codes 10, 0, 110, 111
        let code = Huffman::new(&[2, 1, 3, 3]).unwrap();
        let data: &[u8] = &[0b0_10_110_11, 0b1_0000000];
        let mut bits = BitReader::new(data);
        let got: Vec<u32> = (0..4).map(|_| code.decode(&mut bits).unwrap()).collect();
        assert_eq!(got, [1, 0, 2, 3]);
        assert_eq!(bits.taken(), 9);
        // Codes longer than the quick lookup: symbols 0 and 1 are 111111111110 and 111111111111
        let mut lengths = vec![12u8; 2];
        lengths.extend(1..=11);
        let code = Huffman::new(&lengths).unwrap();
        let data: &[u8] = &[0xFF, 0xE0, 0xFF, 0xF0];
        let mut bits = BitReader::new(data);
        assert_eq!(code.decode(&mut bits).unwrap(), 0);
        assert_eq!(bits.bits(4).unwrap(), 0);
        assert_eq!(code.decode(&mut bits).unwrap(), 1);
        assert_eq!(code.decode(&mut bits).unwrap(), 2);
        // More codes than lengths allow
        assert!(Huffman::new(&[1, 1, 1]).is_err());
    }
}
