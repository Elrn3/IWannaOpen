//! PPMd variant H, the text model of 7z's PPMd method and of RAR 2.9's text blocks.
//!
//! Written from Dmitry Shkarin's public-domain PPMd var.H and the public-domain description of it in Igor Pavlov's
//! LZMA SDK (Ppmd7). The model has to behave exactly like the compressor's, down to how its memory is handed out
//! and when it runs out, so the structures are kept in one block of bytes laid out as the original's are: contexts
//! and symbol states of 12 and 6 bytes, units of 12 bytes, references as offsets into the block.
//!
//! The two archivers code the model's output differently: 7z with a range coder like LZMA's, RAR with Dmitry
//! Subbotin's carry-less one. Both are here.

use crate::{corrupt, ByteIn, Error};
use std::io::{self, Read};

const UNIT_SIZE: u32 = 12;
const MAX_FREQ: u32 = 124;
const INT_BITS: u32 = 7;
const PERIOD_BITS: u32 = 7;
const BIN_SCALE: u32 = 1 << (INT_BITS + PERIOD_BITS);
const NUM_INDEXES: usize = 38;
const MAX_ORDER: usize = 64;
const INIT_BIN_ESC: [u32; 8] = [0x3CDD, 0x1F3F, 0x59BF, 0x48F3, 0x64A1, 0x5ABC, 0x6632, 0x6051];
const EXP_ESCAPE: [u8; 16] = [25, 14, 9, 7, 5, 5, 4, 4, 4, 3, 3, 3, 2, 2, 2, 2];

/// What the model's symbols are coded with
pub(crate) trait Coder {
    /// Divides the range by `total` and says where in it the code lies
    fn threshold(&mut self, total: u32) -> u32;
    /// Takes the part `start..start + size` of the range divided by `threshold`
    fn decode(&mut self, start: u32, size: u32) -> io::Result<()>;
    /// One of two: 0 with the chance `size0 / total`, else 1
    fn bit(&mut self, size0: u32, total: u32) -> io::Result<u32>;
}

/// Secondary escape estimation: an adaptive guess at how likely an escape is
#[derive(Clone, Copy, Default)]
struct See {
    summ: u16,
    shift: u8,
    count: u8,
}

pub(crate) struct Model {
    mem: Vec<u8>,
    pub size: u32,
    align: u32,
    text: u32,
    units_start: u32,
    lo_unit: u32,
    hi_unit: u32,
    glue_count: u32,
    free_list: [u32; NUM_INDEXES],
    indx2units: [u8; NUM_INDEXES],
    units2indx: [u8; 128],
    ns2indx: [u8; 256],
    ns2bs_indx: [u8; 256],
    hb2flag: [u8; 256],
    /// 25 × 16 of them, then the one used for contexts with all 256 symbols
    see: Vec<See>,
    bin_summ: Vec<[u16; 64]>,
    min_context: u32,
    max_context: u32,
    found_state: u32,
    order_fall: u32,
    init_esc: u32,
    prev_success: u32,
    max_order: u32,
    hi_bits_flag: u32,
    run_length: i32,
    init_rl: i32,
}

const DUMMY_SEE: usize = 25 * 16;

impl Model {
    /// A model with `size` bytes of memory
    pub fn new(size: u32) -> io::Result<Box<Model>> {
        let align = 4 - (size & 3);
        let total = align as usize + size as usize + UNIT_SIZE as usize;
        let mut mem = Vec::new();
        mem.try_reserve_exact(total).map_err(|_| io::Error::new(io::ErrorKind::OutOfMemory, "not enough memory"))?;
        mem.resize(total, 0);

        let mut indx2units = [0u8; NUM_INDEXES];
        let mut units2indx = [0u8; 128];
        let mut k = 0;
        for (i, units) in indx2units.iter_mut().enumerate() {
            let step = if i >= 12 { 4 } else { (i >> 2) + 1 };
            for _ in 0..step {
                units2indx[k] = i as u8;
                k += 1;
            }
            *units = k as u8;
        }
        let mut ns2bs_indx = [0u8; 256];
        ns2bs_indx[0] = 0;
        ns2bs_indx[1] = 2;
        ns2bs_indx[2..11].fill(4);
        ns2bs_indx[11..].fill(6);
        let mut ns2indx = [0u8; 256];
        let (mut m, mut k) = (3u32, 1u32);
        for i in 0..256 {
            if i < 3 {
                ns2indx[i] = i as u8;
                continue
            }
            ns2indx[i] = m as u8;
            k -= 1;
            if k == 0 {
                m += 1;
                k = m - 2;
            }
        }
        let mut hb2flag = [0u8; 256];
        hb2flag[0x40..].fill(8);

        Ok(Box::new(Model {
            mem,
            size,
            align,
            text: 0,
            units_start: 0,
            lo_unit: 0,
            hi_unit: 0,
            glue_count: 0,
            free_list: [0; NUM_INDEXES],
            indx2units,
            units2indx,
            ns2indx,
            ns2bs_indx,
            hb2flag,
            see: vec![See::default(); 25 * 16 + 1],
            bin_summ: vec![[0; 64]; 128],
            min_context: 0,
            max_context: 0,
            found_state: 0,
            order_fall: 0,
            init_esc: 0,
            prev_success: 0,
            max_order: 0,
            hi_bits_flag: 0,
            run_length: 0,
            init_rl: 0,
        }))
    }

