use zeroize::{Zeroize, ZeroizeOnDrop};

use crate::error::CryptoError;

const TAG_INTEGER: u8 = 0x02;
const TAG_BIT_STRING: u8 = 0x03;
const TAG_SEQUENCE: u8 = 0x30;

/// Minimal DER encoding for TeamSpeak 3 P-256 public key:
/// `SEQUENCE { BIT STRING(0x00, unused=7), INTEGER(32), INTEGER(x), INTEGER(y) }`.
pub fn encode_ts3_public_key_der(x: &[u8; 32], y: &[u8; 32]) -> Vec<u8> {
    let mut inner = Vec::with_capacity(80);
    // BitString: unused_bits = 7, byte = 0x00 (single bit 0 = public only)
    write_tlv(&mut inner, TAG_BIT_STRING, &[7, 0x00]);
    write_unsigned_integer(&mut inner, &[32]);
    write_unsigned_integer(&mut inner, x);
    write_unsigned_integer(&mut inner, y);

    let mut out = Vec::with_capacity(inner.len() + 4);
    write_tlv(&mut out, TAG_SEQUENCE, &inner);
    out
}

/// Minimal DER encoding for TeamSpeak 3 P-256 private key (matches `LocalIdentity.toASN()`):
/// `SEQUENCE { BIT STRING(0x80, unused=7), INTEGER(32), INTEGER(x), INTEGER(y), INTEGER(d) }`.
pub fn encode_ts3_private_key_der(x: &[u8; 32], y: &[u8; 32], d: &[u8; 32]) -> Vec<u8> {
    let mut inner = Vec::with_capacity(120);
    // DERBitString(128) in BouncyCastle encodes bit value 0x80 with 7 unused trailing bits:
    // bytes = [0x07, 0x80].
    write_tlv(&mut inner, TAG_BIT_STRING, &[7, 0x80]);
    write_unsigned_integer(&mut inner, &[32]);
    write_unsigned_integer(&mut inner, x);
    write_unsigned_integer(&mut inner, y);
    write_unsigned_integer(&mut inner, d);

    let mut out = Vec::with_capacity(inner.len() + 4);
    write_tlv(&mut out, TAG_SEQUENCE, &inner);
    out
}

#[derive(Zeroize, ZeroizeOnDrop)]
pub struct DecodedTs3Key {
    pub x: Option<[u8; 32]>,
    pub y: Option<[u8; 32]>,
    pub d: Option<[u8; 32]>,
}

impl std::fmt::Debug for DecodedTs3Key {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("DecodedTs3Key")
            .field("has_private_key", &self.d.is_some())
            .finish_non_exhaustive()
    }
}

/// Decodes TeamSpeak 3 custom DER public/private key structures.
/// Supports flags `0x00` (public only), `0x80` (public + private), and `0xC0` (private only).
pub fn decode_ts3_key_der(der: &[u8]) -> Result<DecodedTs3Key, CryptoError> {
    let (seq_body, trailing) = read_tlv(der, TAG_SEQUENCE)?;
    if !trailing.is_empty() {
        return Err(CryptoError::InvalidDer("trailing bytes after DER sequence"));
    }

    let (flags_bytes, rest) = read_tlv(seq_body, TAG_BIT_STRING)?;
    if flags_bytes.len() < 2 {
        return Err(CryptoError::InvalidDer("bit string too short"));
    }
    let unused_bits = flags_bytes[0];
    if unused_bits > 7 {
        return Err(CryptoError::InvalidDer("invalid bit string unused bits"));
    }
    // BouncyCastle's DERBitString.intValue() returns the first data byte (masking unused bits).
    let flags = flags_bytes[1] & (0xFFu8.wrapping_shl(u32::from(unused_bits)));

    let (key_size_bytes, rest) = read_tlv(rest, TAG_INTEGER)?;
    if parse_unsigned_32(key_size_bytes)? != {
        let mut expected = [0u8; 32];
        expected[31] = 32;
        expected
    } {
        return Err(CryptoError::InvalidDer("unsupported key size in DER"));
    }

    match flags {
        0x00 => {
            let (x_raw, rest) = read_tlv(rest, TAG_INTEGER)?;
            let (y_raw, rest) = read_tlv(rest, TAG_INTEGER)?;
            if !rest.is_empty() {
                return Err(CryptoError::InvalidDer(
                    "trailing bytes in DER key sequence",
                ));
            }
            Ok(DecodedTs3Key {
                x: Some(parse_unsigned_32(x_raw)?),
                y: Some(parse_unsigned_32(y_raw)?),
                d: None,
            })
        }
        0x80 => {
            let (x_raw, rest) = read_tlv(rest, TAG_INTEGER)?;
            let (y_raw, rest) = read_tlv(rest, TAG_INTEGER)?;
            let (d_raw, rest) = read_tlv(rest, TAG_INTEGER)?;
            if !rest.is_empty() {
                return Err(CryptoError::InvalidDer(
                    "trailing bytes in DER key sequence",
                ));
            }
            Ok(DecodedTs3Key {
                x: Some(parse_unsigned_32(x_raw)?),
                y: Some(parse_unsigned_32(y_raw)?),
                d: Some(parse_unsigned_32(d_raw)?),
            })
        }
        0xC0 => {
            let (d_raw, rest) = read_tlv(rest, TAG_INTEGER)?;
            if !rest.is_empty() {
                return Err(CryptoError::InvalidDer(
                    "trailing bytes in DER key sequence",
                ));
            }
            Ok(DecodedTs3Key {
                x: None,
                y: None,
                d: Some(parse_unsigned_32(d_raw)?),
            })
        }
        _ => Err(CryptoError::InvalidDer("unsupported key flags in DER")),
    }
}

