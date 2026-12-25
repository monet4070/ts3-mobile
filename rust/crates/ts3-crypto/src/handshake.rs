use curve25519_dalek::constants::ED25519_BASEPOINT_POINT;
use num_bigint::BigUint;
use p256::ecdh::diffie_hellman;
use rand::RngCore;
use sha1::{Digest as _, Sha1};
use sha2::Sha512;
use zeroize::{Zeroize, Zeroizing};

use crate::{
    error::CryptoError,
    identity::{decode_ts3_public_key, verify_ecdsa_der, LocalIdentity},
    license::{
        clamp_ed25519_scalar, decompress_edwards, derive_license_chain_key, parse_license_chain,
        scalar_mult_raw,
    },
    packet_cipher::SecureChannelParameters,
};

pub const MAX_RSA_CHALLENGE_LEVEL: u32 = 1_000_000;

/// Legacy (`initivexpand`) P-256 ECDH session key derivation (`alpha`: 10B, `beta`: 10B).
pub fn crypto_init_legacy(
    alpha: &[u8; 10],
    beta: &[u8],
    server_omega_der: &[u8],
    identity: &LocalIdentity,
) -> Result<SecureChannelParameters, CryptoError> {
    if beta.len() != 10 {
        return Err(CryptoError::InvalidKey("invalid beta length"));
    }
    let server_pub = decode_ts3_public_key(server_omega_der)?;
    let shared_secret = diffie_hellman(
        identity.secret_key().to_nonzero_scalar(),
        server_pub.as_affine(),
    );
    let mut shared_hash = Sha1::digest(shared_secret.raw_secret_bytes());

    let mut iv_struct = vec![0u8; 10 + beta.len()];
    for i in 0..10 {
        iv_struct[i] = shared_hash[i] ^ alpha[i];
    }
    for i in 0..beta.len() {
        iv_struct[10 + i] = shared_hash[10 + i] ^ beta[i];
    }
    shared_hash.zeroize();

    let mac_hash = Sha1::digest(&iv_struct);
    let mut fake_mac = [0u8; 8];
    fake_mac.copy_from_slice(&mac_hash[..8]);

    Ok(SecureChannelParameters {
        fake_mac,
        iv_struct,
    })
}

/// Generates a random ephemeral Ed25519 keypair `(public_32, clamped_private_32)` for `clientek`.
pub fn generate_ephemeral_ed25519() -> ([u8; 32], [u8; 32]) {
    let mut seed = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut seed);
    ephemeral_ed25519_from_seed(seed)
}

/// Deterministically clamps `seed` and derives the Ed25519 public key (matching `Ts3Crypt.generateKeypair`).
pub fn ephemeral_ed25519_from_seed(mut seed: [u8; 32]) -> ([u8; 32], [u8; 32]) {
    clamp_ed25519_scalar(&mut seed);
    let public = scalar_mult_raw(&seed, &ED25519_BASEPOINT_POINT)
        .compress()
        .to_bytes();
    (public, seed)
}

/// Computes the 64-byte shared secret for `initivexpand2` (matching `Ts3Crypt.generateSharedSecret2`).
pub fn generate_shared_secret2(
    server_ephemeral_pub: &[u8; 32],
    client_ephemeral_priv: &[u8; 32],
) -> Result<[u8; 64], CryptoError> {
    let mut scalar = Zeroizing::new(*client_ephemeral_priv);
    scalar[31] &= 0x7F;
    let point = decompress_edwards(server_ephemeral_pub)?;
    // `ge_frombytes_negate_vartime` + `ge_scalarmult_vartime` + `out[31] ^= 0x80` cancels both
    // negations: -(s * (-P)) == s * P.
    let mut product = Zeroizing::new(scalar_mult_raw(&scalar, &point).compress().to_bytes());
    let mut digest = Sha512::digest(*product);
    product.zeroize();
    let mut out = [0u8; 64];
    out.copy_from_slice(&digest);
    digest.zeroize();
    Ok(out)
}

