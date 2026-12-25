use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use ts3_crypto::{
    crypto_init2, crypto_init_legacy, derive_license_chain_key, ephemeral_ed25519_from_seed,
    generate_client_ek_proof, generate_shared_secret2, hash_password, improve_identity_security,
    inspect_identity, normalize_desktop_ini, parse_license_chain, quicklz_decompress,
    solve_rsa_puzzle, verify_ecdsa_der, CryptoError, DesktopIniError, LocalIdentity, PacketCipher,
    PacketRole, SecureChannelParameters,
};

fn decode_hex(hex: &str) -> Vec<u8> {
    assert_eq!(hex.len() % 2, 0);
    (0..hex.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap())
        .collect()
}

fn decode_hex_32(hex: &str) -> [u8; 32] {
    decode_hex(hex).try_into().unwrap()
}

fn decode_hex_8(hex: &str) -> [u8; 8] {
    decode_hex(hex).try_into().unwrap()
}

// Synthetic deterministic vectors generated directly from bundled com.github.monet4070:ts3j.
const IDENTITY_INI_B64: &str = "W0lkZW50aXR5XQ0KaWRlbnRpdHk9IjQyVlE4U3c2NFZyUURON01qeWdYVVdjS2NsMjZwVkdDbUlHYUhVRlNCWURUMlVSVG1SOFczdGpEZzlsSnk1YUJ3QkJOMkpGUTNSZVJDNEtkSDBHVVJjQUFnSnlZa0JWSkh4eVVBVi9YVFlLQ2lSTFh4aGxKZ1JuQzFnTEhoZ2FFd3AvS1ZnT0JXUkxkME5KUWtWcFRUQlNWbHB1WlVsdFVVTnhkVGg2WkRkMk9GSkphazVGVmxkYU0ybEthMEZ4Y25aTk0yVTNMdz09Ig0K";
const IDENTITY_UID: &str = "TtRy1MiIkR5fuTdo/FGSvy0+Yrw=";
const IDENTITY_PUB_B64: &str = "MEsDAgcAAgEgAiBD7DCRslS6QAdyu2zPtyPKhITllWAKoc5pTWtqDlwHoAIgc/002CRpaAEB1aN9WkkAzo/PB1Tioo+/+p9OLh86dKw=";
const IDENTITY_PUB_DER_HEX: &str = "304b03020700020120022043ec3091b254ba400772bb6ccfb723ca8484e595600aa1ce694d6b6a0e5c07a0022073fd34d82469680101d5a37d5a4900ce8fcf0754e2a28fbffa9f4e2e1f3a74ac";
const LEGACY_OMEGA_HEX: &str = "304d03020700020120022100bd629835defd5cb0f5470b7c8e34147b2baa6f2fdb61ce578f271c921b9f48f70221008a611ccc4a762e8cb5bf40b9de8a8d76f80d45a6b9b71b757e6034c2abe59b23";
const LEGACY_FAKE_MAC_HEX: &str = "d14cea531293a102";
const LEGACY_IV_HEX: &str = "e069b0ccc8eafafc6a0f5c57393c897913a79556";
const ED_PUB_HEX: &str = "ea0265be73bf045038f5fc0500086e648e3b2382f9a82690cf8fb214c9c958e5";
const ED_PRIV_HEX: &str = "0008090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20212223242566";
const ED_SRV_PUB_HEX: &str = "2262b57b34b2287efe9c628719882d8646a39ce72a9375af721cabcbc2f40cbb";
const ED_SHARED2_HEX: &str = "d4633f053501b19df424fa0f1cee5c1728137b3f28e6cbecf33b52d0a0ecbd1a8d2dcc4dae7bae62be4f7c346851c3188a71c24f60aafc0425a9008d8bf6ee9f";
const LIC_BYTES_HEX: &str = "01002262b57b34b2287efe9c628719882d8646a39ce72a9375af721cabcbc2f40cbb02000003e8000007d000010203047465616d737065616b2e636f6d0000ea0265be73bf045038f5fc0500086e648e3b2382f9a82690cf8fb214c9c958e50800000bb800000fa0010203414243027a7b002262b57b34b2287efe9c628719882d8646a39ce72a9375af721cabcbc2f40cbb200000138800001770";
const LIC_DERIVED_HEX: &str = "768967676333ff9dadbcf022045ca31a85f94311441d2e3275b3d85d0847a729";
const MODERN_FAKE_MAC_HEX: &str = "36cf75695f2084ef";
const MODERN_IV_HEX: &str = "7e50026a99a449bf6e256bcedb1861750ed5c76d9793cde3fc570ed09a3b223dbbdf5771c32efc7ca5a65453657b823fc60662884750bc77588a5b1f51421030";
const EK_PROOF_HEX: &str = "3046022100a2eb7114f76e5865f0e9a9570f1b4bb68a5b5705e62096c49d8de0f1b9d06b1c022100e981dce0a2382a2a1b172d6f36110d9f4d8ae595aac787893fce3da7fcf46a2d";
const INIT_ENC_HEX: &str = "f0a284a01f04521400000000229d748b45aa7befb99efead0819b4d70cb9";
const SESS_ENC_HEX: &str = "a1ae2c251424d5e61234024668288223b78a3c4d1f2dff8ef441be71";
const QLZ_PLAIN_HEX: &str = "6e6f746966796368616e6e656c6c697374206369643d31207069643d30206368616e6e656c5f6f726465723d30206368616e6e656c5f6e616d653d44656661756c745c734368616e6e656c207c206369643d32207069643d30206368616e6e656c5f6f726465723d31206368616e6e656c5f6e616d653d44656661756c745c734368616e6e656c5c7332207c206369643d33207069643d30206368616e6e656c5f6f726465723d32206368616e6e656c5f6e616d653d44656661756c745c734368616e6e656c5c7333";
const QLZ_L1_HEX: &str = "476d000000c9000000000000926e6f746966796368616e6e656c6c697374206369643d312070f17b302055e75f6f200020b5726465723d28606e616d653d44656661756c745c7343e478207c635b32706b1531675a807b155c54000080733275e233706b1532605a1d6c5c7333";
const QLZ_L3_HEX: &str = "4f69000000c9000000000000926e6f746966796368616e6e656c6c697374206369643d31207018302012065f6f1000908a7264657222046e616d653d44656661756c745c73438e05207c0a0f324f1e0031731e005c733215000080d20f33cf1f0032ef1f006c5c7333";

