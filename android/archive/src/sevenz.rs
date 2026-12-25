//! 7z archives, from 7-Zip's 7zFormat.txt. The index at the end (usually itself compressed) describes "folders":
//! chains of coders (LZMA2, LZMA, BCJ, BCJ2, Delta, Deflate, PPMd, Copy) whose output holds one or more files.

use crate::{
    bcj::{Bcj2, Delta, X86},
    lzma::{Lzma2Reader, LzmaReader},
    ppmd::Ppmd7Reader,
    read_exact_at, Error, Output, Part,
};
use flate2::read::DeflateDecoder;
use std::{
    fs::File,
    io::{self, Read},
};

fn bad() -> Error {
    Error::Corrupt("7z index".into())
}

/// Reads the index's numbers, bit lists and so on
struct Buf<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Buf<'a> {
    fn new(data: &'a [u8]) -> Self {
        Buf { data, pos: 0 }
    }

    fn byte(&mut self) -> Result<u8, Error> {
        let b = *self.data.get(self.pos).ok_or_else(bad)?;
        self.pos += 1;
        Ok(b)
    }

    fn bytes(&mut self, n: usize) -> Result<&'a [u8], Error> {
        let end = self.pos.checked_add(n).filter(|&end| end <= self.data.len()).ok_or_else(bad)?;
        let b = &self.data[self.pos..end];
        self.pos = end;
        Ok(b)
    }

    fn u32(&mut self) -> Result<u32, Error> {
        Ok(u32::from_le_bytes(self.bytes(4)?.try_into().unwrap()))
    }

    /// 7z's variable-length number: the first byte's leading ones say how many more bytes follow
    fn number(&mut self) -> Result<u64, Error> {
        let first = self.byte()?;
        let mut mask = 0x80u8;
        let mut value = 0u64;
        for i in 0..8 {
            if first & mask == 0 {
                let high = u64::from(first & mask.wrapping_sub(1));
                return Ok(value | (high << (8 * i)))
            }
            value |= u64::from(self.byte()?) << (8 * i);
            mask >>= 1;
        }
        Ok(value)
    }

    /// A count of things, with a sanity limit
    fn count(&mut self) -> Result<usize, Error> {
        let n = self.number()?;
        if n > 1 << 24 {
            return Err(bad())
        }
        Ok(n as usize)
    }

    fn bits(&mut self, n: usize) -> Result<Vec<bool>, Error> {
        let mut bits = Vec::with_capacity(n);
        let mut byte = 0;
        let mut mask = 0u8;
        for _ in 0..n {
            if mask == 0 {
                byte = self.byte()?;
                mask = 0x80;
            }
            bits.push(byte & mask != 0);
            mask >>= 1;
        }
        Ok(bits)
    }

    /// A byte saying all are set, or else the bits
    fn defined(&mut self, n: usize) -> Result<Vec<bool>, Error> {
        if self.byte()? != 0 {
            Ok(vec![true; n])
        } else {
            self.bits(n)
        }
    }

    fn digests(&mut self, n: usize) -> Result<Vec<Option<u32>>, Error> {
        self.defined(n)?.into_iter().map(|d| if d { self.u32().map(Some) } else { Ok(None) }).collect()
    }

    fn expect(&mut self, id: u64) -> Result<(), Error> {
        if self.number()? == id {
            Ok(())
        } else {
            Err(bad())
        }
    }
}

struct Coder {
    id: Vec<u8>,
    ins: usize,
    outs: usize,
    props: Vec<u8>,
}

struct Folder {
    coders: Vec<Coder>,
    /// (in stream, out stream): the coder input fed by another coder's output
    binds: Vec<(usize, usize)>,
    /// The inputs fed from the archive's packed streams, in the order of those streams
    packed: Vec<usize>,
    /// The size of every coder output
    sizes: Vec<u64>,
    crc: Option<u32>,
}

impl Folder {
    fn outs(&self) -> usize {
        self.coders.iter().map(|c| c.outs).sum()
    }

    /// The output that isn't fed into another coder: the folder's data
    fn main_out(&self) -> Result<usize, Error> {
        (0..self.outs()).find(|&o| !self.binds.iter().any(|b| b.1 == o)).ok_or_else(bad)
    }