    /// Starts afresh with contexts of up to `max_order` symbols
    pub fn init(&mut self, max_order: u32) {
        self.max_order = max_order;
        self.restart();
        self.see[DUMMY_SEE] = See { summ: 0, shift: PERIOD_BITS as u8, count: 64 };
    }

    // The block of memory: little-endian fields at byte offsets

    #[inline]
    fn u16_at(&self, p: u32) -> u32 {
        let p = p as usize;
        u32::from(u16::from_le_bytes([self.mem[p], self.mem[p + 1]]))
    }

    #[inline]
    fn set_u16(&mut self, p: u32, v: u32) {
        let p = p as usize;
        self.mem[p..p + 2].copy_from_slice(&(v as u16).to_le_bytes());
    }

    #[inline]
    fn u32_at(&self, p: u32) -> u32 {
        let p = p as usize;
        u32::from_le_bytes(self.mem[p..p + 4].try_into().unwrap())
    }

    #[inline]
    fn set_u32(&mut self, p: u32, v: u32) {
        let p = p as usize;
        self.mem[p..p + 4].copy_from_slice(&v.to_le_bytes());
    }

    // A context: the number of symbols seen in it (2 bytes), their total frequency (2), where their states are (4),
    // and the context one symbol shorter (4). With one symbol, its state takes the place of the total and the
    // reference, from byte 2.

    #[inline]
    fn num_stats(&self, c: u32) -> u32 {
        self.u16_at(c)
    }

    #[inline]
    fn summ_freq(&self, c: u32) -> u32 {
        self.u16_at(c + 2)
    }

    #[inline]
    fn set_summ_freq(&mut self, c: u32, v: u32) {
        self.set_u16(c + 2, v)
    }

    #[inline]
    fn stats(&self, c: u32) -> u32 {
        self.u32_at(c + 4)
    }

    #[inline]
    fn suffix(&self, c: u32) -> u32 {
        self.u32_at(c + 8)
    }

    // A symbol's state: the symbol (1 byte), its frequency (1) and the context that follows it (4)

    #[inline]
    fn sym(&self, s: u32) -> u32 {
        u32::from(self.mem[s as usize])
    }

    #[inline]
    fn freq(&self, s: u32) -> u32 {
        u32::from(self.mem[s as usize + 1])
    }

    #[inline]
    fn set_freq(&mut self, s: u32, v: u32) {
        self.mem[s as usize + 1] = v as u8;
    }

    #[inline]
    fn successor(&self, s: u32) -> u32 {
        self.u32_at(s + 2)
    }

    #[inline]
    fn set_successor(&mut self, s: u32, v: u32) {
        self.set_u32(s + 2, v)
    }

    fn set_state(&mut self, s: u32, symbol: u32, freq: u32, successor: u32) {
        self.mem[s as usize] = symbol as u8;
        self.mem[s as usize + 1] = freq as u8;
        self.set_successor(s, successor);
    }

    fn swap_states(&mut self, a: u32, b: u32) {
        for i in 0..6 {
            self.mem.swap((a + i) as usize, (b + i) as usize);
        }
    }

    fn copy_bytes(&mut self, from: u32, to: u32, len: u32) {
        self.mem.copy_within(from as usize..(from + len) as usize, to as usize);
    }

    #[inline]
    fn i2u(&self, indx: usize) -> u32 {
        u32::from(self.indx2units[indx])
    }

    #[inline]
    fn u2i(&self, nu: u32) -> usize {
        usize::from(self.units2indx[nu as usize - 1])
    }