#[test]
fn identity_ini_matches_ts3j_byte_for_byte() {
    let ts3j_ini = String::from_utf8(BASE64.decode(IDENTITY_INI_B64).unwrap()).unwrap();
    let parsed = LocalIdentity::from_ini(&ts3j_ini).unwrap();

    assert_eq!(parsed.uid(), IDENTITY_UID);
    assert_eq!(parsed.key_offset(), 42);
    assert_eq!(parsed.security_level(), 2);
    assert_eq!(parsed.public_key_base64(), IDENTITY_PUB_B64);
    assert_eq!(parsed.public_key_der(), decode_hex(IDENTITY_PUB_DER_HEX));

    // Re-exporting from Rust must produce the exact same INI string as TS3j.
    assert_eq!(parsed.export_ini(), ts3j_ini);

    // Loading from raw scalar matches identically.
    let scalar = decode_hex_32("11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff");
    let from_scalar = LocalIdentity::from_scalar_bytes(&scalar, 42).unwrap();
    assert_eq!(from_scalar.export_ini(), ts3j_ini);
}

#[test]
fn password_hash_matches_ts3j() {
    assert_eq!(
        hash_password("s3cr3t-P@ss!中文"),
        "hDYlAP+ZyheX4XZ3YANsgoYZuos="
    );
}

