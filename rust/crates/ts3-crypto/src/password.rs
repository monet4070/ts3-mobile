use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use sha1::{Digest, Sha1};

/// TeamSpeak 3 password hash: `Base64(SHA-1(UTF-8(password)))`.
pub fn hash_password(plain: &str) -> String {
    let digest = Sha1::digest(plain.as_bytes());
    BASE64.encode(digest)
}
