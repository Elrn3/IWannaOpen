//! RAR archives: the blocks of RAR 4 (RARLAB's technote.txt for RAR 2.x–4.x) and of RAR 5 (RARLAB's "RAR 5.0
//! archive format"). The data is unpacked by `rar29` (RAR 3.x/4.x compression) or `rar50` (RAR 5).

use crate::{names, rar29::Rar29, rar50::Rar50, read_at, read_exact_at, Error, Output, Part};
use std::fs::File;

pub(crate) enum Version {
    Rar4,
    Rar5,
}

pub(crate) fn extract(file: &File, out: &mut Output, version: Version) -> Result<(), Error> {
    match version {
        Version::Rar4 => extract4(file, out),
        Version::Rar5 => extract5(file, out),
    }
}

fn bad() -> Error {
    Error::Corrupt("RAR header".into())
}

struct Entry4 {
    raw_name: Vec<u8>,
    name: Option<String>,
    flags: u16,
    unp_ver: u8,
    method: u8,
    crc: u32,
    data: u64,
    packed: u64,
    size: u64,
    attributes: u32,
}

fn extract4(file: &File, out: &mut Output) -> Result<(), Error> {
    let len = file.metadata()?.len();
    let mut entries = Vec::new();
    let mut pos = 7u64; // after the marker block
    while pos + 7 <= len {
        let mut base = [0u8; 7];
        read_exact_at(file, &mut base, pos)?;
        let kind = base[2];
        let flags = u16::from_le_bytes([base[3], base[4]]);
        let size = u64::from(u16::from_le_bytes([base[5], base[6]]));
        if size < 7 {
            return Err(bad())
        }
        let mut header = vec![0u8; size as usize];
        read_exact_at(file, &mut header, pos)?;
        // Only file headers' checksums are checked: older blocks' cover less than the whole header
        if matches!(kind, 0x74 | 0x7A)
            && (crc32fast::hash(&header[2..]) & 0xFFFF) as u16 != u16::from_le_bytes([base[0], base[1]])
        {
            return Err(bad())
        }
        let u32_at = |i: usize| -> Result<u32, Error> {
            header.get(i..i + 4).map(|b| u32::from_le_bytes(b.try_into().unwrap())).ok_or_else(bad)
        };
        let mut add = if flags & 0x8000 != 0 { u64::from(u32_at(7)?) } else { 0 };
        if kind == 0x7A && flags & 0x100 != 0 {
            // A service block (comment, NTFS streams and the like), laid out as a file header, sizes and all
            add |= u64::from(u32_at(32)?) << 32;
        }
        match kind {
            0x73 => {
                // Archive header: split into volumes, or with encrypted headers?
                if flags & 0x0001 != 0 {
                    return Err(Error::MultiVolume)
                }
                if flags & 0x0080 != 0 {
                    return Err(Error::Password)
                }
            },
            0x74 => {
                let mut packed = u64::from(u32_at(7)?);
                let mut unpacked = u64::from(u32_at(11)?);
                let name_len = usize::from(u16::from_le_bytes([*header.get(26).ok_or_else(bad)?, header[27]]));
                let mut name_at = 32;
                if flags & 0x100 != 0 {
                    packed |= u64::from(u32_at(32)?) << 32;
                    unpacked |= u64::from(u32_at(36)?) << 32;
                    name_at = 40;
                }
                let raw = header.get(name_at..name_at + name_len).ok_or_else(bad)?;
                // Unicode names: the plain name, a zero byte and the Unicode one packed against it; or UTF-8 alone
                let name = if flags & 0x200 != 0 {
                    match raw.iter().position(|&b| b == 0) {
                        Some(zero) => Some(unicode_name(&raw[..zero], &raw[zero + 1..])),
                        None => Some(String::from_utf8_lossy(raw).into_owned()),
                    }
                } else {
                    None
                };
                entries.push(Entry4 {
                    raw_name: raw.to_vec(),
                    name,
                    flags,
                    unp_ver: header[24],
                    method: header[25],
                    crc: u32_at(16)?,
                    data: pos + size,
                    packed,
                    size: unpacked,
                    attributes: u32_at(28)?,
                });
                add = packed;
            },
            0x7B => break,
            _ => (),
        }
        pos = pos.checked_add(size + add).ok_or_else(bad)?;
    }

    // Names without Unicode are in the code page of the system that made the archive
    let page = names::guess(entries.iter().filter(|e| e.name.is_none()).map(|e| e.raw_name.as_slice()));
    out.set_total(entries.iter().filter(|e| e.flags & 0xE0 != 0xE0).map(|e| e.size).sum());
    let mut decoder: Option<Box<Rar29>> = None;
    for entry in &entries {
        let name = entry.name.clone().unwrap_or_else(|| page.decode(&entry.raw_name));
        if entry.flags & 0xE0 == 0xE0 || (entry.attributes & 0x10 != 0 && entry.size == 0 && entry.packed == 0) {
            out.dir(&name)?;
            continue
        }
        if entry.flags & 0x04 != 0 {
            return Err(Error::Password)
        }
        if entry.flags & 0x03 != 0 {
            return Err(Error::MultiVolume)
        }
        let data = Part::buffered(file, entry.data, entry.packed);
        if entry.method == 0x30 {
            let mut data = data;
            out.file(&name, &mut data, entry.size, Some(entry.crc))?;
            continue
        }
        match entry.unp_ver {
            29 | 36 => {
                if decoder.is_none() {
                    decoder = Some(Box::new(Rar29::new()?));
                }
                let decoder = decoder.as_mut().unwrap();
                let mut reader = decoder.file(data, entry.size, entry.flags & 0x10 != 0)?;
                out.file(&name, &mut reader, entry.size, Some(entry.crc))?;
                reader.finish();
            },
            15 | 20 | 26 => return Err(Error::Unsupported("RAR 1.5/2.0".into())),
            other => return Err(Error::Unsupported(format!("RAR version {}", other))),
        }
    }
    Ok(())
}

