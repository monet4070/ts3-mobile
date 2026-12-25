use std::fmt;

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use p256::{
    ecdsa::{
        signature::{Signer, Verifier},
        DerSignature, SigningKey, VerifyingKey,
    },
    elliptic_curve::{
        sec1::{FromSec1Point, ToSec1Point},
        Generate,
    },
    PublicKey, Sec1Point, SecretKey,
};
use sha1::{Digest, Sha1};
use zeroize::{Zeroize, Zeroizing};

use crate::{
    asn1::{decode_ts3_key_der, encode_ts3_private_key_der, encode_ts3_public_key_der},
    error::{CryptoError, DesktopIniError},
};

pub const MAX_IDENTITY_MATERIAL_BYTES: usize = 64 * 1024;
pub const MIN_TARGET_SECURITY_LEVEL: u32 = 1;
pub const MAX_TARGET_SECURITY_LEVEL: u32 = 32;

const OBFUSCATION_KEY: &[u8] = b"b9dfaa7bee6ac57ac7b65f1094a1c155e747327bc2fe5d51c512023fe54a280201004e90ad1daaae1075d53b7d571c30e063b5a62a4a017bb394833aa0983e6e";
const BACKUP_MAGIC: &[u8] = b"TS3M-ID-BACKUP\0\0";
const UTF8_BOM: &[u8] = &[0xEF, 0xBB, 0xBF];
const DISPLAY_KEYS: &[&str] = &["id", "nickname", "phonetic_nickname", "description", "name"];

#[derive(Clone, PartialEq, Eq)]
pub struct IdentitySummary {
    pub uid: String,
    pub key_offset: u64,
    pub security_level: u32,
}

impl fmt::Debug for IdentitySummary {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("IdentitySummary")
            .field("uid", &"<redacted>")
            .field("key_offset", &self.key_offset)
            .field("security_level", &self.security_level)
            .finish()
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SecurityProgress {
    pub current_level: u32,
    pub target_level: u32,
    pub best_offset: u64,
    pub hashes_checked: u64,
}

pub struct ImprovedIdentity {
    pub material: String,
    pub summary: IdentitySummary,
    pub reached_target: bool,
    pub hashes_checked: u64,
}

impl fmt::Debug for ImprovedIdentity {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ImprovedIdentity")
            .field("summary", &self.summary)
            .field("reached_target", &self.reached_target)
            .field("hashes_checked", &self.hashes_checked)
            .finish()
    }
}

/// TeamSpeak 3 client identity backed by a NIST P-256 keypair and PoW key offset.
/// Sensitive key material is zeroized on drop and redacted in debug output.
#[derive(Clone)]
pub struct LocalIdentity {
    secret_key: SecretKey,
    public_key: PublicKey,
    key_offset: u64,
}

impl fmt::Debug for LocalIdentity {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("LocalIdentity")
            .field("uid", &"<redacted>")
            .field("key_offset", &self.key_offset)
            .field("security_level", &self.security_level())
            .finish()
    }
}

impl LocalIdentity {
    /// Generates a new random P-256 identity and improves it to `security_level`.
    pub fn generate(security_level: u32) -> Result<Self, CryptoError> {
        if security_level > MAX_TARGET_SECURITY_LEVEL {
            return Err(CryptoError::InvalidSecurityLevel(security_level));
        }
        let secret_key = SecretKey::try_generate()
            .map_err(|_| CryptoError::InvalidKey("identity generation failed"))?;
        let public_key = secret_key.public_key();
        let mut identity = Self {
            secret_key,
            public_key,
            key_offset: 0,
        };
        if security_level > 0 {
            let improved =
                improve_identity_in_place(&mut identity, security_level, || false, |_| {});
            let _ = improved;
        }
        Ok(identity)
    }

    /// Loads an identity from a raw 32-byte P-256 private scalar and key offset.
    pub fn from_scalar_bytes(scalar: &[u8; 32], key_offset: u64) -> Result<Self, CryptoError> {
        let secret_key = SecretKey::from_slice(scalar)
            .map_err(|_| CryptoError::InvalidKey("invalid P-256 scalar"))?;
        let public_key = secret_key.public_key();
        Ok(Self {
            secret_key,
            public_key,
            key_offset,
        })
    }

