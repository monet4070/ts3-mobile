use curve25519_dalek::{
    edwards::{CompressedEdwardsY, EdwardsPoint},
    traits::Identity as _,
};
use sha2::{Digest, Sha512};

use crate::error::CryptoError;

/// Official TeamSpeak root public key used as the trust anchor for `initivexpand2` license chains.
pub const LICENSE_ROOT_KEY: [u8; 32] = [
    0xcd, 0x0d, 0xe2, 0xae, 0xd4, 0x63, 0x45, 0x50, 0x9a, 0x7e, 0x3c, 0xfd, 0x8f, 0x68, 0xb3, 0xdc,
    0x75, 0x55, 0xb2, 0x9d, 0xcc, 0xec, 0x73, 0xcd, 0x18, 0x75, 0x0f, 0x99, 0x38, 0x12, 0x40, 0x8a,
];

/// Hard cap on license chain depth to prevent unbounded Ed25519 scalar multiplication DoS.
pub const MAX_LICENSE_CHAIN_BLOCKS: usize = 16;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LicenseBlockType {
    Intermediate = 0,
    Server = 2,
    Ts5Server = 8,
    Ephemeral = 32,
}

impl LicenseBlockType {
    fn from_byte(byte: u8) -> Result<Self, CryptoError> {
        match byte {
            0 => Ok(Self::Intermediate),
            2 => Ok(Self::Server),
            8 => Ok(Self::Ts5Server),
            32 => Ok(Self::Ephemeral),
            _ => Err(CryptoError::InvalidLicense("unknown license block type")),
        }
    }
}

#[derive(Debug, Clone)]
pub struct LicenseBlock {
    pub public_key: [u8; 32],
    pub block_type: LicenseBlockType,
    pub start: u32,
    pub end: u32,
    /// First 32 bytes of SHA-512 over this block's raw payload excluding the leading key-type byte.
    pub hash: [u8; 32],
}

/// Parses a TeamSpeak 3.1+ / TS5 / TS6 binary license chain (`l` parameter in `initivexpand2`).
pub fn parse_license_chain(input: &[u8]) -> Result<Vec<LicenseBlock>, CryptoError> {
    if input.is_empty() {
        return Err(CryptoError::InvalidLicense("empty license chain"));
    }
    if input[0] != 1 {
        return Err(CryptoError::InvalidLicense(
            "unsupported license chain version",
        ));
    }

    let mut pos = 1usize;
    let mut blocks = Vec::new();

    while pos < input.len() {
        if blocks.len() >= MAX_LICENSE_CHAIN_BLOCKS {
            return Err(CryptoError::InvalidLicense(
                "license chain exceeds maximum depth",
            ));
        }
        let block_start = pos;
        if pos + 42 > input.len() {
            return Err(CryptoError::InvalidLicense("truncated license header"));
        }
        let key_type = input[pos];
        if key_type != 0 {
            return Err(CryptoError::InvalidLicense("unsupported license key type"));
        }
        pos += 1;

        let mut public_key = [0u8; 32];
        public_key.copy_from_slice(&input[pos..pos + 32]);
        pos += 32;

        let block_type = LicenseBlockType::from_byte(input[pos])?;
        pos += 1;

        let start =
            u32::from_be_bytes([input[pos], input[pos + 1], input[pos + 2], input[pos + 3]])
                & 0x00FF_FFFF;
        pos += 4;
        let end = u32::from_be_bytes([input[pos], input[pos + 1], input[pos + 2], input[pos + 3]])
            & 0x00FF_FFFF;
        pos += 4;

        match block_type {
            LicenseBlockType::Intermediate => {
                if pos + 4 > input.len() {
                    return Err(CryptoError::InvalidLicense("truncated intermediate block"));
                }
                pos += 4;
                pos = skip_null_terminated(input, pos)?;
            }
            LicenseBlockType::Server => {
                if pos + 5 > input.len() {
                    return Err(CryptoError::InvalidLicense("truncated server block"));
                }
                pos += 5;
                pos = skip_null_terminated(input, pos)?;
            }
            LicenseBlockType::Ts5Server => {
                if pos + 2 > input.len() {
                    return Err(CryptoError::InvalidLicense("truncated ts5 server block"));
                }
                let _server_type = input[pos];
                let prop_count = usize::from(input[pos + 1]);
                pos += 2;
                for _ in 0..prop_count {
                    if pos >= input.len() {
                        return Err(CryptoError::InvalidLicense("truncated ts5 property length"));
                    }
                    let len = usize::from(input[pos]);
                    pos += 1;
                    if pos + len > input.len() {
                        return Err(CryptoError::InvalidLicense(
                            "truncated ts5 property payload",
                        ));
                    }
                    pos += len;
                }
            }
            LicenseBlockType::Ephemeral => {}
        }

        let digest = Sha512::digest(&input[block_start + 1..pos]);
        let mut hash = [0u8; 32];
        hash.copy_from_slice(&digest[..32]);

        blocks.push(LicenseBlock {
            public_key,
            block_type,
            start,
            end,
            hash,
        });
    }

    if blocks.is_empty() {
        return Err(CryptoError::InvalidLicense("license chain has no blocks"));
    }
    Ok(blocks)
}

