use ts3_crypto::{
    asn1::{decode_ts3_key_der, encode_ts3_public_key_der},
    derive_license_chain_key, ephemeral_ed25519_from_seed, parse_license_chain, quicklz_decompress,
    solve_rsa_puzzle_until, CryptoError, LicenseBlock, LicenseBlockType, MAX_LICENSE_CHAIN_BLOCKS,
};

#[test]
fn quicklz_rejects_matchlen_below_three_and_unpopulated_hash_in_level1() {
    // flags = 0x05 => level 1, short 3-byte header, compressed
    let mut src = vec![0x05u8, 24, 16];
    src.extend_from_slice(&0x8000_0010u32.to_le_bytes());
    src.extend_from_slice(b"ABCD");
    src.extend_from_slice(&[0x00, 0x00, 0x01]);
    src.extend_from_slice(b"0123456789X");

    assert!(matches!(
        quicklz_decompress(&src, 64),
        Err(CryptoError::QuickLz(_))
    ));
}

#[test]
fn quicklz_rejects_match_command_past_tail_boundary() {
    // size_decompressed = 12 => last_matchstart = 1.
    // 2 literals advance dst_pos to 2 (> last_matchstart), then bit 2 is a match bit.
    let mut src = vec![0x05u8, 22, 12];
    src.extend_from_slice(&0x8000_0004u32.to_le_bytes());
    src.extend_from_slice(b"AB");
    src.extend_from_slice(&[0x01, 0x00]);
    src.extend_from_slice(b"1234567890");

    assert!(matches!(
        quicklz_decompress(&src, 64),
        Err(CryptoError::QuickLz(_))
    ));
}

#[test]
fn license_chain_enforces_maximum_depth_cap() {
    let (pub_key, _) = ephemeral_ed25519_from_seed([0x42; 32]);
    let count = MAX_LICENSE_CHAIN_BLOCKS + 1;
    let mut chain = Vec::with_capacity(1 + count * 42);
    chain.push(1u8);
    for _ in 0..count {
        chain.push(0u8);
        chain.extend_from_slice(&pub_key);
        chain.push(32u8);
        chain.extend_from_slice(&0u32.to_be_bytes());
        chain.extend_from_slice(&1u32.to_be_bytes());
    }

    assert!(matches!(
        parse_license_chain(&chain),
        Err(CryptoError::InvalidLicense(_))
    ));

    let synthetic_blocks = vec![
        LicenseBlock {
            public_key: pub_key,
            block_type: LicenseBlockType::Ephemeral,
            start: 0,
            end: 1,
            hash: [0u8; 32],
        };
        count
    ];
    assert!(matches!(
        derive_license_chain_key(&synthetic_blocks),
        Err(CryptoError::InvalidLicense(_))
    ));
}

#[test]
fn rsa_puzzle_respects_cancellation_callback() {
    let mut x = [0xAAu8; 64];
    x[0] = 0x11;
    let mut n = [0xFFu8; 64];
    n[0] = 0x81;
    n[63] = 0xFD;

    let res = solve_rsa_puzzle_until(&x, &n, 1_000_000, || true).unwrap();
    assert_eq!(res, None);
}

#[test]
fn der_decoder_rejects_wrong_key_size_and_trailing_sequence_bytes() {
    let valid = encode_ts3_public_key_der(&[1u8; 32], &[2u8; 32]);
    assert!(decode_ts3_key_der(&valid).is_ok());

    // Mutate INTEGER(32) at offset 8 -> INTEGER(64).
    let mut bad_size = valid.clone();
    assert_eq!(bad_size[8], 32);
    bad_size[8] = 64;
    assert!(matches!(
        decode_ts3_key_der(&bad_size),
        Err(CryptoError::InvalidDer(_))
    ));

    // Append an extra byte inside the outer SEQUENCE and bump SEQUENCE length by 1.
    let mut with_trailing = valid;
    with_trailing[1] += 1;
    with_trailing.push(0x00);
    assert!(matches!(
        decode_ts3_key_der(&with_trailing),
        Err(CryptoError::InvalidDer(_))
    ));
}