    fn restart(&mut self) {
        self.free_list = [0; NUM_INDEXES];
        self.text = self.align;
        self.hi_unit = self.text + self.size;
        self.lo_unit = self.hi_unit - self.size / 8 / UNIT_SIZE * 7 * UNIT_SIZE;
        self.units_start = self.lo_unit;
        self.glue_count = 0;

        self.order_fall = self.max_order;
        self.init_rl = -(self.max_order.min(12) as i32) - 1;
        self.run_length = self.init_rl;
        self.prev_success = 0;

        self.hi_unit -= UNIT_SIZE;
        let c = self.hi_unit;
        self.min_context = c;
        self.max_context = c;
        self.set_u32(c + 8, 0);
        self.set_u16(c, 256);
        self.set_summ_freq(c, 257);
        let stats = self.lo_unit;
        self.found_state = stats;
        self.lo_unit += 256 / 2 * UNIT_SIZE;
        self.set_u32(c + 4, stats);
        for i in 0..256 {
            self.set_state(stats + i * 6, i, 1, 0);
        }

        for (i, row) in self.bin_summ.iter_mut().enumerate() {
            for k in 0..8 {
                let val = (BIN_SCALE - INIT_BIN_ESC[k] / (i as u32 + 2)) as u16;
                for m in (0..64).step_by(8) {
                    row[k + m] = val;
                }
            }
        }
        for i in 0..25 {
            for k in 0..16 {
                let shift = PERIOD_BITS - 4;
                self.see[i * 16 + k] = See { summ: ((5 * i as u32 + 10) << shift) as u16, shift: shift as u8, count: 4 };
            }
        }
    }

    // Memory: units handed out from free lists by size, from the gap between the units given out from the bottom
    // (`lo_unit`) and contexts given out from the top (`hi_unit`), or at last from the top of the text area

    fn insert_node(&mut self, node: u32, indx: usize) {
        self.set_u32(node, self.free_list[indx]);
        self.free_list[indx] = node;
    }

    fn remove_node(&mut self, indx: usize) -> u32 {
        let node = self.free_list[indx];
        self.free_list[indx] = self.u32_at(node);
        node
    }

    fn split_block(&mut self, ptr: u32, old_indx: usize, new_indx: usize) {
        let nu = self.i2u(old_indx) - self.i2u(new_indx);
        let ptr = ptr + self.i2u(new_indx) * UNIT_SIZE;
        let mut i = self.u2i(nu);
        if self.i2u(i) != nu {
            i -= 1;
            let k = self.i2u(i);
            self.insert_node(ptr + k * UNIT_SIZE, (nu - k - 1) as usize);
        }
        self.insert_node(ptr, i);
    }

    /// Joins free blocks that lie next to each other, and sorts them into the free lists again
    fn glue_free_blocks(&mut self) {
        // Free blocks are marked with a zero first field and their size in units; the block after the last unit of
        // memory and the one at `lo_unit` are marked as not free. A list through all of them, newest first.
        let head = self.align + self.size;
        let mut n = head;
        self.glue_count = 255;
        for i in 0..NUM_INDEXES {
            let nu = self.i2u(i);
            let mut next = self.free_list[i];
            self.free_list[i] = 0;
            while next != 0 {
                let node = next;
                self.set_u32(node + 4, n);
                self.set_u32(n + 8, node);
                n = node;
                next = self.u32_at(node);
                self.set_u16(node, 0);
                self.set_u16(node + 2, nu);
            }
        }
        self.set_u16(head, 1);
        self.set_u32(head + 4, n);
        self.set_u32(n + 8, head);
        if self.lo_unit != self.hi_unit {
            self.set_u16(self.lo_unit, 1);
        }

        while n != head {
            let node = n;
            let mut nu = self.u16_at(node + 2);
            loop {
                let node2 = node + nu * UNIT_SIZE;
                nu += self.u16_at(node2 + 2);
                if self.u16_at(node2) != 0 || nu >= 0x10000 {
                    break
                }
                let (prev, next) = (self.u32_at(node2 + 8), self.u32_at(node2 + 4));
                self.set_u32(prev + 4, next);
                self.set_u32(next + 8, prev);
                self.set_u16(node + 2, nu);
            }
            n = self.u32_at(node + 4);
        }

        n = self.u32_at(head + 4);
        while n != head {
            let mut node = n;
            let next = self.u32_at(node + 4);
            let mut nu = self.u16_at(node + 2);
            while nu > 128 {
                self.insert_node(node, NUM_INDEXES - 1);
                nu -= 128;
                node += 128 * UNIT_SIZE;
            }
            let mut i = self.u2i(nu);
            if self.i2u(i) != nu {
                i -= 1;
                let k = self.i2u(i);
                self.insert_node(node + k * UNIT_SIZE, (nu - k - 1) as usize);
            }
            self.insert_node(node, i);
            n = next;
        }
    }

    /// 0 if there's no memory left
    fn alloc_units_rare(&mut self, indx: usize) -> u32 {
        if self.glue_count == 0 {
            self.glue_free_blocks();
            if self.free_list[indx] != 0 {
                return self.remove_node(indx)
            }
        }
        let mut i = indx;
        loop {
            i += 1;
            if i == NUM_INDEXES {
                let bytes = self.i2u(indx) * UNIT_SIZE;
                self.glue_count -= 1;
                return if self.units_start - self.text > bytes {
                    self.units_start -= bytes;
                    self.units_start
                } else {
                    0
                }
            }
            if self.free_list[i] != 0 {
                break
            }
        }
        let block = self.remove_node(i);
        self.split_block(block, i, indx);
        block
    }