    fn size(&self) -> Result<u64, Error> {
        self.sizes.get(self.main_out()?).copied().ok_or_else(bad)
    }
}

#[derive(Default)]
struct Streams {
    pack_pos: u64,
    pack_sizes: Vec<u64>,
    folders: Vec<Folder>,
    /// How many files each folder holds, and each file's size and CRC, in order
    sub_counts: Vec<usize>,
    sub_sizes: Vec<u64>,
    sub_crcs: Vec<Option<u32>>,
}

fn read_streams(b: &mut Buf) -> Result<Streams, Error> {
    let mut s = Streams::default();
    let mut have_subs = false;
    loop {
        match b.number()? {
            0x00 => break,
            0x06 => {
                // Packed streams: where they start and how big they are
                s.pack_pos = b.number()?;
                let n = b.count()?;
                loop {
                    match b.number()? {
                        0x00 => break,
                        0x09 => s.pack_sizes = (0..n).map(|_| b.number()).collect::<Result<_, _>>()?,
                        0x0A => drop(b.digests(n)?),
                        _ => return Err(bad()),
                    }
                }
            },
            0x07 => {
                // Folders: their coders, how the coders are joined, and the coders' output sizes
                b.expect(0x0B)?;
                let n = b.count()?;
                if b.byte()? != 0 {
                    return Err(Error::Unsupported("7z external data".into()))
                }
                for _ in 0..n {
                    s.folders.push(read_folder(b)?);
                }
                b.expect(0x0C)?;
                for folder in &mut s.folders {
                    for _ in 0..folder.outs() {
                        folder.sizes.push(b.number()?);
                    }
                }
                loop {
                    match b.number()? {
                        0x00 => break,
                        0x0A => {
                            for (folder, crc) in s.folders.iter_mut().zip(b.digests(n)?) {
                                folder.crc = crc;
                            }
                        },
                        _ => return Err(bad()),
                    }
                }
            },
            0x08 => {
                read_substreams(b, &mut s)?;
                have_subs = true;
            },
            _ => return Err(bad()),
        }
    }
    if !have_subs {
        // One file per folder
        s.sub_counts = vec![1; s.folders.len()];
        s.sub_sizes = s.folders.iter().map(Folder::size).collect::<Result<_, _>>()?;
        s.sub_crcs = s.folders.iter().map(|f| f.crc).collect();
    }
    Ok(s)
}

fn read_folder(b: &mut Buf) -> Result<Folder, Error> {
    let n = b.count()?;
    if n == 0 || n > 64 {
        return Err(bad())
    }
    let mut coders = Vec::with_capacity(n);
    for _ in 0..n {
        let flags = b.byte()?;
        if flags & 0x80 != 0 {
            return Err(Error::Unsupported("7z alternative method".into()))
        }
        let id = b.bytes(usize::from(flags & 0x0F))?.to_vec();
        let (ins, outs) = if flags & 0x10 != 0 { (b.count()?, b.count()?) } else { (1, 1) };
        let props = if flags & 0x20 != 0 {
            let len = b.count()?;
            b.bytes(len)?.to_vec()
        } else {
            Vec::new()
        };
        if ins > 64 || outs > 64 {
            return Err(bad())
        }
        coders.push(Coder { id, ins, outs, props });
    }
    let total_outs: usize = coders.iter().map(|c| c.outs).sum();
    let total_ins: usize = coders.iter().map(|c| c.ins).sum();
    if total_outs == 0 || total_ins < total_outs - 1 {
        return Err(bad())
    }
    let mut binds = Vec::new();
    for _ in 0..total_outs - 1 {
        binds.push((b.count()?, b.count()?));
    }
    let packed_count = total_ins - binds.len();
    let packed = if packed_count == 1 {
        vec![(0..total_ins).find(|&i| !binds.iter().any(|b: &(usize, usize)| b.0 == i)).ok_or_else(bad)?]
    } else {
        (0..packed_count).map(|_| b.count()).collect::<Result<_, _>>()?
    };
    Ok(Folder { coders, binds, packed, sizes: Vec::new(), crc: None })
}

