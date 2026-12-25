use aes::Aes128;
use eax::{
    aead::{consts::U8, AeadInPlace, KeyInit},
    Eax,
};
use sha2::{Digest, Sha256};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::error::CryptoError;

type Aes128Eax8 = Eax<Aes128, U8>;

/// Static pre-handshake key (`c:\windows\syste`).
pub const INIT_KEY: [u8; 16] = *b"c:\\windows\\syste";
/// Static pre-handshake nonce (`m\firewall32.cpl`).
pub const INIT_NONCE: [u8; 16] = *b"m\\firewall32.cpl";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PacketRole {
    Server,
    Client,
}

impl PacketRole {
    fn key_derivation_tag(self) -> u8 {
        match self {
            Self::Server => b'0',
            Self::Client => b'1',
        }
    }
}

#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct SecureChannelParameters {
    pub fake_mac: [u8; 8],
    pub iv_struct: Vec<u8>,
}

impl std::fmt::Debug for SecureChannelParameters {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("SecureChannelParameters")
            .field("iv_len", &self.iv_struct.len())
            .finish()
    }
}

/// Encrypts and decrypts TeamSpeak 3 UDP packets using AES-128-EAX with a 64-bit MAC.
#[derive(Clone)]
pub enum PacketCipher {
    Init,
    Session(SecureChannelParameters),
}

impl PacketCipher {
    pub fn init() -> Self {
        Self::Init
    }

    pub fn session(params: SecureChannelParameters) -> Self {
        Self::Session(params)
    }

    pub fn fake_mac(&self) -> [u8; 8] {
        match self {
            Self::Init => [0u8; 8],
            Self::Session(params) => params.fake_mac,
        }
    }

    /// Derives the 16-byte AES key and 16-byte EAX nonce for a specific packet header.
    pub fn compute_key_nonce(
        &self,
        role: PacketRole,
        packet_type: u8,
        packet_id: u16,
        generation: u32,
    ) -> ([u8; 16], [u8; 16]) {
        match self {
            Self::Init => (INIT_KEY, INIT_NONCE),
            Self::Session(params) => {
                let mut input = Zeroizing::new(Vec::with_capacity(6 + params.iv_struct.len()));
                input.push(role.key_derivation_tag());
                input.push(packet_type);
                input.extend_from_slice(&generation.to_be_bytes());
                input.extend_from_slice(&params.iv_struct);

                let mut hash = Sha256::digest(&*input);
                let mut key = [0u8; 16];
                let mut nonce = [0u8; 16];
                key.copy_from_slice(&hash[0..16]);
                nonce.copy_from_slice(&hash[16..32]);
                hash.zeroize();

                key[0] ^= (packet_id >> 8) as u8;
                key[1] ^= (packet_id & 0xFF) as u8;
                (key, nonce)
            }
        }
    }

    /// Encrypts `plaintext` with AAD `header_aad` (the header bytes after the 8-byte MAC).
    /// Returns `(mac_8_bytes, ciphertext)`.
    pub fn encrypt(
        &self,
        role: PacketRole,
        packet_type: u8,
        packet_id: u16,
        generation: u32,
        header_aad: &[u8],
        plaintext: &[u8],
    ) -> Result<([u8; 8], Vec<u8>), CryptoError> {
        let (mut key, mut nonce) = self.compute_key_nonce(role, packet_type, packet_id, generation);
        let cipher = Aes128Eax8::new_from_slice(&key)
            .map_err(|_| CryptoError::InvalidKey("invalid AES-128 key length"))?;

        let mut buffer = plaintext.to_vec();
        let tag = cipher
            .encrypt_in_place_detached((&nonce).into(), header_aad, &mut buffer)
            .map_err(|_| CryptoError::AuthenticationFailed);
        key.zeroize();
        nonce.zeroize();
        let tag = tag?;

        let mut mac = [0u8; 8];
        mac.copy_from_slice(tag.as_slice());
        Ok((mac, buffer))
    }

    /// Authenticates and decrypts `ciphertext` using `mac` and `header_aad`.
    #[allow(clippy::too_many_arguments)]
    pub fn decrypt(
        &self,
        role: PacketRole,
        packet_type: u8,
        packet_id: u16,
        generation: u32,
        mac: &[u8; 8],
        header_aad: &[u8],
        ciphertext: &[u8],
    ) -> Result<Vec<u8>, CryptoError> {
        let (mut key, mut nonce) = self.compute_key_nonce(role, packet_type, packet_id, generation);
        let cipher = Aes128Eax8::new_from_slice(&key)
            .map_err(|_| CryptoError::InvalidKey("invalid AES-128 key length"))?;

        let mut buffer = ciphertext.to_vec();
        let res = cipher
            .decrypt_in_place_detached((&nonce).into(), header_aad, &mut buffer, mac.into())
            .map_err(|_| CryptoError::AuthenticationFailed);
        key.zeroize();
        nonce.zeroize();
        res?;
        Ok(buffer)
    }
}
