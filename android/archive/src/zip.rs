//! ZIP archives, read from their central directory (PKWARE's APPNOTE.TXT). Stored, deflated and LZMA files; ZIP64;
//! archives with something in front of them (self-extracting ones); names in code pages (see `names`).

use crate::{lzma::LzmaReader, names, read_exact_at, Error, Output, Part};
use flate2::read::DeflateDecoder;
use std::{fs::File, io::Read};

struct Entry {
    name: String,
    flags: u16,
    method: u16,
    crc: u32,
    packed: u64,
    size: u64,
    local: u64,
    dir: bool,
}

fn u16_at(b: &[u8], i: usize) -> u16 {
    u16::from_le_bytes([b[i], b[i + 1]])
}

fn u32_at(b: &[u8], i: usize) -> u32 {
    u32::from_le_bytes([b[i], b[i + 1], b[i + 2], b[i + 3]])
}

fn u64_at(b: &[u8], i: usize) -> u64 {
    u64::from_le_bytes(b[i..i + 8].try_into().unwrap())
}

pub(crate) fn extract(file: &File, out: &mut Output) -> Result<(), Error> {
    let len = file.metadata()?.len();

    // The end of central directory record: 22 bytes and a comment of up to 64 KiB, at the very end
    let tail_len = len.min(22 + 0xFFFF) as usize;
    let mut tail = vec![0u8; tail_len];
    read_exact_at(file, &mut tail, len - tail_len as u64)?;
    let eocd = (0..tail_len.saturating_sub(21))
        .rev()
        .find(|&i| tail[i..i + 4] == *b"PK\x05\x06")
        .ok_or(Error::NotArchive)?;
    let eocd_pos = len - (tail_len - eocd) as u64;
    let e = &tail[eocd..];
    if u16_at(e, 4) != 0 && u16_at(e, 4) != 0xFFFF {
        return Err(Error::MultiVolume)
    }
    let mut count = u64::from(u16_at(e, 10));
    let mut cd_size = u64::from(u32_at(e, 12));
    let mut cd_offset = u64::from(u32_at(e, 16));
    // Where the central directory should end: at the ZIP64 record if there is one, else at this record
    let mut cd_end = eocd_pos;

    // ZIP64: a locator right in front points to a bigger record
    if eocd_pos >= 20 {
        let mut locator = [0u8; 20];
        read_exact_at(file, &mut locator, eocd_pos - 20)?;
        if locator[..4] == *b"PK\x06\x07" {
            let record_pos = u64_at(&locator, 8);
            let mut record = [0u8; 56];
            // The record's own offset is off by as much as everything else if something was put in front
            let found = [record_pos, (eocd_pos - 20).saturating_sub(56)].into_iter().find(|&pos| {
                read_exact_at(file, &mut record, pos).is_ok() && record[..4] == *b"PK\x06\x06"
            });
            if let Some(pos) = found {
                count = u64_at(&record, 32);
                cd_size = u64_at(&record, 40);
                cd_offset = u64_at(&record, 48);
                cd_end = pos;
            }
        }
    }

    // Anything in front of the archive (a self-extractor, say) shifts every offset in it by the same amount
    let shift = cd_end.checked_sub(cd_offset.checked_add(cd_size).ok_or(Error::NotArchive)?).ok_or(Error::NotArchive)?;
    if cd_size > 1 << 30 {
        return Err(Error::NotArchive)
    }
    let mut cd = vec![0u8; cd_size as usize];
    read_exact_at(file, &mut cd, cd_offset + shift)?;

    // The central directory: one header per file
    struct Raw<'a> {
        name: &'a [u8],
        unicode: Option<String>,
        flags: u16,
        method: u16,
        crc: u32,
        packed: u64,
        size: u64,
        local: u64,
        attributes: u32,
    }
    let mut raws = Vec::new();
    let mut i = 0;
    while i + 46 <= cd.len() && cd[i..i + 4] == *b"PK\x01\x02" {
        let h = &cd[i..];
        let (name_len, extra_len, comment_len) =
            (u16_at(h, 28) as usize, u16_at(h, 30) as usize, u16_at(h, 32) as usize);
        if i + 46 + name_len + extra_len + comment_len > cd.len() {
            return Err(Error::Corrupt("ZIP index".into()))
        }
        let name = &h[46..46 + name_len];
        let extra = &h[46 + name_len..46 + name_len + extra_len];
        let mut packed = u64::from(u32_at(h, 20));
        let mut size = u64::from(u32_at(h, 24));
        let mut local = u64::from(u32_at(h, 42));
        let mut unicode = None;
        // Extra fields: ZIP64 sizes and offset, and Info-ZIP's UTF-8 name
        let mut j = 0;
        while j + 4 <= extra.len() {
            let (id, len) = (u16_at(extra, j), u16_at(extra, j + 2) as usize);
            let data = &extra[(j + 4).min(extra.len())..(j + 4 + len).min(extra.len())];
            if id == 0x0001 {
                // Only the fields whose ordinary value is all ones are here, in this order
                let mut k = 0;
                for field in [&mut size, &mut packed, &mut local] {
                    if *field == 0xFFFF_FFFF && k + 8 <= data.len() {
                        *field = u64_at(data, k);
                        k += 8;
                    }
                }
            } else if id == 0x7075 && data.len() > 5 && data[0] == 1 {
                // Used only if it was written for this very name (its CRC matches)
                if crc32fast::hash(name) == u32_at(data, 1) {
                    unicode = std::str::from_utf8(&data[5..]).ok().map(str::to_owned);
                }
            }
            j += 4 + len;
        }
        raws.push(Raw {
            name,
            unicode,
            flags: u16_at(h, 8),
            method: u16_at(h, 10),
            crc: u32_at(h, 16),
            packed,
            size,
            local,
            attributes: u32_at(h, 38),
        });
        i += 46 + name_len + extra_len + comment_len;
    }
    if (raws.len() as u64) < count && count != 0xFFFF {
        return Err(Error::Corrupt("ZIP index".into()))
    }

    // Names without the UTF-8 flag are in some code page, the same one for the whole archive
    let page = names::guess(raws.iter().filter(|r| r.flags & 0x800 == 0 && r.unicode.is_none()).map(|r| r.name));
    let entries: Vec<Entry> = raws
        .into_iter()
        .map(|r| {
            let name = match r.unicode {
                Some(name) => name,
                None if r.flags & 0x800 != 0 => String::from_utf8_lossy(r.name).into_owned(),
                None => page.decode(r.name),
            };
            let dir = name.ends_with('/') || name.ends_with('\\') || (r.attributes & 0x10 != 0 && r.size == 0);
            Entry {
                name,
                flags: r.flags,
                method: r.method,
                crc: r.crc,
                packed: r.packed,
                size: r.size,
                local: r.local,
                dir,
            }
        })
        .collect();

    out.set_total(entries.iter().map(|e| e.size).sum());
    for entry in &entries {
        if entry.dir {
            out.dir(&entry.name)?;
            continue
        }
        if entry.flags & 1 != 0 {
            return Err(Error::Password)
        }
        // The local header repeats the name and has its own extra field, so the data starts after both
        let mut local = [0u8; 30];
        read_exact_at(file, &mut local, entry.local + shift)?;
        if local[..4] != *b"PK\x03\x04" {
            return Err(Error::Corrupt(format!("{}: no header", entry.name)))
        }
        let start = entry.local + shift + 30 + u64::from(u16_at(&local, 26)) + u64::from(u16_at(&local, 28));
        let mut data = Part::buffered(file, start, entry.packed);
        let mut reader: Box<dyn Read> = match entry.method {
            0 => Box::new(data),
            8 => Box::new(DeflateDecoder::new(data)),
            14 => {
                // LZMA: the encoder's version (2 bytes), the properties' size (2) and the properties
                let mut header = [0u8; 4];
                data.read_exact(&mut header)?;
                let mut props = vec![0u8; u16_at(&header, 2) as usize];
                data.read_exact(&mut props)?;
                Box::new(LzmaReader::new(data, &props, Some(entry.size))?)
            },
            99 => return Err(Error::Password),
            9 => return Err(Error::Unsupported("Deflate64".into())),
            12 => return Err(Error::Unsupported("BZIP2".into())),
            93 => return Err(Error::Unsupported("Zstandard".into())),
            95 => return Err(Error::Unsupported("XZ".into())),
            98 => return Err(Error::Unsupported("PPMd".into())),
            other => return Err(Error::Unsupported(format!("ZIP method {}", other))),
        };
        out.file(&entry.name, &mut reader, entry.size, Some(entry.crc))?;
    }
    Ok(())
}