fn write_unsigned_integer(out: &mut Vec<u8>, big_endian: &[u8]) {
    let trimmed = match big_endian.iter().position(|&b| b != 0) {
        Some(idx) => &big_endian[idx..],
        None => &[0u8][..],
    };
    let needs_pad = trimmed[0] & 0x80 != 0;
    let total_len = trimmed.len() + usize::from(needs_pad);
    out.push(TAG_INTEGER);
    write_length(out, total_len);
    if needs_pad {
        out.push(0x00);
    }
    out.extend_from_slice(trimmed);
}

fn write_tlv(out: &mut Vec<u8>, tag: u8, value: &[u8]) {
    out.push(tag);
    write_length(out, value.len());
    out.extend_from_slice(value);
}

fn write_length(out: &mut Vec<u8>, len: usize) {
    if len < 0x80 {
        out.push(len as u8);
    } else if len <= 0xFF {
        out.push(0x81);
        out.push(len as u8);
    } else {
        out.push(0x82);
        out.push(((len >> 8) & 0xFF) as u8);
        out.push((len & 0xFF) as u8);
    }
}

fn read_tlv(input: &[u8], expected_tag: u8) -> Result<(&[u8], &[u8]), CryptoError> {
    if input.len() < 2 {
        return Err(CryptoError::InvalidDer("unexpected EOF reading TLV"));
    }
    if input[0] != expected_tag {
        return Err(CryptoError::InvalidDer("unexpected DER tag"));
    }
    let first_len = input[1];
    let (len, header_len) = if first_len < 0x80 {
        (usize::from(first_len), 2usize)
    } else {
        let count = usize::from(first_len & 0x7F);
        if count == 0 || count > 2 || input.len() < 2 + count {
            return Err(CryptoError::InvalidDer("invalid DER length encoding"));
        }
        let mut val = 0usize;
        for &b in &input[2..2 + count] {
            val = (val << 8) | usize::from(b);
        }
        (val, 2 + count)
    };
    let end = header_len
        .checked_add(len)
        .ok_or(CryptoError::InvalidDer("DER length overflow"))?;
    if end > input.len() {
        return Err(CryptoError::InvalidDer("DER value truncated"));
    }
    Ok((&input[header_len..end], &input[end..]))
}

fn parse_unsigned_32(raw: &[u8]) -> Result<[u8; 32], CryptoError> {
    if raw.is_empty() {
        return Err(CryptoError::InvalidDer("empty DER integer"));
    }
    // Reject negative DER integers (top bit set without leading 0x00).
    if raw[0] & 0x80 != 0 {
        return Err(CryptoError::InvalidDer("negative DER integer"));
    }
    let stripped = match raw.iter().position(|&b| b != 0) {
        Some(idx) => &raw[idx..],
        None => &[0u8][..],
    };
    if stripped.len() > 32 {
        return Err(CryptoError::InvalidDer("DER integer exceeds 32 bytes"));
    }
    let mut out = [0u8; 32];
    out[32 - stripped.len()..].copy_from_slice(stripped);
    Ok(out)
}