fn read_substreams(b: &mut Buf, s: &mut Streams) -> Result<(), Error> {
    let mut counts = vec![1usize; s.folders.len()];
    let mut id = b.number()?;
    if id == 0x0D {
        for count in &mut counts {
            *count = b.count()?;
        }
        id = b.number()?;
    }
    let mut sizes = Vec::new();
    for (folder, &count) in s.folders.iter().zip(&counts) {
        if count == 0 {
            continue
        }
        let total = folder.size()?;
        let mut sum = 0u64;
        if id == 0x09 {
            for _ in 1..count {
                let size = b.number()?;
                sum = sum.checked_add(size).ok_or_else(bad)?;
                sizes.push(size);
            }
        } else if count > 1 {
            return Err(bad())
        }
        sizes.push(total.checked_sub(sum).ok_or_else(bad)?);
    }
    if id == 0x09 {
        id = b.number()?;
    }
    // CRCs: given here for every file except those alone in a folder whose own CRC is known
    let known = |folder: &Folder, count: usize| count == 1 && folder.crc.is_some();
    let unknown: usize = s.folders.iter().zip(&counts).filter(|(f, &c)| !known(f, c)).map(|(_, &c)| c).sum();
    let mut digests = Vec::new().into_iter();
    while id != 0x00 {
        match id {
            0x0A => digests = b.digests(unknown)?.into_iter(),
            _ => return Err(bad()),
        }
        id = b.number()?;
    }
    let mut crcs = Vec::new();
    for (folder, &count) in s.folders.iter().zip(&counts) {
        if known(folder, count) {
            crcs.push(folder.crc);
        } else {
            for _ in 0..count {
                crcs.push(digests.next().flatten());
            }
        }
    }
    s.sub_counts = counts;
    s.sub_sizes = sizes;
    s.sub_crcs = crcs;
    Ok(())
}

struct Entry {
    name: String,
    has_stream: bool,
    dir: bool,
    anti: bool,
}

fn read_files(b: &mut Buf) -> Result<Vec<Entry>, Error> {
    let n = b.count()?;
    let mut empty_stream = vec![false; n];
    let mut empty_file = Vec::new();
    let mut anti = Vec::new();
    let mut names = Vec::new();
    let mut attributes = vec![None; n];
    loop {
        let id = b.number()?;
        if id == 0x00 {
            break
        }
        let size = b.count()?;
        let mut d = Buf::new(b.bytes(size)?);
        let empties = empty_stream.iter().filter(|&&e| e).count();
        match id {
            0x0E => empty_stream = d.bits(n)?,
            0x0F => empty_file = d.bits(empties)?,
            0x10 => anti = d.bits(empties)?,
            0x11 => {
                if d.byte()? != 0 {
                    return Err(Error::Unsupported("7z external data".into()))
                }
                let units: Vec<u16> =
                    d.data[d.pos..].chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
                names = units.split(|&u| u == 0).take(n).map(String::from_utf16_lossy).collect();
            },
            0x15 => {
                let defined = d.defined(n)?;
                if d.byte()? != 0 {
                    return Err(Error::Unsupported("7z external data".into()))
                }
                for (i, defined) in defined.into_iter().enumerate() {
                    if defined {
                        attributes[i] = Some(d.u32()?);
                    }
                }
            },
            _ => (), // times, padding and so on
        }
    }
    let mut empty_index = 0;
    let mut entries = Vec::with_capacity(n);
    for i in 0..n {
        let has_stream = !empty_stream[i];
        let (mut dir, mut is_anti) = (false, false);
        if !has_stream {
            dir = !empty_file.get(empty_index).copied().unwrap_or(false);
            is_anti = anti.get(empty_index).copied().unwrap_or(false);
            empty_index += 1;
        }
        if attributes[i].is_some_and(|a| a & 0x10 != 0) && !has_stream {
            dir = true;
        }
        let name = names.get(i).cloned().unwrap_or_else(|| format!("file{}", i));
        entries.push(Entry { name, has_stream, dir, anti: is_anti });
    }
    Ok(entries)
}

