use super::Case;
use std::collections::BTreeMap;
use ts3_wire::ParsedCommand;

pub struct Directory(BTreeMap<String, u64>);

impl Directory {
    pub fn new() -> Self {
        Self(BTreeMap::from([("/notes.txt".into(), 19)]))
    }

    pub fn respond(&mut self, case: Case, cmd: &ParsedCommand, port: u16) -> Option<Vec<String>> {
        if !matches!(
            case,
            Case::Replace
                | Case::WrongLength
                | Case::RenameDenied
                | Case::InstallDenied
                | Case::ConcurrentTarget
        ) {
            return None;
        }
        let row = cmd.first_row().unwrap();
        let mut replies = vec![];
        let code = match cmd.name.as_str() {
            "ftgetfilelist" => {
                for (name, size) in &self.0 {
                    replies.push(format!(
                        "notifyfilelist cid=1 path=/ name={} size={size} type=1",
                        &name[1..]
                    ));
                }
                replies.push("notifyfilelistfinished cid=1 path=/".to_owned());
                0
            }
            "ftinitupload" => {
                let path = row.get("name").unwrap();
                let id = row.get("clientftfid").unwrap();
                let len = row.get_u64("size").unwrap();
                self.0.insert(
                    path.into(),
                    if case == Case::WrongLength {
                        len - 1
                    } else {
                        len
                    },
                );
                replies.push(format!("notifystartupload clientftfid={id} serverftfid=9 seekpos=0 ftkey=UL_KEY_000000002 port={port}"));
                0
            }
            "ftrenamefile" => {
                let from = row.get("oldname").unwrap();
                let to = row.get("newname").unwrap();
                if case == Case::RenameDenied
                    || (case == Case::InstallDenied
                        && from.starts_with("/.ts3m-upload-")
                        && to == "/notes.txt")
                {
                    2568
                } else if let Some(size) = self.0.remove(from) {
                    self.0.insert(to.into(), size);
                    if case == Case::ConcurrentTarget && from == "/notes.txt" {
                        self.0.insert(from.into(), 99);
                    }
                    0
                } else {
                    2052
                }
            }
            "ftdeletefile" => {
                self.0.remove(row.get("name").unwrap());
                0
            }
            _ => return None,
        };
        replies.push(format!("error id={code}"));
        Some(replies)
    }
}
