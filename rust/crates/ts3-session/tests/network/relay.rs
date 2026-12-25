//! Single-client, IPv4 loopback-only UDP relay. It never inspects encrypted payloads.
use std::net::Ipv4Addr;
use tokio::{
    net::UdpSocket,
    sync::{mpsc, oneshot},
};
use ts3_wire::{ClientHeader, PacketType, ServerHeader};

pub enum Route {
    Online,
    Offline,
    LoseNextCommand,
    LoseEveryTenthVoice,
    ImpairedDownlink,
    RepeatFirstPong,
    NewPort,
}

#[derive(Default)]
pub struct Stats {
    pub lost_commands: usize,
    pub retried_commands: usize,
    pub lost_voice: usize,
    pub extra_voice: usize,
    pub reordered_pairs: usize,
    pub stale_pongs: usize,
    pub port_changes: usize,
    pub abandoned_replies: usize,
}

pub struct Relay {
    pub port: u16,
    control: mpsc::Sender<(Route, oneshot::Sender<Stats>)>,
}

async fn upstream(server_port: u16) -> UdpSocket {
    let socket = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
    socket
        .connect((Ipv4Addr::LOCALHOST, server_port))
        .await
        .unwrap();
    socket
}

impl Relay {
    pub async fn start(server_port: u16) -> Self {
        let local = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
        let port = local.local_addr().unwrap().port();
        let mut remote = upstream(server_port).await;
        let (control, mut changes) = mpsc::channel::<(Route, oneshot::Sender<Stats>)>(1);
        tokio::spawn(async move {
            let mut client = None;
            let mut previous_path: Option<UdpSocket> = None;
            // Preserve whole UDP datagrams, including the largest QA-v6 fixture.
            let mut outgoing = vec![0u8; 65_536];
            let mut incoming = vec![0u8; 65_536];
            let mut old_incoming = vec![0u8; 65_536];
            let mut held_voice = None;
            let mut first_pong = None;
            let mut route = Route::Online;
            let mut dropped_id = None;
            let mut stats = Stats::default();
            loop {
                tokio::select! {
                    change = changes.recv() => {
                        let Some((next, done)) = change else { break };
                        let previous = std::mem::take(&mut stats);
                        held_voice = None;
                        first_pong = None;
                        route = next;
                        if matches!(route, Route::NewPort) {
                            let replacement = upstream(server_port).await;
                            assert_ne!(replacement.local_addr().unwrap(), remote.local_addr().unwrap());
                            // Keep the old socket bound so the server sees a silent path, not ICMP errors.
                            previous_path = Some(std::mem::replace(&mut remote, replacement));
                            stats.port_changes += 1;
                            route = Route::Online;
                        }
                        let _ = done.send(previous);
                    }
                    result = local.recv_from(&mut outgoing) => {
                        let (n, addr) = result.unwrap();
                        if !addr.ip().is_loopback() || *client.get_or_insert(addr) != addr {
                            continue;
                        }
                        let header = ClientHeader::decode(&outgoing[..n]).unwrap();
                        match (&route, header.packet_type) {
                            (Route::LoseNextCommand | Route::Offline, PacketType::Command) => {
                                dropped_id = Some(header.packet_id);
                                stats.lost_commands += 1;
                                if matches!(route, Route::LoseNextCommand) {
                                    route = Route::Online;
                                }
                                continue;
                            }
                            (Route::Offline, PacketType::Voice) => {
                                stats.lost_voice += 1;
                                continue;
                            }
                            (Route::Offline, _) => continue,
                            (Route::LoseEveryTenthVoice, PacketType::Voice) if header.packet_id.is_multiple_of(10) => {
                                stats.lost_voice += 1;
                                continue;
                            }
                            (_, PacketType::Command) if dropped_id == Some(header.packet_id) => {
                                stats.retried_commands += 1;
                                dropped_id = None;
                            }
                            _ => {}
                        }
                        remote.send(&outgoing[..n]).await.unwrap();
                    }
                    result = async {
                        previous_path.as_ref().unwrap().recv(&mut old_incoming).await
                    }, if previous_path.is_some() => {
                        result.unwrap();
                        stats.abandoned_replies += 1;
                    }
                    result = remote.recv(&mut incoming) => {
                        let n = result.unwrap();
                        let Some(addr) = client else { continue };
                        let packet = &incoming[..n];
                        let header = ServerHeader::decode(packet).unwrap();
                        match (&route, header.packet_type) {
                            (Route::Offline, _) => continue,
                            (Route::RepeatFirstPong, PacketType::Pong) => {
                                if first_pong.is_some() {
                                    stats.stale_pongs += 1;
                                }
                                let pong = first_pong.get_or_insert_with(|| packet.to_vec());
                                local.send_to(pong, addr).await.unwrap();
                                continue;
                            }
                            (Route::ImpairedDownlink, PacketType::Voice) => {
                                // Every group ends with the pair (16, 15), including (0, 65535).
                                match header.packet_id % 16 {
                                    6..=8 => {
                                        stats.lost_voice += 1;
                                        continue;
                                    }
                                    15 => {
                                        held_voice = Some(packet.to_vec());
                                        continue;
                                    }
                                    0 => {
                                        local.send_to(packet, addr).await.unwrap();
                                        local.send_to(&held_voice.take().unwrap(), addr).await.unwrap();
                                        stats.reordered_pairs += 1;
                                        stats.extra_voice += 1;
                                    }
                                    4 => {
                                        local.send_to(packet, addr).await.unwrap();
                                        stats.extra_voice += 1;
                                    }
                                    _ => {}
                                }
                            }
                            _ => {}
                        }
                        local.send_to(packet, addr).await.unwrap();
                    }
                }
            }
        });
        Self { port, control }
    }

    /// Apply a change before returning, reporting counters since the previous change.
    pub async fn change(&self, route: Route) -> Stats {
        let (done, rx) = oneshot::channel();
        self.control.send((route, done)).await.unwrap();
        rx.await.unwrap()
    }
}
