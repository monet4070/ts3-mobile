use super::*;
use crate::files::{is_channel_file_name, map_file_error_code, DownloadOffer, UploadOffer};
use crate::models::{ChannelFileEntry, ChannelFileFailure as Failure};
use std::{
    collections::HashMap,
    sync::Mutex as SyncMutex,
    time::{Duration, Instant},
};
use ts3_wire::{CommandRow, ParsedCommand};
use zeroize::Zeroizing;

type Sender<T> = oneshot::Sender<Result<T, Failure>>;
pub(super) type Receiver<T> = oneshot::Receiver<Result<T, Failure>>;

/// Bounded fallback expiry for draining orphaned `notifyfilelistfinished` events if a
/// broken server never completes a cancelled listing.
const STALE_LIST_DRAIN_EXPIRY: Duration = Duration::from_secs(5);

#[derive(Default)]
enum Pending {
    #[default]
    Idle,
    Listing {
        channel: i32,
        path: String,
        entries: Vec<ChannelFileEntry>,
        reply: Sender<Vec<ChannelFileEntry>>,
    },
    Download {
        client_id: u32,
        reply: Sender<DownloadOffer>,
    },
    Upload {
        client_id: u32,
        reply: Sender<UploadOffer>,
        status: Sender<()>,
    },
    Completion {
        server_id: u32,
        status: Sender<()>,
    },
}

struct DrainGuard {
    remaining_finishes: usize,
    expires_at: Instant,
}

#[derive(Default)]
struct Replies {
    pending: Pending,
    stale_listings: HashMap<(i32, String), DrainGuard>,
}

#[derive(Default)]
pub(super) struct FileReplies(SyncMutex<Replies>);

fn canonical_dir_key(path: &str) -> String {
    if path == "/" {
        "/".to_string()
    } else {
        path.trim_end_matches('/').to_string()
    }
}

impl FileReplies {
    pub(super) fn clear(&self) {
        let mut state = self.0.lock().unwrap();
        // Lists have no unique transfer ID. Drain any in-flight listing for this exact
        // `(channel, path)` until its `notifyfilelistfinished` arrives (or a bounded
        // fallback expiry) instead of permanently breaking listings for the whole session.
        if let Pending::Listing { channel, path, .. } = std::mem::take(&mut state.pending) {
            state.mark_stale_listing(channel, &path);
        }
    }

    pub(super) fn reject_list(&self) -> bool {
        let mut state = self.0.lock().unwrap();
        // An "empty directory" or rejected `ftgetfilelist` produces no `notifyfilelistfinished`,
        // so clear the pending slot without installing a stale drain guard.
        matches!(std::mem::take(&mut state.pending), Pending::Listing { entries, .. } if entries.is_empty())
    }

    pub(super) fn listing(
        &self,
        channel: i32,
        path: &str,
    ) -> Result<Receiver<Vec<ChannelFileEntry>>, Failure> {
        let mut state = self.0.lock().unwrap();
        state.prune_expired_drains(Instant::now());
        let key = (channel, canonical_dir_key(path));
        if state.stale_listings.contains_key(&key) {
            return Err(Failure::Busy);
        }
        let (reply, rx) = oneshot::channel();
        state.pending = Pending::Listing {
            channel,
            path: key.1,
            entries: Vec::new(),
            reply,
        };
        Ok(rx)
    }

    pub(super) fn download(&self, client_id: u32) -> Receiver<DownloadOffer> {
        let (reply, rx) = oneshot::channel();
        self.0.lock().unwrap().pending = Pending::Download { client_id, reply };
        rx
    }

    pub(super) fn upload(&self, client_id: u32) -> (Receiver<UploadOffer>, Receiver<()>) {
        let (reply, rx) = oneshot::channel();
        let (status, completion) = oneshot::channel();
        self.0.lock().unwrap().pending = Pending::Upload {
            client_id,
            reply,
            status,
        };
        (rx, completion)
    }

    pub(super) fn receive(&self, cmd: &ParsedCommand) -> bool {
        let name = cmd.name.as_str();
        if !matches!(
            name,
            "notifyfilelist"
                | "notifyfilelistfinished"
                | "notifystartdownload"
                | "notifystartupload"
                | "notifystatusfiletransfer"
        ) {
            return false;
        }
        let mut state = self.0.lock().unwrap();
        if matches!(name, "notifyfilelist" | "notifyfilelistfinished") {
            state.list_rows(cmd);
        } else {
            for row in &cmd.rows {
                state.pending = route(std::mem::take(&mut state.pending), name, row);
            }
        }
        true
    }
}

impl Replies {
    fn mark_stale_listing(&mut self, channel: i32, path: &str) {
        let now = Instant::now();
        self.prune_expired_drains(now);
        let key = (channel, canonical_dir_key(path));
        let entry = self.stale_listings.entry(key).or_insert(DrainGuard {
            remaining_finishes: 0,
            expires_at: now + STALE_LIST_DRAIN_EXPIRY,
        });
        entry.remaining_finishes = entry.remaining_finishes.saturating_add(1);
        entry.expires_at = now + STALE_LIST_DRAIN_EXPIRY;
    }