    /// Parses a TeamSpeak INI identity string (`[Identity]\r\nidentity="offsetV..."`).
    pub fn from_ini(material: &str) -> Result<Self, CryptoError> {
        if material.len() > MAX_IDENTITY_MATERIAL_BYTES {
            return Err(CryptoError::invalid_identity());
        }
        let normalized = Zeroizing::new(normalize_desktop_ini(material.as_bytes())?);
        let value =
            extract_identity_value(&normalized).ok_or_else(CryptoError::invalid_identity)?;
        let (offset_str, b64_payload) = value
            .split_once('V')
            .ok_or_else(CryptoError::invalid_identity)?;
        let key_offset = offset_str
            .parse::<u64>()
            .map_err(|_| CryptoError::invalid_identity())?;

        let mut obfuscated = Zeroizing::new(
            BASE64
                .decode(b64_payload)
                .map_err(|_| CryptoError::invalid_identity())?,
        );
        if obfuscated.len() < 20 {
            return Err(CryptoError::invalid_identity());
        }

        // SHA-1 of obfuscated[20..first_zero_or_end] XORed into obfuscated[0..20].
        let tail = &obfuscated[20..];
        let hash_len = tail.iter().position(|&b| b == 0).unwrap_or(tail.len());
        let hash = Sha1::digest(&obfuscated[20..20 + hash_len]);
        for i in 0..20 {
            obfuscated[i] ^= hash[i];
        }

        let xor_len = obfuscated.len().min(100);
        for i in 0..xor_len {
            obfuscated[i] ^= OBFUSCATION_KEY[i];
        }

        let inner_b64 =
            std::str::from_utf8(&obfuscated).map_err(|_| CryptoError::invalid_identity())?;
        let asn_bytes = Zeroizing::new(
            BASE64
                .decode(inner_b64)
                .map_err(|_| CryptoError::invalid_identity())?,
        );
        let decoded =
            decode_ts3_key_der(&asn_bytes).map_err(|_| CryptoError::invalid_identity())?;
        let d = Zeroizing::new(decoded.d.ok_or_else(CryptoError::invalid_identity)?);
        let identity =
            Self::from_scalar_bytes(&d, key_offset).map_err(|_| CryptoError::invalid_identity())?;

        // Verify explicit public key coordinates match derived public key when present.
        if let (Some(x), Some(y)) = (decoded.x, decoded.y) {
            let (derived_x, derived_y) = identity.public_xy();
            if x != derived_x || y != derived_y {
                return Err(CryptoError::invalid_identity());
            }
        }
        Ok(identity)
    }

    /// Exports this identity in canonical TeamSpeak 3 INI format (`[Identity]\r\nidentity="..."\r\n`).
    pub fn export_ini(&self) -> String {
        let (x, y) = self.public_xy();
        let mut d = Zeroizing::new([0u8; 32]);
        d.copy_from_slice(self.secret_key.to_bytes().as_slice());

        let asn = Zeroizing::new(encode_ts3_private_key_der(&x, &y, &d));
        let mut data = Zeroizing::new(BASE64.encode(&*asn).into_bytes());

        let xor_len = data.len().min(100);
        for i in 0..xor_len {
            data[i] ^= OBFUSCATION_KEY[i];
        }

        let tail = &data[20..];
        let hash_len = tail.iter().position(|&b| b == 0).unwrap_or(tail.len());
        let hash = Sha1::digest(&data[20..20 + hash_len]);
        for i in 0..20 {
            data[i] ^= hash[i];
        }

        let encoded = BASE64.encode(&*data);
        format!(
            "[Identity]\r\nidentity=\"{}V{}\"\r\n",
            self.key_offset, encoded
        )
    }

    pub fn key_offset(&self) -> u64 {
        self.key_offset
    }

    pub fn set_key_offset(&mut self, offset: u64) {
        self.key_offset = offset;
    }

    pub fn secret_key(&self) -> &SecretKey {
        &self.secret_key
    }

    pub fn public_key(&self) -> &PublicKey {
        &self.public_key
    }

    pub fn public_xy(&self) -> ([u8; 32], [u8; 32]) {
        let point = self.public_key.to_sec1_point(false);
        let mut x = [0u8; 32];
        let mut y = [0u8; 32];
        x.copy_from_slice(point.x().expect("uncompressed point has x"));
        y.copy_from_slice(point.y().expect("uncompressed point has y"));
        (x, y)
    }

    pub fn public_key_der(&self) -> Vec<u8> {
        let (x, y) = self.public_xy();
        encode_ts3_public_key_der(&x, &y)
    }