#[test]
fn legacy_ecdh_crypto_init_matches_ts3j() {
    let ts3j_ini = String::from_utf8(BASE64.decode(IDENTITY_INI_B64).unwrap()).unwrap();
    let id = LocalIdentity::from_ini(&ts3j_ini).unwrap();
    let alpha = [1u8, 2, 3, 4, 5, 6, 7, 8, 9, 10];
    let beta = [11u8, 12, 13, 14, 15, 16, 17, 18, 19, 20];
    let omega = decode_hex(LEGACY_OMEGA_HEX);

    let params = crypto_init_legacy(&alpha, &beta, &omega, &id).unwrap();
    assert_eq!(params.fake_mac, decode_hex_8(LEGACY_FAKE_MAC_HEX));
    assert_eq!(params.iv_struct, decode_hex(LEGACY_IV_HEX));
}

#[test]
fn ed25519_ephemeral_and_license_chain_crypto_init2_match_ts3j() {
    let mut seed = [0u8; 32];
    for (i, b) in seed.iter_mut().enumerate() {
        *b = (i + 7) as u8;
    }
    let (ed_pub, ed_priv) = ephemeral_ed25519_from_seed(seed);
    assert_eq!(ed_pub, decode_hex_32(ED_PUB_HEX));
    assert_eq!(ed_priv, decode_hex_32(ED_PRIV_HEX));

    let srv_pub = decode_hex_32(ED_SRV_PUB_HEX);
    let shared2 = generate_shared_secret2(&srv_pub, &ed_priv).unwrap();
    assert_eq!(shared2.as_slice(), decode_hex(ED_SHARED2_HEX).as_slice());

    let lic_bytes = decode_hex(LIC_BYTES_HEX);
    let blocks = parse_license_chain(&lic_bytes).unwrap();
    assert_eq!(blocks.len(), 3);
    let derived = derive_license_chain_key(&blocks).unwrap();
    assert_eq!(derived, decode_hex_32(LIC_DERIVED_HEX));

    let alpha = [1u8, 2, 3, 4, 5, 6, 7, 8, 9, 10];
    let mut beta54 = [0u8; 54];
    for (i, b) in beta54.iter_mut().enumerate() {
        *b = (i * 3 + 1) as u8;
    }
    let params = crypto_init2(&lic_bytes, &alpha, &beta54, &ed_priv).unwrap();
    assert_eq!(params.fake_mac, decode_hex_8(MODERN_FAKE_MAC_HEX));
    assert_eq!(params.iv_struct, decode_hex(MODERN_IV_HEX));
}

#[test]
fn ecdsa_ek_proof_interoperates_with_ts3j() {
    let ts3j_ini = String::from_utf8(BASE64.decode(IDENTITY_INI_B64).unwrap()).unwrap();
    let id = LocalIdentity::from_ini(&ts3j_ini).unwrap();
    let ek_pub = decode_hex_32(ED_PUB_HEX);
    let mut beta54 = [0u8; 54];
    for (i, b) in beta54.iter_mut().enumerate() {
        *b = (i * 3 + 1) as u8;
    }

    // Verify signature produced by TS3j.
    let mut payload = [0u8; 86];
    payload[..32].copy_from_slice(&ek_pub);
    payload[32..86].copy_from_slice(&beta54);
    verify_ecdsa_der(&id.public_key_der(), &payload, &decode_hex(EK_PROOF_HEX)).unwrap();

    // Generate signature in Rust and verify it.
    let rust_sig = generate_client_ek_proof(&ek_pub, &beta54, &id).unwrap();
    verify_ecdsa_der(&id.public_key_der(), &payload, &rust_sig).unwrap();
}

