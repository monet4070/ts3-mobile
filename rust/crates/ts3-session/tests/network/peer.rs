use std::{net::Ipv4Addr, time::Duration};
use tokio::sync::mpsc::Receiver;
use ts3_crypto::LocalIdentity;
use ts3_session::{
    DisconnectOutcome, LivenessProbeResult, OpusCodec, ServerConfig, SessionEvent,
    Ts3SessionClient, VoiceSubmission,
};

pub const WAIT: Duration = Duration::from_secs(3);
// Same libopus 20 ms zero-PCM fixture as LocalChannelFilesProbeTest.kt.
pub const SILENCE: &[u8] = &[8, 11, 228, 185, 160, 188, 132];

pub struct Peer {
    pub client: Ts3SessionClient,
    pub events: Receiver<SessionEvent>,
    pub id: i32,
    pub uid: String,
}

impl Peer {
    pub async fn login(port: u16, name: &str) -> Self {
        let (client, events) = Ts3SessionClient::new();
        // Match the default target used by Android's Ts3IdentityCodec.
        let identity = LocalIdentity::generate(10).unwrap();
        assert!(identity.security_level() >= 10);
        let config = ServerConfig {
            host: Ipv4Addr::LOCALHOST.to_string(),
            port,
            nickname: name.into(),
            password: String::new(),
            default_channel_id: None,
            channel_password: String::new(),
        };
        let snapshot = client
            .connect(config, &identity.export_ini())
            .await
            .unwrap();
        assert!(!snapshot.channels.is_empty(), "no channels after login");
        assert!(
            snapshot.current_channel_id().is_some(),
            "no own channel after login"
        );
        let id = snapshot.own_client_id.unwrap();
        let mut events = events;
        while events.try_recv().is_ok() {}
        Self {
            client,
            events,
            id,
            uid: identity.uid(),
        }
    }

    pub async fn probe(&self) {
        assert_eq!(
            self.client.verify_liveness(WAIT).await,
            LivenessProbeResult::ServerReplied
        );
        assert_eq!(
            self.client.current_snapshot().await.own_client_id,
            Some(self.id)
        );
    }

    pub fn submit(&self, payload: &[u8]) {
        assert_eq!(
            self.client
                .try_send_voice_frame(OpusCodec::OpusVoice, payload.to_vec()),
            VoiceSubmission::Queued
        );
    }

    pub async fn check_peer(&mut self, other: &Peer) {
        let snap = self.client.current_snapshot().await;
        assert!(snap
            .participants
            .iter()
            .any(|p| p.id == other.id && p.unique_identifier == other.uid));
        assert_eq!(
            snap.current_channel_id(),
            other.client.current_snapshot().await.current_channel_id()
        );
        while let Ok(event) = self.events.try_recv() {
            assert!(!matches!(
                event,
                SessionEvent::VoiceFrame(_) | SessionEvent::VoicePacketReadFailure { .. }
            ));
        }
    }

    pub async fn receive(&mut self, from: i32, id: u16, payload: &[u8]) {
        tokio::time::timeout(WAIT, async {
            while let Some(event) = self.events.recv().await {
                match event {
                    SessionEvent::VoiceFrame(frame) => {
                        assert_eq!(frame.client_id, from);
                        assert_eq!(frame.codec, OpusCodec::OpusVoice);
                        assert!(!frame.is_whisper);
                        assert_eq!(frame.packet_id, id);
                        assert!(
                            frame.encoded_data == payload,
                            "unexpected payload at packet {id}"
                        );
                        return;
                    }
                    SessionEvent::SnapshotChanged(snapshot) => {
                        assert!(
                            snapshot.participants.iter().any(|p| p.id == from),
                            "peer left during stream"
                        );
                    }
                    SessionEvent::VoicePacketReadFailure { .. } => panic!("voice decode failure"),
                    _ => {}
                }
            }
            panic!("event stream closed");
        })
        .await
        .unwrap_or_else(|_| panic!("no voice packet {id}"));
    }

    pub async fn leave(&self) {
        assert_eq!(
            self.client.disconnect_bounded(WAIT, None).await,
            DisconnectOutcome::ServerConfirmed
        );
        assert!(!self.client.is_connected().await);
    }
}