    pub fn public_key_base64(&self) -> String {
        BASE64.encode(self.public_key_der())
    }

    /// TeamSpeak UID = `Base64(SHA-1(UTF-8(public_key_base64)))`.
    pub fn uid(&self) -> String {
        let pub_b64 = self.public_key_base64();
        BASE64.encode(Sha1::digest(pub_b64.as_bytes()))
    }

    pub fn security_level(&self) -> u32 {
        let pub_b64 = self.public_key_base64();
        let mut hasher = Sha1::new();
        hasher.update(pub_b64.as_bytes());
        hasher.update(self.key_offset.to_string().as_bytes());
        let digest = hasher.finalize();
        leading_zero_bits_little_endian(&digest)
    }

    pub fn summary(&self) -> IdentitySummary {
        IdentitySummary {
            uid: self.uid(),
            key_offset: self.key_offset,
            security_level: self.security_level(),
        }
    }

    /// Signs `message` with ECDSA-SHA256 using ASN.1 DER signature encoding.
    pub fn sign_ecdsa_der(&self, message: &[u8]) -> Vec<u8> {
        let signing_key = SigningKey::from(&self.secret_key);
        let sig: DerSignature = signing_key.sign(message);
        sig.as_bytes().to_vec()
    }
}

/// Validates and inspects an identity INI string without modifying it.
pub fn inspect_identity(material: &str) -> Result<IdentitySummary, CryptoError> {
    let identity = LocalIdentity::from_ini(material)?;
    Ok(identity.summary())
}

/// Decodes a TeamSpeak custom DER public key into a validated P-256 `PublicKey`.
pub fn decode_ts3_public_key(der: &[u8]) -> Result<PublicKey, CryptoError> {
    let decoded = decode_ts3_key_der(der)?;
    let x = decoded
        .x
        .ok_or(CryptoError::InvalidKey("missing public key x coordinate"))?;
    let y = decoded
        .y
        .ok_or(CryptoError::InvalidKey("missing public key y coordinate"))?;
    let encoded = Sec1Point::from_affine_coordinates((&x).into(), (&y).into(), false);
    Option::from(PublicKey::from_sec1_point(&encoded))
        .ok_or(CryptoError::InvalidKey("point is not on NIST P-256 curve"))
}

/// Verifies a DER-encoded ECDSA-SHA256 signature against a TeamSpeak DER public key.
pub fn verify_ecdsa_der(
    public_key_der: &[u8],
    message: &[u8],
    signature_der: &[u8],
) -> Result<(), CryptoError> {
    let public_key = decode_ts3_public_key(public_key_der)?;
    let verifying_key = VerifyingKey::from(&public_key);
    let sig = DerSignature::from_bytes(signature_der).map_err(|_| CryptoError::InvalidSignature)?;
    verifying_key
        .verify(message, &sig)
        .map_err(|_| CryptoError::InvalidSignature)
}

/// Cancellable proof-of-work identity security level improver matching `Ts3IdentitySecurityImprover`.
pub fn improve_identity_security<FStop, FProg>(
    material: &str,
    target_level: u32,
    mut should_stop: FStop,
    mut on_progress: FProg,
) -> Result<ImprovedIdentity, CryptoError>
where
    FStop: FnMut() -> bool,
    FProg: FnMut(SecurityProgress),
{
    if !(MIN_TARGET_SECURITY_LEVEL..=MAX_TARGET_SECURITY_LEVEL).contains(&target_level) {
        return Err(CryptoError::InvalidSecurityLevel(target_level));
    }
    let mut identity = LocalIdentity::from_ini(material)?;
    let initial = identity.summary();
    if initial.security_level >= target_level {
        return Ok(ImprovedIdentity {
            material: material.to_string(),
            summary: initial,
            reached_target: true,
            hashes_checked: 0,
        });
    }

    let hashes_checked = improve_identity_in_place(
        &mut identity,
        target_level,
        &mut should_stop,
        &mut on_progress,
    );

    if identity.key_offset == initial.key_offset {
        return Ok(ImprovedIdentity {
            material: material.to_string(),
            summary: initial,
            reached_target: false,
            hashes_checked,
        });
    }

    let exported = identity.export_ini();
    let verified = inspect_identity(&exported)?;
    Ok(ImprovedIdentity {
        material: exported,
        reached_target: verified.security_level >= target_level,
        summary: verified,
        hashes_checked,
    })
}