/// RAR 4's packed Unicode name: each character is a byte of the plain name, a byte with a common high byte, two
/// bytes, or a run of characters taken from the plain name (optionally shifted), as 2-bit codes say
fn unicode_name(plain: &[u8], packed: &[u8]) -> String {
    let mut out: Vec<u16> = Vec::new();
    let mut p = packed.iter().copied();
    let Some(high) = p.next() else { return String::from_utf8_lossy(plain).into_owned() };
    let high = u16::from(high) << 8;
    let mut flags = 0u8;
    let mut flag_bits = 0;
    while let Some(_) = p.clone().next() {
        if flag_bits == 0 {
            flags = match p.next() {
                Some(f) => f,
                None => break,
            };
            flag_bits = 8;
        }
        match flags >> 6 {
            0 => match p.next() {
                Some(b) => out.push(u16::from(b)),
                None => break,
            },
            1 => match p.next() {
                Some(b) => out.push(u16::from(b) | high),
                None => break,
            },
            2 => match (p.next(), p.next()) {
                (Some(lo), Some(hi)) => out.push(u16::from(lo) | u16::from(hi) << 8),
                _ => break,
            },
            _ => {
                let Some(run) = p.next() else { break };
                if run & 0x80 != 0 {
                    let Some(correction) = p.next() else { break };
                    for _ in 0..(run & 0x7F) + 2 {
                        let Some(&c) = plain.get(out.len()) else { break };
                        out.push(u16::from(c.wrapping_add(correction)) | high);
                    }
                } else {
                    for _ in 0..run + 2 {
                        let Some(&c) = plain.get(out.len()) else { break };
                        out.push(u16::from(c));
                    }
                }
            },
        }
        flags <<= 2;
        flag_bits -= 2;
    }
    String::from_utf16_lossy(&out)
}

/// RAR 5's variable-length numbers: 7 bits a byte, low first, the top bit saying another byte follows
fn vint(data: &[u8], pos: &mut usize) -> Result<u64, Error> {
    let mut value = 0u64;
    for shift in (0..64).step_by(7) {
        let b = *data.get(*pos).ok_or_else(bad)?;
        *pos += 1;
        value |= u64::from(b & 0x7F) << shift;
        if b & 0x80 == 0 {
            return Ok(value)
        }
    }
    Err(bad())
}

