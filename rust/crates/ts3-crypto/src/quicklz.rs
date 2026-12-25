use crate::error::CryptoError;

/// Memory-safe QuickLZ 1.5.0 decompressor supporting level 1, level 3, and uncompressed blocks.
pub fn decompress(source: &[u8], max_decompressed: usize) -> Result<Vec<u8>, CryptoError> {
    if source.is_empty() {
        return Err(CryptoError::QuickLz("empty QuickLZ buffer"));
    }
    let flags = source[0];
    let level = (flags >> 2) & 0x03;
    if level != 1 && level != 3 {
        return Err(CryptoError::QuickLz("unsupported QuickLZ level"));
    }
    let header_len = if flags & 0x02 != 0 { 9usize } else { 3usize };
    if source.len() < header_len {
        return Err(CryptoError::QuickLz("truncated QuickLZ header"));
    }

    let size_decompressed = if header_len == 9 {
        read_le_u32(source, 5)? as usize
    } else {
        usize::from(source[2])
    };
    if size_decompressed > max_decompressed {
        return Err(CryptoError::QuickLz("decompressed payload exceeds limit"));
    }
    if size_decompressed == 0 {
        return Ok(Vec::new());
    }

    // Uncompressed block passthrough.
    if flags & 0x01 == 0 {
        let end = header_len
            .checked_add(size_decompressed)
            .ok_or(CryptoError::QuickLz("length overflow"))?;
        if end > source.len() {
            return Err(CryptoError::QuickLz(
                "truncated uncompressed QuickLZ payload",
            ));
        }
        return Ok(source[header_len..end].to_vec());
    }

    let mut dst = vec![0u8; size_decompressed];
    let mut src_pos = header_len;
    let mut dst_pos = 0usize;
    let mut cword_val: u32 = 1;
    let mut hash_table = [0usize; 4096];
    let mut hash_counter = [0u8; 4096];
    let last_matchstart = size_decompressed.saturating_sub(11);
    let mut last_hashed: isize = -1;
    let mut fetch: u32 = 0;

    loop {
        if cword_val == 1 {
            cword_val = read_le_u32(source, src_pos)?;
            src_pos += 4;
            if dst_pos <= last_matchstart {
                fetch = if level == 1 {
                    read_le_u24(source, src_pos)?
                } else {
                    read_le_u32(source, src_pos)?
                };
            }
        }

        if (cword_val & 1) == 1 {
            if dst_pos > last_matchstart {
                return Err(CryptoError::QuickLz("match command past tail boundary"));
            }
            cword_val >>= 1;
            let (offset2, matchlen) = if level == 1 {
                let hash = ((fetch >> 4) & 0x0FFF) as usize;
                if hash_counter[hash] == 0 {
                    return Err(CryptoError::QuickLz("unpopulated QuickLZ hash entry"));
                }
                let off = hash_table[hash];
                let len = if (fetch & 0x0F) != 0 {
                    src_pos += 2;
                    ((fetch & 0x0F) + 2) as usize
                } else {
                    let b = *source
                        .get(src_pos + 2)
                        .ok_or(CryptoError::QuickLz("truncated level-1 match length"))?;
                    src_pos += 3;
                    usize::from(b)
                };
                (off, len)
            } else {
                let (offset, len) = if (fetch & 3) == 0 {
                    src_pos += 1;
                    (((fetch & 0xFF) >> 2) as usize, 3usize)
                } else if (fetch & 2) == 0 {
                    src_pos += 2;
                    (((fetch & 0xFFFF) >> 2) as usize, 3usize)
                } else if (fetch & 1) == 0 {
                    let off = ((fetch & 0xFFFF) >> 6) as usize;
                    let len = (((fetch >> 2) & 0x0F) + 3) as usize;
                    src_pos += 2;
                    (off, len)
                } else if (fetch & 0x7F) != 3 {
                    let off = ((fetch >> 7) & 0x1FFFF) as usize;
                    let len = (((fetch >> 2) & 0x1F) + 2) as usize;
                    src_pos += 3;
                    (off, len)
                } else {
                    let off = (fetch >> 15) as usize;
                    let len = (((fetch >> 7) & 0xFF) + 3) as usize;
                    src_pos += 4;
                    (off, len)
                };
                let off2 = dst_pos.checked_sub(offset).ok_or(CryptoError::QuickLz(
                    "invalid level-3 back-reference offset",
                ))?;
                (off2, len)
            };

            if matchlen < 3 || dst_pos + matchlen > size_decompressed || offset2 >= dst_pos {
                return Err(CryptoError::QuickLz("invalid QuickLZ match bounds"));
            }
            for i in 0..matchlen {
                dst[dst_pos + i] = dst[offset2 + i];
            }
            dst_pos += matchlen;

            if level == 1 {
                let mut h = (last_hashed + 1) as usize;
                let limit = dst_pos.saturating_sub(matchlen);
                while h <= limit {
                    let f = read_le_u24(&dst, h)?;
                    let hash = (((f >> 12) ^ f) & 0x0FFF) as usize;
                    hash_table[hash] = h;
                    hash_counter[hash] = 1;
                    h += 1;
                }
                last_hashed = dst_pos as isize - 1;
                if cword_val != 1 && dst_pos <= last_matchstart {
                    fetch = read_le_u24(source, src_pos)?;
                }
            } else if cword_val != 1 && dst_pos <= last_matchstart {
                fetch = read_le_u32(source, src_pos)?;
            }
        } else if dst_pos <= last_matchstart {
            let byte = *source
                .get(src_pos)
                .ok_or(CryptoError::QuickLz("unexpected EOF in literal"))?;
            dst[dst_pos] = byte;
            dst_pos += 1;
            src_pos += 1;
            cword_val >>= 1;

            if level == 1 {
                while last_hashed < dst_pos as isize - 3 {
                    last_hashed += 1;
                    let h = last_hashed as usize;
                    let f = read_le_u24(&dst, h)?;
                    let hash = (((f >> 12) ^ f) & 0x0FFF) as usize;
                    hash_table[hash] = h;
                    hash_counter[hash] = 1;
                }
                if src_pos + 2 < source.len() {
                    fetch = ((fetch >> 8) & 0xFFFF) | (u32::from(source[src_pos + 2]) << 16);
                } else if dst_pos <= last_matchstart {
                    return Err(CryptoError::QuickLz("truncated QuickLZ lookahead"));
                }
            } else if src_pos + 3 < source.len() {
                fetch = ((fetch >> 8) & 0xFFFF)
                    | (u32::from(source[src_pos + 2]) << 16)
                    | (u32::from(source[src_pos + 3]) << 24);
            } else if dst_pos <= last_matchstart {
                return Err(CryptoError::QuickLz("truncated level-3 lookahead"));
            }
        } else {
            while dst_pos < size_decompressed {
                if cword_val == 1 {
                    src_pos += 4;
                    cword_val = 0x8000_0000;
                }
                let byte = *source
                    .get(src_pos)
                    .ok_or(CryptoError::QuickLz("truncated QuickLZ tail"))?;
                dst[dst_pos] = byte;
                dst_pos += 1;
                src_pos += 1;
                cword_val >>= 1;
            }
            return Ok(dst);
        }
    }
}

fn read_le_u24(buf: &[u8], offset: usize) -> Result<u32, CryptoError> {
    if offset + 3 > buf.len() {
        return Err(CryptoError::QuickLz("unexpected EOF reading 24-bit value"));
    }
    Ok(u32::from(buf[offset])
        | (u32::from(buf[offset + 1]) << 8)
        | (u32::from(buf[offset + 2]) << 16))
}

fn read_le_u32(buf: &[u8], offset: usize) -> Result<u32, CryptoError> {
    if offset + 4 > buf.len() {
        return Err(CryptoError::QuickLz("unexpected EOF reading 32-bit value"));
    }
    Ok(u32::from_le_bytes([
        buf[offset],
        buf[offset + 1],
        buf[offset + 2],
        buf[offset + 3],
    ]))
}