    fn alloc_units(&mut self, indx: usize) -> u32 {
        if self.free_list[indx] != 0 {
            return self.remove_node(indx)
        }
        let bytes = self.i2u(indx) * UNIT_SIZE;
        if bytes <= self.hi_unit - self.lo_unit {
            let block = self.lo_unit;
            self.lo_unit += bytes;
            return block
        }
        self.alloc_units_rare(indx)
    }

    fn shrink_units(&mut self, old: u32, old_nu: u32, new_nu: u32) -> u32 {
        let i0 = self.u2i(old_nu);
        let i1 = self.u2i(new_nu);
        if i0 == i1 {
            return old
        }
        if self.free_list[i1] != 0 {
            let block = self.remove_node(i1);
            self.copy_bytes(old, block, new_nu * UNIT_SIZE);
            self.insert_node(old, i0);
            return block
        }
        self.split_block(old, i0, i1);
        old
    }

    // The model

    /// Makes the contexts that follow the symbol just found, in the contexts it was found in and above; 0 if
    /// there's no memory left
    fn create_successors(&mut self, skip: bool) -> u32 {
        let mut c = self.min_context;
        let up_branch = self.successor(self.found_state);
        let symbol = self.sym(self.found_state);
        let mut ps = [0u32; MAX_ORDER];
        let mut num_ps = 0;
        if !skip {
            ps[num_ps] = self.found_state;
            num_ps += 1;
        }
        while self.suffix(c) != 0 {
            c = self.suffix(c);
            let mut s;
            if self.num_stats(c) != 1 {
                s = self.stats(c);
                while self.sym(s) != symbol {
                    s += 6;
                }
            } else {
                s = c + 2;
            }
            let successor = self.successor(s);
            if successor != up_branch {
                c = successor;
                break
            }
            if num_ps == MAX_ORDER {
                return 0
            }
            ps[num_ps] = s;
            num_ps += 1;
        }
        if num_ps == 0 {
            return c
        }

        let up_symbol = u32::from(self.mem[up_branch as usize]);
        let up_freq = if self.num_stats(c) == 1 {
            self.freq(c + 2)
        } else {
            if c <= self.text {
                return 0
            }
            let mut s = self.stats(c);
            while self.sym(s) != up_symbol {
                s += 6;
            }
            let cf = self.freq(s) - 1;
            let s0 = self.summ_freq(c) - self.num_stats(c) - cf;
            1 + if 2 * cf <= s0 { u32::from(5 * cf > s0) } else { (2 * cf + 3 * s0 - 1) / (2 * s0) }
        };

        while num_ps != 0 {
            let c1 = if self.hi_unit != self.lo_unit {
                self.hi_unit -= UNIT_SIZE;
                self.hi_unit
            } else if self.free_list[0] != 0 {
                self.remove_node(0)
            } else {
                let block = self.alloc_units_rare(0);
                if block == 0 {
                    return 0
                }
                block
            };
            self.set_u16(c1, 1);
            self.set_state(c1 + 2, up_symbol, up_freq, up_branch + 1);
            self.set_u32(c1 + 8, c);
            num_ps -= 1;
            self.set_successor(ps[num_ps], c1);
            c = c1;
        }
        c
    }