fn extract5(file: &File, out: &mut Output) -> Result<(), Error> {
    let len = file.metadata()?.len();
    struct Entry5 {
        name: String,
        dir: bool,
        solid: bool,
        method: u64,
        dict: u64,
        compression: u64,
        link: bool,
        version: u64,
        crc: Option<u32>,
        data: u64,
        packed: u64,
        size: u64,
        encrypted: bool,
        split: bool,
    }
    let mut entries = Vec::new();
    let mut pos = 8u64;
    loop {
        // A block: CRC32 of what follows (4 bytes), the header's size, then the header
        let mut probe = [0u8; 16];
        let n = read_at(file, &mut probe, pos)?;
        if n < 7 {
            break
        }
        let mut i = 4;
        let header_size = vint(&probe[..n], &mut i)?;
        if header_size > 1 << 21 || header_size == 0 {
            return Err(bad())
        }
        let start = pos + i as u64;
        let mut header = vec![0u8; header_size as usize];
        read_exact_at(file, &mut header, start)?;
        let mut whole = probe[4..i].to_vec();
        whole.extend_from_slice(&header);
        if crc32fast::hash(&whole) != u32::from_le_bytes(probe[..4].try_into().unwrap()) {
            return Err(bad())
        }
        let mut h = 0;
        let kind = vint(&header, &mut h)?;
        let flags = vint(&header, &mut h)?;
        let extra_size = if flags & 0x01 != 0 { vint(&header, &mut h)? } else { 0 };
        let data_size = if flags & 0x02 != 0 { vint(&header, &mut h)? } else { 0 };
        let data = start + header_size;
        match kind {
            1 => {
                // Main archive header: archive flags say if it's a volume
                let archive_flags = vint(&header, &mut h)?;
                if archive_flags & 0x01 != 0 {
                    return Err(Error::MultiVolume)
                }
            },
            4 => return Err(Error::Password), // the headers themselves are encrypted
            2 => {
                let file_flags = vint(&header, &mut h)?;
                let size = vint(&header, &mut h)?;
                let _attributes = vint(&header, &mut h)?;
                if file_flags & 0x02 != 0 {
                    h += 4; // modification time
                }
                let crc = if file_flags & 0x04 != 0 {
                    let c = header.get(h..h + 4).ok_or_else(bad)?;
                    h += 4;
                    Some(u32::from_le_bytes(c.try_into().unwrap()))
                } else {
                    None
                };
                let compression = vint(&header, &mut h)?;
                let _host = vint(&header, &mut h)?;
                let name_len = vint(&header, &mut h)? as usize;
                let name = String::from_utf8_lossy(header.get(h..h + name_len).ok_or_else(bad)?).into_owned();
                h += name_len;
                // Extra records, at the end of the header: encryption and links (to files that hold the data) matter
                let (mut encrypted, mut link) = (false, false);
                let mut h = header.len().saturating_sub(extra_size as usize).max(h);
                while h < header.len() {
                    let record_size = vint(&header, &mut h)? as usize;
                    let record_start = h;
                    match vint(&header, &mut h)? {
                        1 => encrypted = true,
                        5 => link = true,
                        _ => (),
                    }
                    h = record_start + record_size;
                }
                entries.push(Entry5 {
                    name,
                    dir: file_flags & 0x01 != 0,
                    solid: compression & 0x40 != 0,
                    method: (compression >> 7) & 7,
                    dict: (compression >> 10) & 0x1F,
                    compression,
                    link,
                    version: compression & 0x3F,
                    crc,
                    data,
                    packed: data_size,
                    size,
                    encrypted,
                    split: flags & 0x18 != 0,
                });
            },
            5 => break,
            _ => (),
        }
        pos = data.checked_add(data_size).ok_or_else(bad)?;
        if pos >= len {
            break
        }
    }

    let all: u64 = entries.iter().filter(|e| !e.dir).map(|e| e.size).sum();
    out.set_total(all);
    let mut decoder: Option<Box<Rar50>> = None;
    for entry in &entries {
        if entry.dir {
            out.dir(&entry.name)?;
            continue
        }
        if entry.encrypted {
            return Err(Error::Password)
        }
        if entry.link {
            return Err(Error::Unsupported("RAR link".into()))
        }
        if entry.split {
            return Err(Error::MultiVolume)
        }
        let mut data = Part::buffered(file, entry.data, entry.packed);
        if entry.method == 0 {
            out.file(&entry.name, &mut data, entry.size, entry.crc)?;
            continue
        }
        if entry.version > 1 {
            return Err(Error::Unsupported(format!("RAR 5 version {}", entry.version)))
        }
        let decoder = decoder.get_or_insert_with(|| Box::new(Rar50::new()));
        // The window needs to reach as far back as the dictionary, or over everything there is, if that's less
        let dict = (128u64 << 10) << (entry.dict & 0x1F);
        let dict = if entry.version == 1 { dict + dict / 32 * ((entry.compression >> 15) & 0x1F) } else { dict };
        let window = dict.min(all.max(1)).next_power_of_two().max(1 << 18);
        let mut reader = decoder.file(data, entry.size, entry.solid, window, entry.version == 1)?;
        out.file(&entry.name, &mut reader, entry.size, entry.crc)?;
        reader.finish();
    }
    Ok(())
}