    fn prune_expired_drains(&mut self, now: Instant) {
        self.stale_listings
            .retain(|_, guard| guard.expires_at > now);
    }

    fn list_rows(&mut self, cmd: &ParsedCommand) {
        let now = Instant::now();
        self.prune_expired_drains(now);
        let Some(first) = cmd.first_row() else {
            return;
        };
        let mut cid = first.get_i32("cid");
        let mut directory = first.get("path");
        for row in &cmd.rows {
            if row.get("cid").is_some() {
                cid = row.get_i32("cid");
            }
            directory = row.get("path").or(directory);
            let (Some(row_cid), Some(row_dir)) = (cid, directory) else {
                continue;
            };
            let key = (row_cid, canonical_dir_key(row_dir));

            // Consume notifications belonging to an abandoned/malformed listing first.
            if let Some(guard) = self.stale_listings.get_mut(&key) {
                if cmd.name == "notifyfilelistfinished" {
                    guard.remaining_finishes = guard.remaining_finishes.saturating_sub(1);
                    if guard.remaining_finishes == 0 {
                        self.stale_listings.remove(&key);
                    }
                    return;
                }
                continue;
            }

            let matches_active = matches!(
                &self.pending,
                Pending::Listing { channel, path, .. }
                    if *channel == key.0 && *path == key.1
            );
            if !matches_active {
                continue;
            }
            if cmd.name == "notifyfilelistfinished" {
                if let Pending::Listing { entries, reply, .. } = std::mem::take(&mut self.pending) {
                    let _ = reply.send(Ok(entries));
                }
                return;
            }
            let valid_entry = {
                let Pending::Listing { entries, .. } = &self.pending else {
                    return;
                };
                parse_entry(row).filter(|new| {
                    entries.len() < 512 && !entries.iter().any(|e| e.name == new.name)
                })
            };
            let Some(entry) = valid_entry else {
                if let Pending::Listing {
                    channel,
                    path,
                    reply,
                    ..
                } = std::mem::take(&mut self.pending)
                {
                    self.mark_stale_listing(channel, &path);
                    let _ = reply.send(Err(Failure::InvalidResponse));
                }
                return;
            };
            if let Pending::Listing { entries, .. } = &mut self.pending {
                entries.push(entry);
            }
        }
    }
}

fn parse_entry(row: &CommandRow) -> Option<ChannelFileEntry> {
    Some(ChannelFileEntry {
        name: row.get("name").filter(|n| is_channel_file_name(n))?.into(),
        directory: match row.get("type")? {
            "0" => true,
            "1" => false,
            _ => return None,
        },
        size: row.get_u64("size")?,
    })
}

fn endpoint(row: &CommandRow) -> Result<(Zeroizing<String>, u16), Failure> {
    if row.get("proto").is_some_and(|p| p != "1") {
        return Err(Failure::InvalidResponse);
    }
    let key = row
        .get("ftkey")
        .filter(|k| (1..=256).contains(&k.len()) && k.bytes().all(|b| b.is_ascii_graphic()))
        .ok_or(Failure::InvalidResponse)?;
    let port = row
        .get("port")
        .and_then(|p| p.parse::<u16>().ok())
        .filter(|p| *p != 0)
        .ok_or(Failure::InvalidResponse)?;
    Ok((Zeroizing::new(key.into()), port))
}

fn route(pending: Pending, name: &str, row: &CommandRow) -> Pending {
    let client = row.get_u32("clientftfid");
    let server = row.get_u32("serverftfid");
    let code = row.get_i32("status");
    let is_status = name == "notifystatusfiletransfer";
    match pending {
        Pending::Download { client_id, reply }
            if client == Some(client_id)
                && (name == "notifystartdownload" || (is_status && code != Some(0))) =>
        {
            let offer = if is_status {
                Err(map_file_error_code(code))
            } else {
                endpoint(row).and_then(|(transfer_key, port)| {
                    Ok(DownloadOffer {
                        transfer_key,
                        port,
                        address: row.get("ip").map(str::to_owned),
                        size: row.get_u64("size").ok_or(Failure::InvalidResponse)?,
                    })
                })
            };
            let _ = reply.send(offer);
        }
        Pending::Upload {
            client_id,
            reply,
            status,
        } if client == Some(client_id) && (name == "notifystartupload" || is_status) => {
            if is_status {
                let failure = match code {
                    Some(0 | 2065) => Failure::InvalidResponse,
                    _ => map_file_error_code(code),
                };
                let _ = reply.send(Err(failure));
            } else if let (Some(server_id @ 1..=65535), Some(0), Ok((transfer_key, port))) =
                (server, row.get_u64("seekpos"), endpoint(row))
            {
                let _ = reply.send(Ok(UploadOffer {
                    transfer_key,
                    port,
                    address: row.get("ip").map(str::to_owned),
                }));
                return Pending::Completion { server_id, status };
            } else {
                let _ = reply.send(Err(Failure::InvalidResponse));
            }
        }
        Pending::Completion { server_id, status } if is_status && server == Some(server_id) => {
            let result = match code {
                Some(0 | 2065) => Ok(()),
                _ => Err(map_file_error_code(code)),
            };
            let _ = status.send(result);
        }
        other => return other,
    }
    Pending::Idle
}
