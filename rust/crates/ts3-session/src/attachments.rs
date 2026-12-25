use std::fmt;

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};

use crate::{
    files::{is_channel_file_name, is_channel_file_path},
    models::MAX_TEXT_INPUT_BYTES,
};

/// Validated TeamSpeak virtual server unique identifier (20-byte SHA-1 or 32-byte SHA-256 Base64).
#[derive(Clone, PartialEq, Eq, Hash)]
pub struct VirtualServerUid(String);

impl fmt::Debug for VirtualServerUid {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("VirtualServerUid(<redacted>)")
    }
}

impl VirtualServerUid {
    pub fn parse(value: &str) -> Option<Self> {
        if value.len() != 28 && value.len() != 44 {
            return None;
        }
        let bytes = BASE64.decode(value).ok()?;
        if (bytes.len() != 20 && bytes.len() != 32) || BASE64.encode(&bytes) != value {
            return None;
        }
        Some(Self(value.to_string()))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

/// Parsed `ts3file://` channel file reference matching Android's `ChannelAttachment`.
#[derive(Clone, PartialEq, Eq)]
pub struct ChannelAttachment {
    pub server_uid: VirtualServerUid,
    pub channel_id: i32,
    pub directory: String,
    pub file_name: String,
    pub remote_path: String,
}

impl fmt::Debug for ChannelAttachment {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("ChannelAttachment(<redacted>)")
    }
}

impl ChannelAttachment {
    pub fn parse(reference: &str) -> Option<Self> {
        if !(1..=4096).contains(&reference.len())
            || reference
                .chars()
                .any(|c| c.is_whitespace() || c.is_control())
        {
            return None;
        }
        // Case-insensitive "ts3file://" scheme check.
        let rest = reference
            .get(..10)
            .filter(|s| s.eq_ignore_ascii_case("ts3file://"))
            .map(|_| &reference[10..])?;

        // Reject fragments (`#`) and userinfo (`@` inside authority).
        if rest.contains('#') {
            return None;
        }
        let (authority_and_path, query) = rest.split_once('?')?;
        let (authority, path) = match authority_and_path.find('/') {
            Some(idx) => (&authority_and_path[..idx], &authority_and_path[idx..]),
            None => (authority_and_path, ""),
        };
        if authority.is_empty() || authority.contains('@') || (!path.is_empty() && path != "/") {
            return None;
        }
        if !is_valid_uri_host_without_port(authority) {
            return None;
        }

        let fields = parse_query_fields(query)?;
        let port = parse_positive_i32(fields.get("port")?.as_str())?;
        if port > 65_535 {
            return None;
        }
        let server_uid = VirtualServerUid::parse(fields.get("serverUID")?)?;
        if fields.contains_key("channel") && fields.contains_key("cid") {
            return None;
        }
        let channel_raw = fields.get("channel").or_else(|| fields.get("cid"))?;
        let channel_id = parse_positive_i32(channel_raw)?;
        if fields.get("isDir")?.as_str() != "0" {
            return None;
        }
        let directory = fields.get("path")?;
        let file_name = fields.get("filename")?;
        if !is_channel_file_name(file_name) {
            return None;
        }
        if !directory.starts_with('/') || directory.ends_with("//") {
            return None;
        }
        let canonical_dir = directory.strip_suffix('/').unwrap_or(directory);
        let canonical_dir = if canonical_dir.is_empty() {
            "/"
        } else {
            canonical_dir
        };
        if !is_channel_file_path(canonical_dir, true) {
            return None;
        }
        let remote_path = format!("{}/{}", canonical_dir.trim_end_matches('/'), file_name);
        if !is_channel_file_path(&remote_path, false) {
            return None;
        }

        Some(Self {
            server_uid,
            channel_id,
            directory: canonical_dir.to_string(),
            file_name: file_name.clone(),
            remote_path,
        })
    }
}

/// Formats a desktop-compatible `[url=ts3file://...]filename[/url]` (or bare URL for IPv6
/// hosts containing brackets) matching Android's `ChannelAttachmentFormatter`.
pub fn format_channel_attachment_message(
    host: &str,
    port: u16,
    server_uid: &VirtualServerUid,
    channel_id: i32,
    directory: &str,
    file_name: &str,
) -> Option<String> {
    let trimmed_host = host.trim();
    if trimmed_host.is_empty()
        || trimmed_host
            .chars()
            .any(|c| c.is_whitespace() || c.is_control())
    {
        return None;
    }
    if port == 0 || channel_id <= 0 {
        return None;
    }
    let trimmed_dir = directory.strip_suffix('/').unwrap_or(directory);
    let normalized_dir = if trimmed_dir.is_empty() {
        "/"
    } else {
        trimmed_dir
    };
    if !is_channel_file_path(normalized_dir, true) || !is_channel_file_name(file_name) {
        return None;
    }
    if file_name.contains('[') || file_name.contains(']') {
        return None;
    }

    let uri_host = if trimmed_host.contains(':') && !trimmed_host.starts_with('[') {
        format!("[{trimmed_host}]")
    } else {
        trimmed_host.to_string()
    };

    let url = format!(
        "ts3file://{uri_host}?port={port}&serverUID={}&path={}&filename={}&isDir=0&channel={channel_id}",
        percent_encode_query(server_uid.as_str()),
        percent_encode_query(normalized_dir),
        percent_encode_query(file_name),
    );

    let parsed = ChannelAttachment::parse(&url)?;
    if parsed.server_uid != *server_uid
        || parsed.channel_id != channel_id
        || parsed.directory != normalized_dir
        || parsed.file_name != file_name
    {
        return None;
    }

    let message = if uri_host.contains('[') || uri_host.contains(']') {
        url
    } else {
        format!("[url={url}]{file_name}[/url]")
    };
    if message.len() > MAX_TEXT_INPUT_BYTES {
        return None;
    }
    Some(message)
}

fn is_valid_uri_host_without_port(authority: &str) -> bool {
    if let Some(inner) = authority.strip_prefix('[') {
        let Some(ipv6) = inner.strip_suffix(']') else {
            return false;
        };
        return !ipv6.is_empty()
            && !ipv6.contains('[')
            && !ipv6.contains(']')
            && ipv6
                .bytes()
                .all(|b| b.is_ascii_hexdigit() || b == b':' || b == b'.');
    }
    // Reject explicit port (`host:1234`) or brackets in non-IPv6 host.
    !authority.contains(':')
        && !authority.contains('[')
        && !authority.contains(']')
        && authority
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'.' | b'_' | b'~'))
}