    fn update_model(&mut self) {
        let fs = self.found_state;
        let fs_symbol = self.sym(fs);
        let fs_freq = self.freq(fs);
        let mut f_successor = self.successor(fs);

        if fs_freq < MAX_FREQ / 4 && self.suffix(self.min_context) != 0 {
            let c = self.suffix(self.min_context);
            if self.num_stats(c) == 1 {
                let s = c + 2;
                if self.freq(s) < 32 {
                    self.set_freq(s, self.freq(s) + 1);
                }
            } else {
                let mut s = self.stats(c);
                if self.sym(s) != fs_symbol {
                    loop {
                        s += 6;
                        if self.sym(s) == fs_symbol {
                            break
                        }
                    }
                    if self.freq(s) >= self.freq(s - 6) {
                        self.swap_states(s, s - 6);
                        s -= 6;
                    }
                }
                if self.freq(s) < MAX_FREQ - 9 {
                    self.set_freq(s, self.freq(s) + 2);
                    self.set_summ_freq(c, self.summ_freq(c) + 2);
                }
            }
        }

        if self.order_fall == 0 {
            let c = self.create_successors(true);
            self.min_context = c;
            self.max_context = c;
            if c == 0 {
                self.restart();
                return
            }
            self.set_successor(self.found_state, c);
            return
        }

        self.mem[self.text as usize] = fs_symbol as u8;
        self.text += 1;
        let mut successor = self.text;
        if self.text >= self.units_start {
            self.restart();
            return
        }

        if f_successor != 0 {
            if f_successor <= successor {
                // Still a place in the text, not a context: make the contexts
                let cs = self.create_successors(false);
                if cs == 0 {
                    self.restart();
                    return
                }
                f_successor = cs;
            }
            self.order_fall -= 1;
            if self.order_fall == 0 {
                successor = f_successor;
                if self.max_context != self.min_context {
                    self.text -= 1;
                }
            }
        } else {
            self.set_successor(self.found_state, successor);
            f_successor = self.min_context;
        }

        let ns = self.num_stats(self.min_context);
        let s0 = self.summ_freq(self.min_context) - ns - (fs_freq - 1);
        let mut c = self.max_context;
        while c != self.min_context {
            let ns1 = self.num_stats(c);
            if ns1 != 1 {
                if ns1 & 1 == 0 {
                    // The states need one more unit
                    let old_nu = ns1 >> 1;
                    let i = self.u2i(old_nu);
                    if i != self.u2i(old_nu + 1) {
                        let block = self.alloc_units(i + 1);
                        if block == 0 {
                            self.restart();
                            return
                        }
                        let old = self.stats(c);
                        self.copy_bytes(old, block, old_nu * UNIT_SIZE);
                        self.insert_node(old, i);
                        self.set_u32(c + 4, block);
                    }
                }
                let sf = self.summ_freq(c);
                let add = u32::from(2 * ns1 < ns) + 2 * (u32::from(4 * ns1 <= ns) & u32::from(sf <= 8 * ns1));
                self.set_summ_freq(c, sf + add);
            } else {
                let s = self.alloc_units(0);
                if s == 0 {
                    self.restart();
                    return
                }
                self.copy_bytes(c + 2, s, 6);
                self.set_u32(c + 4, s);
                let freq = self.freq(s);
                let freq = if freq < MAX_FREQ / 4 - 1 { freq * 2 } else { MAX_FREQ - 4 };
                self.set_freq(s, freq);
                self.set_summ_freq(c, freq + self.init_esc + u32::from(ns > 3));
            }
            let mut cf = 2 * fs_freq * (self.summ_freq(c) + 6);
            let sf = s0 + self.summ_freq(c);
            if cf < 6 * sf {
                cf = 1 + u32::from(cf > sf) + u32::from(cf >= 4 * sf);
                self.set_summ_freq(c, self.summ_freq(c) + 3);
            } else {
                cf = 4 + u32::from(cf >= 9 * sf) + u32::from(cf >= 12 * sf) + u32::from(cf >= 15 * sf);
                self.set_summ_freq(c, self.summ_freq(c) + cf);
            }
            let s = self.stats(c) + ns1 * 6;
            self.set_state(s, fs_symbol, cf, successor);
            self.set_u16(c, ns1 + 1);
            c = self.suffix(c);
        }
        self.max_context = f_successor;
        self.min_context = f_successor;
    }

    /// Halves the frequencies of the context's symbols, dropping those that reach 0
    fn rescale(&mut self) {
        let mc = self.min_context;
        let stats = self.stats(mc);
        let mut s = self.found_state;
        // The symbol found moves to the front
        {
            let mut tmp = [0u8; 6];
            tmp.copy_from_slice(&self.mem[s as usize..s as usize + 6]);
            while s != stats {
                self.copy_bytes(s - 6, s, 6);
                s -= 6;
            }
            self.mem[s as usize..s as usize + 6].copy_from_slice(&tmp);
        }
        let mut esc_freq = self.summ_freq(mc) - self.freq(s);
        let adder = u32::from(self.order_fall != 0);
        let f = (self.freq(s) + 4 + adder) >> 1;
        self.set_freq(s, f);
        let mut sum_freq = f;

        let mut i = self.num_stats(mc) - 1;
        while i > 0 {
            s += 6;
            esc_freq -= self.freq(s);
            let f = (self.freq(s) + adder) >> 1;
            self.set_freq(s, f);
            sum_freq += f;
            if f > self.freq(s - 6) {
                let mut s1 = s;
                let mut tmp = [0u8; 6];
                tmp.copy_from_slice(&self.mem[s1 as usize..s1 as usize + 6]);
                loop {
                    self.copy_bytes(s1 - 6, s1, 6);
                    s1 -= 6;
                    if s1 == stats || u32::from(tmp[1]) <= self.freq(s1 - 6) {
                        break
                    }
                }
                self.mem[s1 as usize..s1 as usize + 6].copy_from_slice(&tmp);
            }
            i -= 1;
        }

        if self.freq(s) == 0 {
            let num_stats = self.num_stats(mc);
            let mut i = 0;
            loop {
                i += 1;
                s -= 6;
                if self.freq(s) != 0 {
                    break
                }
            }
            esc_freq += i;
            let left = num_stats - i;
            self.set_u16(mc, left);
            if left == 1 {
                let mut tmp = [0u8; 6];
                tmp.copy_from_slice(&self.mem[stats as usize..stats as usize + 6]);
                loop {
                    tmp[1] -= tmp[1] >> 1;
                    esc_freq >>= 1;
                    if esc_freq <= 1 {
                        break
                    }
                }
                let indx = self.u2i((num_stats + 1) >> 1);
                self.insert_node(stats, indx);
                self.mem[mc as usize + 2..mc as usize + 8].copy_from_slice(&tmp);
                self.found_state = mc + 2;
                return
            }
            let n0 = (num_stats + 1) >> 1;
            let n1 = (left + 1) >> 1;
            if n0 != n1 {
                let moved = self.shrink_units(stats, n0, n1);
                self.set_u32(mc + 4, moved);
            }
        }
        self.set_summ_freq(mc, sum_freq + esc_freq - (esc_freq >> 1));
        self.found_state = self.stats(mc);
    }