/// Modern (`initivexpand2`) license-anchored Ed25519 session key derivation (`alpha`: 10B, `beta`: 54B).
pub fn crypto_init2(
    license_bytes: &[u8],
    alpha: &[u8; 10],
    beta: &[u8],
    client_ephemeral_priv: &[u8; 32],
) -> Result<SecureChannelParameters, CryptoError> {
    if beta.len() != 54 {
        return Err(CryptoError::InvalidKey("invalid beta length"));
    }
    let blocks = parse_license_chain(license_bytes)?;
    let server_key = derive_license_chain_key(&blocks)?;
    let shared = Zeroizing::new(generate_shared_secret2(&server_key, client_ephemeral_priv)?);

    let mut iv_struct = vec![0u8; 10 + beta.len()];
    for i in 0..10 {
        iv_struct[i] = shared[i] ^ alpha[i];
    }
    for i in 0..beta.len() {
        iv_struct[10 + i] = shared[10 + i] ^ beta[i];
    }

    let mac_hash = Sha1::digest(&iv_struct);
    let mut fake_mac = [0u8; 8];
    fake_mac.copy_from_slice(&mac_hash[..8]);

    Ok(SecureChannelParameters {
        fake_mac,
        iv_struct,
    })
}

/// Generates the ECDSA-SHA256 DER proof sent in `clientek` over `ek_pub(32) || beta(54)`.
pub fn generate_client_ek_proof(
    ek_pub: &[u8; 32],
    beta: &[u8],
    identity: &LocalIdentity,
) -> Result<Vec<u8>, CryptoError> {
    if beta.len() != 54 {
        return Err(CryptoError::InvalidKey("invalid beta length"));
    }
    let mut payload = [0u8; 86];
    payload[..32].copy_from_slice(ek_pub);
    payload[32..86].copy_from_slice(&beta[..54]);
    Ok(identity.sign_ecdsa_der(&payload))
}

/// Verifies the server's `proof` signature over the raw license chain `l` using `omega`.
pub fn verify_server_proof(
    server_omega_der: &[u8],
    license_bytes: &[u8],
    proof_der: &[u8],
) -> Result<(), CryptoError> {
    verify_ecdsa_der(server_omega_der, license_bytes, proof_der)
}

/// Solves the TeamSpeak `INIT1` step 3 RSA puzzle: `y = x^(2^level) mod n`, encoded as fixed
/// 64-byte unsigned big-endian (natively avoiding TS3j's patch-0002 sign-byte width bug).
pub fn solve_rsa_puzzle(x: &[u8; 64], n: &[u8; 64], level: u32) -> Result<[u8; 64], CryptoError> {
    solve_rsa_puzzle_until(x, n, level, || false)?.ok_or(CryptoError::InvalidChallengeLevel(level))
}

/// Cancellable variant of [`solve_rsa_puzzle`]. Periodically polls `should_stop`; returns
/// `Ok(None)` when cancelled before completion.
pub fn solve_rsa_puzzle_until<F>(
    x: &[u8; 64],
    n: &[u8; 64],
    level: u32,
    mut should_stop: F,
) -> Result<Option<[u8; 64]>, CryptoError>
where
    F: FnMut() -> bool,
{
    const CANCEL_CHECK_MASK: u32 = 0xFF;

    if level > MAX_RSA_CHALLENGE_LEVEL {
        return Err(CryptoError::InvalidChallengeLevel(level));
    }
    let modulus = BigUint::from_bytes_be(n);
    if modulus == BigUint::ZERO {
        return Err(CryptoError::InvalidKey("RSA challenge modulus is zero"));
    }
    let mut acc = BigUint::from_bytes_be(x) % &modulus;
    for step in 0..level {
        if (step & CANCEL_CHECK_MASK) == 0 && should_stop() {
            return Ok(None);
        }
        acc = (&acc * &acc) % &modulus;
    }
    let bytes = acc.to_bytes_be();
    if bytes.len() > 64 {
        return Err(CryptoError::InvalidKey(
            "RSA puzzle result exceeds 64 bytes",
        ));
    }
    let mut out = [0u8; 64];
    out[64 - bytes.len()..].copy_from_slice(&bytes);
    Ok(Some(out))
}
