use std::collections::BTreeMap;

use crate::error::WireError;

/// Hard limits kicking in during untrusted wire command parsing. A single
/// reassembled command is at most 2 MiB; these caps prevent `|`/space token
/// amplification from allocating hundreds of thousands of row/map nodes.
pub const MAX_COMMAND_ROWS: usize = 4_096;
pub const MAX_COMMAND_PARAMS_PER_ROW: usize = 256;
pub const MAX_COMMAND_TOTAL_PARAM_BYTES: usize = 512 * 1024;

/// Escapes a TeamSpeak 3 command parameter value according to `Ts3String.escape`.
pub fn escape_ts3(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '/' => out.push_str("\\/"),
            ' ' => out.push_str("\\s"),
            '|' => out.push_str("\\p"),
            '\x07' => out.push_str("\\a"),
            '\x08' => out.push_str("\\b"),
            '\x0C' => out.push_str("\\f"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\x0B' => out.push_str("\\v"),
            other => out.push(other),
        }
    }
    out
}

/// Unescapes a TeamSpeak 3 command parameter value according to `Ts3String.unescape`.
pub fn unescape_ts3(input: &str) -> Result<String, WireError> {
    let mut out = String::with_capacity(input.len());
    let mut chars = input.chars();
    while let Some(ch) = chars.next() {
        if ch == '\\' {
            let next = chars.next().ok_or(WireError::InvalidPacket(
                "dangling escape at end of TS3 string",
            ))?;
            match next {
                '\\' => out.push('\\'),
                '/' => out.push('/'),
                's' => out.push(' '),
                'p' => out.push('|'),
                'f' => out.push('\x0C'),
                'n' => out.push('\n'),
                'r' => out.push('\r'),
                't' => out.push('\t'),
                // Standard TeamSpeak control character escapes
                'a' => out.push('\x07'),
                'b' => out.push('\x08'),
                'v' => out.push('\x0B'),
                _ => return Err(WireError::InvalidPacket("unknown TS3 escape sequence")),
            }
        } else {
            out.push(ch);
        }
    }
    Ok(out)
}

#[derive(Clone, PartialEq, Eq)]
pub struct CommandRow {
    pub params: BTreeMap<String, String>,
}

impl std::fmt::Debug for CommandRow {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("CommandRow").finish_non_exhaustive()
    }
}

impl CommandRow {
    pub fn new() -> Self {
        Self {
            params: BTreeMap::new(),
        }
    }

    pub fn get(&self, key: &str) -> Option<&str> {
        self.params.get(key).map(String::as_str)
    }

    pub fn get_i32(&self, key: &str) -> Option<i32> {
        self.get(key)?.parse().ok()
    }

    pub fn get_u32(&self, key: &str) -> Option<u32> {
        self.get(key)?.parse().ok()
    }

    pub fn get_i64(&self, key: &str) -> Option<i64> {
        self.get(key)?.parse().ok()
    }

    pub fn get_u64(&self, key: &str) -> Option<u64> {
        self.get(key)?.parse().ok()
    }

    pub fn get_bool(&self, key: &str) -> Option<bool> {
        match self.get(key)? {
            "1" => Some(true),
            "0" => Some(false),
            _ => None,
        }
    }
}

impl Default for CommandRow {
    fn default() -> Self {
        Self::new()
    }
}

/// A parsed incoming TeamSpeak command/notification, possibly containing multiple `|`-separated rows.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedCommand {
    pub name: String,
    pub rows: Vec<CommandRow>,
}

fn insert_parameter(
    row: &mut CommandRow,
    key: &str,
    raw_value: &str,
    param_count: &mut usize,
    total_bytes: &mut usize,
) -> Result<(), WireError> {
    if *param_count >= MAX_COMMAND_PARAMS_PER_ROW {
        return Err(WireError::InvalidPacket(
            "command row contains too many parameters",
        ));
    }
    let key_bytes = key.len();
    let value_bytes = raw_value.len();
    let added = key_bytes.saturating_add(value_bytes);
    if total_bytes.saturating_add(added) > MAX_COMMAND_TOTAL_PARAM_BYTES {
        return Err(WireError::InvalidPacket(
            "command contains too many parameter bytes",
        ));
    }
    let value = unescape_ts3(raw_value)?;
    row.params.insert(key.to_string(), value);
    *param_count += 1;
    // Count the raw wire bytes (at most the parsed size) against the command budget.
    *total_bytes = total_bytes.saturating_add(added);
    Ok(())
}