    fn next_context(&mut self) {
        let c = self.successor(self.found_state);
        if self.order_fall == 0 && c > self.text {
            self.min_context = c;
            self.max_context = c;
        } else {
            self.update_model();
        }
    }

    fn update1(&mut self) {
        let mut s = self.found_state;
        self.set_freq(s, self.freq(s) + 4);
        let mc = self.min_context;
        self.set_summ_freq(mc, self.summ_freq(mc) + 4);
        if self.freq(s) > self.freq(s - 6) {
            self.swap_states(s, s - 6);
            s -= 6;
            self.found_state = s;
            if self.freq(s) > MAX_FREQ {
                self.rescale();
            }
        }
        self.next_context();
    }

    fn update1_0(&mut self) {
        let (s, mc) = (self.found_state, self.min_context);
        self.prev_success = u32::from(2 * self.freq(s) > self.summ_freq(mc));
        self.run_length += self.prev_success as i32;
        self.set_summ_freq(mc, self.summ_freq(mc) + 4);
        self.set_freq(s, self.freq(s) + 4);
        if self.freq(s) > MAX_FREQ {
            self.rescale();
        }
        self.next_context();
    }

    fn update2(&mut self) {
        let (s, mc) = (self.found_state, self.min_context);
        self.set_freq(s, self.freq(s) + 4);
        self.set_summ_freq(mc, self.summ_freq(mc) + 4);
        if self.freq(s) > MAX_FREQ {
            self.rescale();
        }
        self.run_length = self.init_rl;
        self.update_model();
    }

    fn update_bin(&mut self) {
        let s = self.found_state;
        let f = self.freq(s);
        self.set_freq(s, f + u32::from(f < 128));
        self.prev_success = 1;
        self.run_length += 1;
        self.next_context();
    }

    /// The escape estimate for the current context, with `num_masked` of its symbols already ruled out
    fn make_esc_freq(&mut self, num_masked: u32) -> (usize, u32) {
        let mc = self.min_context;
        let num_stats = self.num_stats(mc);
        if num_stats == 256 {
            return (DUMMY_SEE, 1)
        }
        let non_masked = num_stats - num_masked;
        let suffix_stats = self.num_stats(self.suffix(mc));
        let index = usize::from(self.ns2indx[non_masked as usize - 1]) * 16
            + usize::from((non_masked as i32) < suffix_stats as i32 - num_stats as i32)
            + 2 * usize::from(self.summ_freq(mc) < 11 * num_stats)
            + 4 * usize::from(num_masked > non_masked)
            + self.hi_bits_flag as usize;
        let see = &mut self.see[index];
        let r = u32::from(see.summ >> see.shift);
        see.summ = see.summ.wrapping_sub(r as u16);
        (index, r + u32::from(r == 0))
    }

