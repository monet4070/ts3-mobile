use ts3_crypto::{
    crypto_init2, crypto_init_legacy, generate_client_ek_proof, CryptoError, LocalIdentity,
};

#[test]
fn legacy_rejects_incompatible_length_without_panicking() {
    let local = LocalIdentity::generate(0).unwrap();
    let other = LocalIdentity::generate(0).unwrap();
    let result = crypto_init_legacy(&[0u8; 10], &[0u8; 54], &other.public_key_der(), &local);
    assert!(matches!(result, Err(CryptoError::InvalidKey(_))));
}

#[test]
fn modern_parameters_reject_nonstandard_beta_lengths() {
    let identity = LocalIdentity::generate(0).unwrap();
    for length in [0, 10, 53, 55] {
        let beta = vec![0; length];
        assert!(matches!(
            crypto_init2(&[], &[0; 10], &beta, &[0; 32]),
            Err(CryptoError::InvalidKey(_))
        ));
        assert!(matches!(
            generate_client_ek_proof(&[0; 32], &beta, &identity),
            Err(CryptoError::InvalidKey(_))
        ));
    }
}

#[test]
fn decoded_identity_debug_omits_key_bytes() {
    let decoded = ts3_crypto::asn1::DecodedTs3Key {
        x: Some([111; 32]),
        y: Some([112; 32]),
        d: Some([113; 32]),
    };
    let debug = format!("{decoded:?}");
    for value in ["111", "112", "113"] {
        assert!(!debug.contains(value));
    }
}