fn improve_identity_in_place<FStop, FProg>(
    identity: &mut LocalIdentity,
    target_level: u32,
    mut should_stop: FStop,
    mut on_progress: FProg,
) -> u64
where
    FStop: FnMut() -> bool,
    FProg: FnMut(SecurityProgress),
{
    const CHECK_INTERVAL: u64 = 4_096;
    const PROGRESS_INTERVAL: u64 = 65_536;

    let mut pub_ascii = identity.public_key_base64().into_bytes();
    let prefix_len = pub_ascii.len();
    let mut buffer = vec![0u8; prefix_len + 20];
    buffer[..prefix_len].copy_from_slice(&pub_ascii);
    let mut scratch = [0u8; 20];

    let mut best_level = identity.security_level();
    let mut best_offset = identity.key_offset();
    let mut candidate = best_offset;
    let mut hashes_checked = 0u64;

    on_progress(SecurityProgress {
        current_level: best_level,
        target_level,
        best_offset,
        hashes_checked,
    });

    while best_level < target_level && candidate < u64::MAX {
        if (hashes_checked & (CHECK_INTERVAL - 1)) == 0 {
            if should_stop() {
                break;
            }
            if hashes_checked > 0 && (hashes_checked & (PROGRESS_INTERVAL - 1)) == 0 {
                on_progress(SecurityProgress {
                    current_level: best_level,
                    target_level,
                    best_offset,
                    hashes_checked,
                });
            }
        }
        candidate += 1;
        hashes_checked += 1;

        let total_len = write_decimal_offset(&mut buffer, prefix_len, &mut scratch, candidate);
        let digest = Sha1::digest(&buffer[..total_len]);
        let level = leading_zero_bits_little_endian(&digest);
        if level > best_level {
            best_level = level;
            best_offset = candidate;
            on_progress(SecurityProgress {
                current_level: best_level,
                target_level,
                best_offset,
                hashes_checked,
            });
        }
    }

    identity.set_key_offset(best_offset);
    pub_ascii.zeroize();
    buffer.zeroize();
    scratch.zeroize();
    hashes_checked
}

pub fn leading_zero_bits_little_endian(hash: &[u8]) -> u32 {
    let mut bits = 0u32;
    for &byte in hash {
        if byte == 0 {
            bits += 8;
        } else {
            bits += byte.trailing_zeros();
            break;
        }
    }
    bits
}

fn write_decimal_offset(
    dest: &mut [u8],
    prefix_len: usize,
    scratch: &mut [u8; 20],
    mut value: u64,
) -> usize {
    let mut count = 0usize;
    loop {
        scratch[count] = b'0' + (value % 10) as u8;
        count += 1;
        value /= 10;
        if value == 0 {
            break;
        }
    }
    for i in 0..count {
        dest[prefix_len + i] = scratch[count - 1 - i];
    }
    prefix_len + count
}