    /// The next symbol; -1 at the model's end mark, -2 if the data is wrong
    pub fn decode_symbol<C: Coder>(&mut self, rc: &mut C) -> io::Result<i32> {
        let mut char_mask = [true; 256];
        let mc = self.min_context;
        if self.num_stats(mc) != 1 {
            let mut s = self.stats(mc);
            let summ = self.summ_freq(mc);
            let count = rc.threshold(summ);
            let mut hi_cnt = self.freq(s);
            if count < hi_cnt {
                rc.decode(0, hi_cnt)?;
                self.found_state = s;
                let symbol = self.sym(s);
                self.update1_0();
                return Ok(symbol as i32)
            }
            self.prev_success = 0;
            let mut i = self.num_stats(mc) - 1;
            loop {
                s += 6;
                let f = self.freq(s);
                hi_cnt += f;
                if hi_cnt > count {
                    rc.decode(hi_cnt - f, f)?;
                    self.found_state = s;
                    let symbol = self.sym(s);
                    self.update1();
                    return Ok(symbol as i32)
                }
                i -= 1;
                if i == 0 {
                    break
                }
            }
            if count >= summ {
                return Ok(-2)
            }
            self.hi_bits_flag = u32::from(self.hb2flag[self.sym(self.found_state) as usize]);
            rc.decode(hi_cnt, summ - hi_cnt)?;
            char_mask[self.sym(s) as usize] = false;
            let mut i = self.num_stats(mc) - 1;
            loop {
                s -= 6;
                char_mask[self.sym(s) as usize] = false;
                i -= 1;
                if i == 0 {
                    break
                }
            }
        } else {
            let one = mc + 2;
            self.hi_bits_flag = u32::from(self.hb2flag[self.sym(self.found_state) as usize]);
            let row = self.freq(one) as usize - 1;
            let column = self.prev_success as usize
                + usize::from(self.ns2bs_indx[self.num_stats(self.suffix(mc)) as usize - 1])
                + self.hi_bits_flag as usize
                + 2 * usize::from(self.hb2flag[self.sym(one) as usize])
                + ((self.run_length >> 26) & 0x20) as usize;
            let prob = u32::from(self.bin_summ[row][column]);
            if rc.bit(prob, BIN_SCALE)? == 0 {
                self.bin_summ[row][column] = (prob + (1 << INT_BITS) - ((prob + 32) >> 7)) as u16;
                self.found_state = one;
                let symbol = self.sym(one);
                self.update_bin();
                return Ok(symbol as i32)
            }
            let prob = prob - ((prob + 32) >> 7);
            self.bin_summ[row][column] = prob as u16;
            self.init_esc = u32::from(EXP_ESCAPE[(prob >> 10) as usize]);
            char_mask[self.sym(one) as usize] = false;
            self.prev_success = 0;
        }

        let mut ps = [0u32; 256];
        loop {
            let num_masked = self.num_stats(self.min_context);
            loop {
                self.order_fall += 1;
                let suffix = self.suffix(self.min_context);
                if suffix == 0 {
                    return Ok(-1)
                }
                self.min_context = suffix;
                if self.num_stats(suffix) != num_masked {
                    break
                }
            }
            let mc = self.min_context;
            let num = self.num_stats(mc) - num_masked;
            let mut hi_cnt = 0;
            let mut s = self.stats(mc);
            let mut found = 0;
            while found != num as usize {
                if char_mask[self.sym(s) as usize] {
                    hi_cnt += self.freq(s);
                    ps[found] = s;
                    found += 1;
                }
                s += 6;
            }
            let (see, esc_freq) = self.make_esc_freq(num_masked);
            let freq_sum = esc_freq + hi_cnt;
            let count = rc.threshold(freq_sum);
            if count < hi_cnt {
                let mut k = 0;
                let mut acc = 0;
                loop {
                    acc += self.freq(ps[k]);
                    if acc > count {
                        break
                    }
                    k += 1;
                }
                let s = ps[k];
                let f = self.freq(s);
                rc.decode(acc - f, f)?;
                let see = &mut self.see[see];
                if u32::from(see.shift) < PERIOD_BITS {
                    see.count = see.count.wrapping_sub(1);
                    if see.count == 0 {
                        see.summ = see.summ.wrapping_shl(1);
                        see.count = (3u32 << see.shift) as u8;
                        see.shift += 1;
                    }
                }
                self.found_state = s;
                let symbol = self.sym(s);
                self.update2();
                return Ok(symbol as i32)
            }
            if count >= freq_sum {
                return Ok(-2)
            }
            rc.decode(hi_cnt, freq_sum - hi_cnt)?;
            self.see[see].summ = self.see[see].summ.wrapping_add(freq_sum as u16);
            for &s in &ps[..found] {
                char_mask[self.sym(s) as usize] = false;
            }
        }
    }
}

/// 7z's range coder (as LZMA's)
pub(crate) struct Range7z<R> {
    range: u32,
    code: u32,
    input: ByteIn<R>,
    past_end: u32,
}

impl<R: Read> Range7z<R> {
    fn new(input: R) -> io::Result<Self> {
        let mut rc = Range7z { range: u32::MAX, code: 0, input: ByteIn::new(input), past_end: 0 };
        if rc.byte()? != 0 {
            return Err(corrupt("PPMd"))
        }
        for _ in 0..4 {
            rc.code = rc.code << 8 | u32::from(rc.byte()?);
        }
        if rc.code == u32::MAX {
            return Err(corrupt("PPMd"))
        }
        Ok(rc)
    }