/// The decoded data of one folder
fn folder_reader<'f>(file: &'f File, s: &Streams, index: usize) -> Result<Box<dyn Read + 'f>, Error> {
    let folder = &s.folders[index];
    let first: usize = s.folders[..index].iter().map(|f| f.packed.len()).sum();
    let mut pos = 32u64
        .checked_add(s.pack_pos)
        .and_then(|p| p.checked_add(s.pack_sizes.get(..first)?.iter().sum::<u64>()))
        .ok_or_else(bad)?;
    let mut packs = Vec::new();
    for j in 0..folder.packed.len() {
        let size = *s.pack_sizes.get(first + j).ok_or_else(bad)?;
        packs.push((pos, size));
        pos += size;
    }
    let main = folder.main_out()?;
    let reader = coder_output(file, folder, &packs, main, 0)?;
    Ok(Box::new(reader.take(folder.sizes[main])))
}

fn coder_output<'f>(
    file: &'f File,
    folder: &Folder,
    packs: &[(u64, u64)],
    out: usize,
    depth: usize,
) -> Result<Box<dyn Read + 'f>, Error> {
    if depth > 8 {
        return Err(bad())
    }
    let (mut first_in, mut first_out) = (0, 0);
    let mut found = None;
    for coder in &folder.coders {
        if out < first_out + coder.outs {
            found = Some(coder);
            break
        }
        first_in += coder.ins;
        first_out += coder.outs;
    }
    let coder = found.ok_or_else(bad)?;
    if coder.outs != 1 {
        return Err(Error::Unsupported("7z method".into()))
    }
    let mut inputs = Vec::new();
    for k in 0..coder.ins {
        let input = first_in + k;
        if let Some(&(_, from)) = folder.binds.iter().find(|b| b.0 == input) {
            inputs.push(coder_output(file, folder, packs, from, depth + 1)?);
        } else if let Some(j) = folder.packed.iter().position(|&p| p == input) {
            let (pos, len) = packs[j];
            inputs.push(Box::new(Part::buffered(file, pos, len)) as Box<dyn Read + 'f>);
        } else {
            return Err(bad())
        }
    }
    make_coder(coder, inputs, folder.sizes[out])
}

fn make_coder<'f>(coder: &Coder, mut inputs: Vec<Box<dyn Read + 'f>>, size: u64) -> Result<Box<dyn Read + 'f>, Error> {
    let props = &coder.props;
    let mut one = || -> Result<Box<dyn Read + 'f>, Error> {
        if inputs.len() == 1 {
            Ok(inputs.pop().unwrap())
        } else {
            Err(bad())
        }
    };
    Ok(match coder.id.as_slice() {
        [0x00] => one()?,
        [0x21] => Box::new(Lzma2Reader::new(one()?, *props.first().ok_or_else(bad)?, Some(size))?),
        [0x03, 0x01, 0x01] => Box::new(LzmaReader::new(one()?, props, Some(size))?),
        [0x03, 0x03, 0x01, 0x03] | [0x04] => Box::new(X86::new(one()?)),
        [0x03, 0x03, 0x01, 0x1B] => Box::new(Bcj2::new(inputs)?),
        [0x03] => Box::new(Delta::new(one()?, usize::from(*props.first().ok_or_else(bad)?) + 1)),
        [0x04, 0x01, 0x08] => Box::new(DeflateDecoder::new(one()?)),
        [0x03, 0x04, 0x01] => Box::new(Ppmd7Reader::new(one()?, props, size)?),
        [0x06, 0xF1, 0x07, 0x01] => return Err(Error::Password),
        [0x04, 0x01, 0x09] => return Err(Error::Unsupported("Deflate64".into())),
        [0x04, 0x02, 0x02] => return Err(Error::Unsupported("BZip2".into())),
        id => {
            let hex: Vec<String> = id.iter().map(|b| format!("{:02X}", b)).collect();
            return Err(Error::Unsupported(format!("7z method {}", hex.join(""))))
        },
    })
}

/// The methods each folder of a 7z uses, for diagnosing archives that don't unpack (e.g. "21" for LZMA2, or
/// "0303011B+030101+030101+030101" for BCJ2 with three LZMA streams)
pub fn methods(file: &File) -> Result<Vec<String>, Error> {
    let (streams, _) = read_index(file)?;
    Ok(streams
        .folders
        .iter()
        .map(|f| {
            let ids: Vec<String> = f.coders.iter().map(|c| c.id.iter().map(|b| format!("{:02X}", b)).collect()).collect();
            ids.join("+")
        })
        .collect())
}