/// Exact port of `DesktopIdentityIni.normalize` validating and normalizing desktop INI exports.
pub fn normalize_desktop_ini(bytes: &[u8]) -> Result<String, CryptoError> {
    if bytes.is_empty() {
        return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
    }
    if bytes.len() > MAX_IDENTITY_MATERIAL_BYTES {
        return Err(CryptoError::desktop_ini(DesktopIniError::TooLarge));
    }
    if bytes.starts_with(BACKUP_MAGIC) {
        return Err(CryptoError::desktop_ini(
            DesktopIniError::BackupFileSelected,
        ));
    }
    if has_utf16_bom(bytes) || bytes.contains(&0) {
        return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
    }

    let start_offset = if bytes.starts_with(UTF8_BOM) {
        UTF8_BOM.len()
    } else {
        0
    };
    if bytes[start_offset..]
        .windows(UTF8_BOM.len())
        .any(|w| w == UTF8_BOM)
    {
        return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
    }

    let mut in_identity_section = false;
    let mut canonical_payload: Option<String> = None;
    let mut cursor = start_offset;

    while cursor < bytes.len() {
        let mut line_end = cursor;
        while line_end < bytes.len() && bytes[line_end] != b'\n' {
            if bytes[line_end] == b'\r' {
                if line_end + 1 >= bytes.len() || bytes[line_end + 1] != b'\n' {
                    return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
                }
                break;
            }
            line_end += 1;
        }
        let next_cursor = if line_end >= bytes.len() {
            bytes.len()
        } else if bytes[line_end] == b'\r' {
            line_end + 2
        } else {
            line_end + 1
        };

        let line = trim_horizontal(&bytes[cursor..line_end]);
        cursor = next_cursor;
        if line.is_empty() {
            continue;
        }

        if line[0] == b';' || line[0] == b'#' {
            reject_control_bytes(line)?;
            continue;
        }
        if line[0] == b'[' {
            let section = decode_strict_utf8(line)?;
            if section == "[Identity]" {
                if in_identity_section {
                    return Err(CryptoError::desktop_ini(
                        DesktopIniError::MultipleIdentities,
                    ));
                }
                in_identity_section = true;
                continue;
            }
            return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
        }
        if !in_identity_section {
            return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
        }

        let eq = line
            .iter()
            .position(|&b| b == b'=')
            .ok_or_else(|| CryptoError::desktop_ini(DesktopIniError::InvalidFormat))?;
        let key = decode_strict_utf8(trim_trailing_horizontal(&line[..eq]))?;
        let value_bytes = trim_leading_horizontal(&line[eq + 1..]);

        if key == "identity" {
            let field = decode_strict_utf8(value_bytes)?;
            let matched = match_identity_token(field)
                .ok_or_else(|| CryptoError::desktop_ini(DesktopIniError::InvalidFormat))?;
            if canonical_payload.is_some() {
                return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
            }
            canonical_payload = Some(format!("\"{matched}\""));
        } else if DISPLAY_KEYS.contains(&key) {
            reject_control_bytes(value_bytes)?;
        } else {
            return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
        }
    }

    let final_value = canonical_payload
        .ok_or_else(|| CryptoError::desktop_ini(DesktopIniError::MissingIdentity))?;
    Ok(format!("[Identity]\r\nidentity={final_value}\r\n"))
}

fn match_identity_token(field: &str) -> Option<&str> {
    let inner = if field.starts_with('"') && field.ends_with('"') && field.len() >= 2 {
        &field[1..field.len() - 1]
    } else {
        field
    };
    let (digits, rest) = inner.split_once('V')?;
    if digits.is_empty() || digits.len() > 19 || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    if rest.is_empty() {
        return None;
    }
    let trimmed = rest.trim_end_matches('=');
    let pad = rest.len() - trimmed.len();
    if pad > 2 || trimmed.is_empty() {
        return None;
    }
    if !trimmed
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || b == b'+' || b == b'/')
    {
        return None;
    }
    Some(inner)
}

fn extract_identity_value(normalized: &str) -> Option<&str> {
    for line in normalized.lines() {
        if let Some(rest) = line.strip_prefix("identity=") {
            return rest.strip_prefix('"').and_then(|s| s.strip_suffix('"'));
        }
    }
    None
}

fn decode_strict_utf8(bytes: &[u8]) -> Result<&str, CryptoError> {
    let text = std::str::from_utf8(bytes)
        .map_err(|_| CryptoError::desktop_ini(DesktopIniError::InvalidFormat))?;
    if text
        .chars()
        .any(|c| c == '\u{FEFF}' || (c.is_control() && c != '\t'))
    {
        return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
    }
    Ok(text)
}

fn reject_control_bytes(bytes: &[u8]) -> Result<(), CryptoError> {
    if bytes.iter().any(|&b| (b < 0x20 && b != b'\t') || b == 0x7F) {
        return Err(CryptoError::desktop_ini(DesktopIniError::InvalidFormat));
    }
    Ok(())
}

fn trim_leading_horizontal(bytes: &[u8]) -> &[u8] {
    let start = bytes
        .iter()
        .position(|&b| b != b' ' && b != b'\t')
        .unwrap_or(bytes.len());
    &bytes[start..]
}

fn trim_trailing_horizontal(bytes: &[u8]) -> &[u8] {
    let end = bytes
        .iter()
        .rposition(|&b| b != b' ' && b != b'\t')
        .map(|i| i + 1)
        .unwrap_or(0);
    &bytes[..end]
}

fn trim_horizontal(bytes: &[u8]) -> &[u8] {
    trim_trailing_horizontal(trim_leading_horizontal(bytes))
}

fn has_utf16_bom(bytes: &[u8]) -> bool {
    bytes.len() >= 2
        && ((bytes[0] == 0xFF && bytes[1] == 0xFE) || (bytes[0] == 0xFE && bytes[1] == 0xFF))
}