impl ParsedCommand {
    /// Parses a UTF-8 TeamSpeak command payload such as:
    /// `notifychannellist cid=1 pid=0 channel_name=Default\sChannel|cid=2 pid=0 channel_name=Lobby`
    pub fn parse(raw: &str) -> Result<Self, WireError> {
        // Trim only ASCII command framing characters; preserve Unicode spaces inside values.
        let trimmed = raw.trim_matches(|c| matches!(c, ' ' | '\r' | '\n'));
        if trimmed.is_empty() {
            return Err(WireError::InvalidPacket("empty command payload"));
        }

        let mut rows = Vec::new();
        let mut command_name = String::new();
        let mut total_param_bytes = 0usize;

        for (row_idx, segment) in trimmed.split('|').enumerate() {
            if row_idx >= MAX_COMMAND_ROWS {
                return Err(WireError::InvalidPacket("command contains too many rows"));
            }
            let mut row = CommandRow::new();
            let mut param_count = 0usize;
            // TeamSpeak command tokens are delimited strictly by ASCII space (0x20),
            // never Unicode whitespace such as U+3000 or U+00A0.
            let mut tokens = segment.split(' ').filter(|token| !token.is_empty());

            if row_idx == 0 {
                let first = tokens
                    .next()
                    .ok_or(WireError::InvalidPacket("missing command name"))?;
                if let Some((k, v)) = first.split_once('=') {
                    // Query response rows (e.g. `clientinfo`, `channelinfo`, `whoami`) omit a command name.
                    insert_parameter(&mut row, k, v, &mut param_count, &mut total_param_bytes)?;
                } else {
                    command_name = first.to_string();
                }
            }

            for token in tokens {
                if let Some((k, v)) = token.split_once('=') {
                    insert_parameter(&mut row, k, v, &mut param_count, &mut total_param_bytes)?;
                } else {
                    insert_parameter(
                        &mut row,
                        token,
                        "",
                        &mut param_count,
                        &mut total_param_bytes,
                    )?;
                }
            }
            rows.push(row);
        }

        Ok(Self {
            name: command_name,
            rows,
        })
    }

    pub fn first_row(&self) -> Option<&CommandRow> {
        self.rows.first()
    }

    /// Approximate retained metadata bytes used for bounded handshake buffering.
    pub fn estimated_metadata_bytes(&self) -> usize {
        self.rows.iter().fold(self.name.len(), |total, row| {
            row.params.iter().fold(total, |sum, (key, value)| {
                sum.saturating_add(key.len()).saturating_add(value.len())
            })
        })
    }

    /// Only a well-formed terminal result may end retries or release a session command.
    /// Older servers can omit the correlation code.
    pub fn terminal_result(&self) -> Option<(i32, Option<&str>)> {
        if !self.name.eq_ignore_ascii_case("error") {
            return None;
        }
        let row = self.first_row()?;
        let id = row.get_i32("id").filter(|&id| id >= 0)?;
        Some((id, row.get("return_code")))
    }
}

/// Builder for outgoing TeamSpeak client commands.
#[derive(Clone)]
pub struct OutgoingCommand {
    name: String,
    params: Vec<(String, Option<String>)>,
}

impl std::fmt::Debug for OutgoingCommand {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("OutgoingCommand").finish_non_exhaustive()
    }
}

impl OutgoingCommand {
    pub fn new(name: impl Into<String>) -> Self {
        Self {
            name: name.into(),
            params: Vec::new(),
        }
    }

    pub fn param(mut self, key: impl Into<String>, value: impl Into<String>) -> Self {
        self.params.push((key.into(), Some(value.into())));
        self
    }

    pub fn flag(mut self, key: impl Into<String>) -> Self {
        self.params.push((key.into(), None));
        self
    }

    pub fn name(&self) -> &str {
        &self.name
    }

    pub(crate) fn return_code(&self) -> Option<&str> {
        let mut codes = self.params.iter().filter(|(key, _)| key == "return_code");
        let code = codes.next()?.1.as_deref()?;
        (!code.is_empty() && codes.next().is_none()).then_some(code)
    }

    pub fn encode(&self) -> String {
        let mut out = String::from(&self.name);
        for (key, value) in &self.params {
            out.push(' ');
            out.push_str(key);
            if let Some(val) = value {
                out.push('=');
                out.push_str(&escape_ts3(val));
            }
        }
        out
    }
}