/// Reads the archive's index: its streams and folders, and its files
fn read_index(file: &File) -> Result<(Streams, Vec<Entry>), Error> {
    let mut start = [0u8; 32];
    read_exact_at(file, &mut start, 0)?;
    if crc32fast::hash(&start[12..32]) != u32::from_le_bytes(start[8..12].try_into().unwrap()) {
        return Err(bad())
    }
    let next_offset = u64::from_le_bytes(start[12..20].try_into().unwrap());
    let next_size = u64::from_le_bytes(start[20..28].try_into().unwrap());
    let next_crc = u32::from_le_bytes(start[28..32].try_into().unwrap());
    if next_size == 0 {
        return Ok((Streams::default(), Vec::new()))
    }
    let len = file.metadata()?.len();
    let pos = next_offset.checked_add(32).ok_or_else(bad)?;
    if pos.checked_add(next_size).map_or(true, |end| end > len) {
        // The index is past the end: the first part of an archive split into several files, or cut short
        return Err(Error::MultiVolume)
    }
    if next_size > 1 << 28 {
        return Err(bad())
    }
    let mut header = vec![0u8; next_size as usize];
    read_exact_at(file, &mut header, pos)?;
    if crc32fast::hash(&header) != next_crc {
        return Err(bad())
    }

    // The index may itself be packed (and that again), as one folder described by a small index of its own
    for _ in 0..4 {
        let mut b = Buf::new(&header);
        if b.number()? != 0x17 {
            break
        }
        let s = read_streams(&mut b)?;
        if s.folders.is_empty() {
            return Err(bad())
        }
        let size = s.folders[0].size()?;
        if size > 1 << 28 {
            return Err(bad())
        }
        let mut unpacked = Vec::with_capacity(size as usize);
        folder_reader(file, &s, 0)?.read_to_end(&mut unpacked).map_err(Error::from)?;
        if unpacked.len() as u64 != size || s.folders[0].crc.is_some_and(|crc| crc != crc32fast::hash(&unpacked)) {
            return Err(bad())
        }
        header = unpacked;
    }

    let mut b = Buf::new(&header);
    b.expect(0x01)?;
    let mut streams = Streams::default();
    let mut entries = Vec::new();
    loop {
        match b.number()? {
            0x00 => break,
            0x02 => loop {
                // Archive properties: skipped
                if b.number()? == 0 {
                    break
                }
                let n = b.count()?;
                b.bytes(n)?;
            },
            0x03 => drop(read_streams(&mut b)?),
            0x04 => streams = read_streams(&mut b)?,
            0x05 => entries = read_files(&mut b)?,
            _ => return Err(bad()),
        }
    }

    Ok((streams, entries))
}

pub(crate) fn extract(file: &File, out: &mut Output) -> Result<(), Error> {
    let (streams, entries) = read_index(file)?;
    out.set_total(streams.sub_sizes.iter().sum());
    let mut folder = 0;
    let mut in_folder = 0;
    let mut sub = 0;
    let mut reader: Option<Box<dyn Read>> = None;
    for entry in &entries {
        if entry.anti {
            continue
        }
        if !entry.has_stream {
            if entry.dir {
                out.dir(&entry.name)?;
            } else {
                out.file(&entry.name, &mut io::empty(), 0, None)?;
            }
            continue
        }
        while folder < streams.folders.len() && in_folder >= streams.sub_counts[folder] {
            folder += 1;
            in_folder = 0;
            reader = None;
        }
        if folder >= streams.folders.len() || sub >= streams.sub_sizes.len() {
            return Err(bad())
        }
        if reader.is_none() {
            reader = Some(folder_reader(file, &streams, folder)?);
        }
        let data = reader.as_mut().unwrap();
        out.file(&entry.name, data, streams.sub_sizes[sub], streams.sub_crcs[sub])?;
        in_folder += 1;
        sub += 1;
    }
    Ok(())
}