    #[inline]
    fn byte(&mut self) -> io::Result<u8> {
        match self.input.try_byte()? {
            Some(b) => Ok(b),
            None => {
                // The coder may look a few bytes past the end
                self.past_end += 1;
                if self.past_end > 8 {
                    return Err(io::ErrorKind::UnexpectedEof.into())
                }
                Ok(0)
            },
        }
    }

    #[inline]
    fn normalize(&mut self) -> io::Result<()> {
        while self.range < 1 << 24 {
            self.code = self.code << 8 | u32::from(self.byte()?);
            self.range <<= 8;
        }
        Ok(())
    }
}

impl<R: Read> Coder for Range7z<R> {
    #[inline]
    fn threshold(&mut self, total: u32) -> u32 {
        self.range /= total;
        self.code / self.range
    }

    #[inline]
    fn decode(&mut self, start: u32, size: u32) -> io::Result<()> {
        self.code = self.code.wrapping_sub(start.wrapping_mul(self.range));
        self.range = self.range.wrapping_mul(size);
        self.normalize()
    }

    #[inline]
    fn bit(&mut self, size0: u32, total: u32) -> io::Result<u32> {
        let bound = (self.range / total) * size0;
        let bit = if self.code < bound {
            self.range = bound;
            0
        } else {
            self.code -= bound;
            self.range -= bound;
            1
        };
        self.normalize()?;
        Ok(bit)
    }
}

/// RAR's range coder, which keeps the low end of the range as well, and needs no carries
#[derive(Default)]
pub(crate) struct RarRange {
    low: u32,
    code: u32,
    range: u32,
}

impl RarRange {
    pub fn start(&mut self, mut byte: impl FnMut() -> io::Result<u8>) -> io::Result<()> {
        self.low = 0;
        self.code = 0;
        self.range = u32::MAX;
        for _ in 0..4 {
            self.code = self.code << 8 | u32::from(byte()?);
        }
        Ok(())
    }
}

/// `RarRange` with the input it reads from
pub(crate) struct RarCoder<'a, F> {
    pub state: &'a mut RarRange,
    pub byte: F,
}

impl<F: FnMut() -> io::Result<u8>> RarCoder<'_, F> {
    #[inline]
    fn normalize(&mut self) -> io::Result<()> {
        let st = &mut *self.state;
        loop {
            if (st.low ^ st.low.wrapping_add(st.range)) >= 1 << 24 {
                if st.range >= 1 << 15 {
                    return Ok(())
                }
                st.range = st.low.wrapping_neg() & ((1 << 15) - 1);
            }
            st.code = st.code << 8 | u32::from((self.byte)()?);
            st.range <<= 8;
            st.low <<= 8;
        }
    }
}

impl<F: FnMut() -> io::Result<u8>> Coder for RarCoder<'_, F> {
    #[inline]
    fn threshold(&mut self, total: u32) -> u32 {
        let st = &mut *self.state;
        st.range /= total;
        st.code.wrapping_sub(st.low) / st.range
    }

    #[inline]
    fn decode(&mut self, start: u32, size: u32) -> io::Result<()> {
        let st = &mut *self.state;
        st.low = st.low.wrapping_add(start.wrapping_mul(st.range));
        st.range = st.range.wrapping_mul(size);
        self.normalize()
    }

    #[inline]
    fn bit(&mut self, size0: u32, total: u32) -> io::Result<u32> {
        if self.threshold(total) < size0 {
            self.decode(0, size0)?;
            Ok(0)
        } else {
            self.decode(size0, total - size0)?;
            Ok(1)
        }
    }
}

/// 7z's PPMd method: `props` are the model's order (1 byte) and memory size (4)
pub(crate) struct Ppmd7Reader<R> {
    model: Box<Model>,
    rc: Range7z<R>,
    left: u64,
}

impl<R: Read> Ppmd7Reader<R> {
    pub fn new(input: R, props: &[u8], size: u64) -> Result<Self, Error> {
        if props.len() != 5 {
            return Err(Error::Corrupt("PPMd properties".into()))
        }
        let order = u32::from(props[0]);
        let mem = u32::from_le_bytes(props[1..5].try_into().unwrap());
        if !(2..=64).contains(&order) || mem < 1 << 11 || mem > u32::MAX - 12 * 3 {
            return Err(Error::Corrupt("PPMd properties".into()))
        }
        let mut model = Model::new(mem)?;
        model.init(order);
        let rc = Range7z::new(input)?;
        Ok(Ppmd7Reader { model, rc, left: size })
    }
}

impl<R: Read> Read for Ppmd7Reader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let n = (buf.len() as u64).min(self.left) as usize;
        for b in &mut buf[..n] {
            let symbol = self.model.decode_symbol(&mut self.rc)?;
            if symbol < 0 {
                return Err(corrupt("PPMd"))
            }
            *b = symbol as u8;
        }
        self.left -= n as u64;
        Ok(n)
    }
}