fn parse_query_fields(query: &str) -> Option<std::collections::HashMap<String, String>> {
    let mut fields = std::collections::HashMap::new();
    let mut count = 0usize;
    for part in query.split('&') {
        count += 1;
        if count > 24 {
            return None;
        }
        let (key, raw_val) = part.split_once('=')?;
        if !is_valid_query_key(key) || fields.contains_key(key) {
            return None;
        }
        let decoded = percent_decode_strict(raw_val)?;
        if decoded.contains('\u{FFFD}')
            || decoded
                .chars()
                .any(|c| c.is_control() || is_unicode_format_char(c))
        {
            return None;
        }
        fields.insert(key.to_string(), decoded);
    }
    Some(fields)
}

fn is_valid_query_key(key: &str) -> bool {
    let mut bytes = key.bytes();
    let Some(first) = bytes.next() else {
        return false;
    };
    first.is_ascii_alphabetic()
        && key.len() <= 32
        && bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

fn parse_positive_i32(raw: &str) -> Option<i32> {
    if raw.is_empty() || !raw.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    raw.parse::<i32>().ok().filter(|&v| v > 0)
}

fn percent_encode_query(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for byte in input.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b'*') {
            out.push(byte as char);
        } else {
            out.push_str(&format!("%{byte:02X}"));
        }
    }
    out
}

fn percent_decode_strict(input: &str) -> Option<String> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return None;
            }
            let hi = hex_nibble(bytes[i + 1])?;
            let lo = hex_nibble(bytes[i + 2])?;
            out.push((hi << 4) | lo);
            i += 3;
        } else {
            // Preserve literal '+' just like Android's `.replace("+", "%2B")` before URLDecoder.
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn is_unicode_format_char(c: char) -> bool {
    matches!(
        c as u32,
        0x00AD
            | 0x0600..=0x0605
            | 0x061C
            | 0x06DD
            | 0x070F
            | 0x0890..=0x0891
            | 0x08E2
            | 0x180E
            | 0x200B..=0x200F
            | 0x202A..=0x202E
            | 0x2060..=0x2064
            | 0x2066..=0x206F
            | 0xFEFF
            | 0xFFF9..=0xFFFB
    )
}