/// Derives the final Ed25519 ephemeral public key from a parsed license chain anchored at `LICENSE_ROOT_KEY`.
pub fn derive_license_chain_key(blocks: &[LicenseBlock]) -> Result<[u8; 32], CryptoError> {
    if blocks.is_empty() {
        return Err(CryptoError::InvalidLicense("license chain has no blocks"));
    }
    if blocks.len() > MAX_LICENSE_CHAIN_BLOCKS {
        return Err(CryptoError::InvalidLicense(
            "license chain exceeds maximum depth",
        ));
    }
    let mut current = LICENSE_ROOT_KEY;
    for block in blocks {
        current = derive_license_step(block, &current)?;
    }
    Ok(current)
}

fn derive_license_step(
    block: &LicenseBlock,
    parent_key: &[u8; 32],
) -> Result<[u8; 32], CryptoError> {
    let mut scalar = block.hash;
    clamp_ed25519_scalar(&mut scalar);

    // Matches Ed25519Ref10 `ge_frombytes_negate_vartime` on both points, then `h * (-P) + (-Q)`
    // followed by flipping bit 7 of byte 31 on output (`-R`), which equals `h * P + Q`.
    let p = decompress_edwards(&block.public_key)?;
    let q = decompress_edwards(parent_key)?;
    let r = scalar_mult_raw(&scalar, &p) + q;
    Ok(r.compress().to_bytes())
}

pub(crate) fn clamp_ed25519_scalar(scalar: &mut [u8; 32]) {
    scalar[0] &= 248;
    scalar[31] &= 63;
    scalar[31] |= 64;
}

pub(crate) fn decompress_edwards(bytes: &[u8; 32]) -> Result<EdwardsPoint, CryptoError> {
    CompressedEdwardsY(*bytes)
        .decompress()
        .ok_or(CryptoError::InvalidKey("invalid Ed25519 curve point"))
}

/// Exact bit-by-bit 255-bit unsigned little-endian scalar multiplication matching Ed25519Ref10's
/// `ge_scalarmult_vartime` without reducing modulo group order `L`.
pub(crate) fn scalar_mult_raw(scalar_le: &[u8; 32], point: &EdwardsPoint) -> EdwardsPoint {
    let mut acc = EdwardsPoint::identity();
    let mut addend = *point;
    for (byte_idx, &byte) in scalar_le.iter().enumerate() {
        let bit_limit = if byte_idx == 31 { 7 } else { 8 };
        for bit in 0..bit_limit {
            if (byte >> bit) & 1 != 0 {
                acc += addend;
            }
            addend = addend + addend;
        }
    }
    acc
}

fn skip_null_terminated(input: &[u8], start: usize) -> Result<usize, CryptoError> {
    let rel = input[start..]
        .iter()
        .position(|&b| b == 0)
        .ok_or(CryptoError::InvalidLicense("string not null-terminated"))?;
    Ok(start + rel + 1)
}
