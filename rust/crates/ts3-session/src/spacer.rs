/// Alignment/style of a top-level TeamSpeak 3 channel spacer.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChannelSpacerStyle {
    Left,
    Center,
    Right,
    Repeat,
}

/// Parsed top-level channel spacer matching Android's `ChannelSpacer`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChannelSpacer {
    pub style: ChannelSpacerStyle,
    pub label: String,
}

impl ChannelSpacer {
    /// Parses `[spacer...]`, `[cspacer...]`, `[rspacer...]`, or `[*spacer...]` when
    /// `parent_id == 0` (TeamSpeak only renders spacers on root channels).
    pub fn parse(name: &str, parent_id: i32) -> Option<Self> {
        if parent_id != 0 {
            return None;
        }
        let rest = name.strip_prefix('[')?;
        let close = rest.find(']')?;
        let tag = &rest[..close];
        let label = rest[close + 1..].trim();

        let style = if tag.starts_with("cspacer") {
            ChannelSpacerStyle::Center
        } else if tag.starts_with("rspacer") {
            ChannelSpacerStyle::Right
        } else if tag.starts_with("*spacer") {
            ChannelSpacerStyle::Repeat
        } else if tag.starts_with("spacer") {
            ChannelSpacerStyle::Left
        } else {
            return None;
        };

        Some(Self {
            style,
            label: label.to_string(),
        })
    }
}