#[test]
fn packet_cipher_init_and_session_match_ts3j_wire_bytes() {
    // 1. InitPacketTransformation (client header = 13 bytes: 8B MAC + 5B AAD)
    let init_wire = decode_hex(INIT_ENC_HEX);
    let init_mac: [u8; 8] = init_wire[0..8].try_into().unwrap();
    let init_aad = &init_wire[8..13];
    let init_ct = &init_wire[13..];
    let init_cipher = PacketCipher::init();

    let plain = init_cipher
        .decrypt(PacketRole::Client, 2, 0, 0, &init_mac, init_aad, init_ct)
        .unwrap();
    assert_eq!(
        String::from_utf8(plain.clone()).unwrap(),
        "clientinitiv ot=1"
    );

    let (re_mac, re_ct) = init_cipher
        .encrypt(PacketRole::Client, 2, 0, 0, init_aad, &plain)
        .unwrap();
    assert_eq!(re_mac, init_mac);
    assert_eq!(re_ct, init_ct);

    // 2. Session PacketTransformation (server header = 11 bytes: 8B MAC + 3B AAD)
    let sess_wire = decode_hex(SESS_ENC_HEX);
    let sess_mac: [u8; 8] = sess_wire[0..8].try_into().unwrap();
    let sess_aad = &sess_wire[8..11];
    let sess_ct = &sess_wire[11..];

    let sess_cipher = PacketCipher::session(SecureChannelParameters {
        fake_mac: decode_hex_8(MODERN_FAKE_MAC_HEX),
        iv_struct: decode_hex(MODERN_IV_HEX),
    });

    let sess_plain = sess_cipher
        .decrypt(
            PacketRole::Server,
            2,
            0x1234,
            7,
            &sess_mac,
            sess_aad,
            sess_ct,
        )
        .unwrap();
    assert_eq!(
        String::from_utf8(sess_plain.clone()).unwrap(),
        "error id=0 msg=ok"
    );

    let (re_mac2, re_ct2) = sess_cipher
        .encrypt(PacketRole::Server, 2, 0x1234, 7, sess_aad, &sess_plain)
        .unwrap();
    assert_eq!(re_mac2, sess_mac);
    assert_eq!(re_ct2, sess_ct);
}

#[test]
fn quicklz_decompresses_ts3j_level1_and_level3() {
    let expected = decode_hex(QLZ_PLAIN_HEX);
    let l1 = decode_hex(QLZ_L1_HEX);
    let l3 = decode_hex(QLZ_L3_HEX);

    assert_eq!(quicklz_decompress(&l1, 4096).unwrap(), expected);
    assert_eq!(quicklz_decompress(&l3, 4096).unwrap(), expected);
    // Rejects oversized decompression limit cleanly.
    assert!(quicklz_decompress(&l1, 16).is_err());
}

#[test]
fn rsa_puzzle_handles_fixed_64_byte_width_and_high_bit() {
    // 2^(2^3) mod 257 = 2^8 mod 257 = 256 (0x0100)
    let mut x = [0u8; 64];
    x[63] = 2;
    let mut n = [0u8; 64];
    n[62] = 0x01;
    n[63] = 0x01;
    let y = solve_rsa_puzzle(&x, &n, 3).unwrap();
    let mut expected = [0u8; 64];
    expected[62] = 0x01;
    expected[63] = 0x00;
    assert_eq!(y, expected);

    // High-bit set 64-byte result (the case that triggered TS3j patch 0002).
    let mut big_x = [0u8; 64];
    big_x[0] = 0x80;
    let mut big_n = [0xFFu8; 64];
    big_n[63] = 0xFD;
    let y0 = solve_rsa_puzzle(&big_x, &big_n, 0).unwrap();
    assert_eq!(y0, big_x);
}

#[test]
fn identity_security_improver_and_desktop_ini_validation() {
    let id = LocalIdentity::generate(8).unwrap();
    assert!(id.security_level() >= 8);
    let ini = id.export_ini();
    let summary = inspect_identity(&ini).unwrap();
    assert_eq!(summary.uid, id.uid());

    let improved = improve_identity_security(&ini, 10, || false, |_| {}).unwrap();
    assert!(improved.reached_target);
    assert!(improved.summary.security_level >= 10);
    assert_eq!(improved.summary.uid, id.uid());

    // Desktop INI normalization rejects backup files & multiple sections.
    assert!(matches!(
        normalize_desktop_ini(b"TS3M-ID-BACKUP\0\0payload"),
        Err(CryptoError::InvalidIdentity {
            desktop_error: Some(DesktopIniError::BackupFileSelected)
        })
    ));
    assert!(matches!(
        normalize_desktop_ini(b"[Identity]\r\nidentity=\"0Vabc\"\r\n[Identity]\r\n"),
        Err(CryptoError::InvalidIdentity {
            desktop_error: Some(DesktopIniError::MultipleIdentities)
        })
    ));
}
