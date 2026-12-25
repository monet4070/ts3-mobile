pub mod asn1;
pub mod error;
pub mod handshake;
pub mod identity;
pub mod license;
pub mod packet_cipher;
pub mod password;
pub mod quicklz;

pub use error::{CryptoError, DesktopIniError};
pub use handshake::{
    crypto_init2, crypto_init_legacy, ephemeral_ed25519_from_seed, generate_client_ek_proof,
    generate_ephemeral_ed25519, generate_shared_secret2, solve_rsa_puzzle, solve_rsa_puzzle_until,
    verify_server_proof,
};
pub use identity::{
    decode_ts3_public_key, improve_identity_security, inspect_identity,
    leading_zero_bits_little_endian, normalize_desktop_ini, verify_ecdsa_der, IdentitySummary,
    ImprovedIdentity, LocalIdentity, SecurityProgress, MAX_IDENTITY_MATERIAL_BYTES,
    MAX_TARGET_SECURITY_LEVEL, MIN_TARGET_SECURITY_LEVEL,
};
pub use license::{
    derive_license_chain_key, parse_license_chain, LicenseBlock, LicenseBlockType,
    LICENSE_ROOT_KEY, MAX_LICENSE_CHAIN_BLOCKS,
};
pub use packet_cipher::{PacketCipher, PacketRole, SecureChannelParameters, INIT_KEY, INIT_NONCE};
pub use password::hash_password;
pub use quicklz::decompress as quicklz_decompress;
