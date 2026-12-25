use std::net::SocketAddr;
use tokio::net::UdpSocket;
use ts3_crypto::{PacketCipher, PacketRole};
use ts3_wire::{
    header_flags, ClientHeader, LocalCounter, PacketType, RemoteReliableCounter, ServerHeader,
};

#[derive(Default)]
pub(super) struct VoicePeer {
    // Test sender is sequential, with small deterministic gaps introduced by the relay.
    incoming: RemoteReliableCounter,
    outgoing: LocalCounter,
}

impl VoicePeer {
    pub(super) fn read(
        &mut self,
        cipher: &PacketCipher,
        header: ClientHeader,
        body: &[u8],
    ) -> Vec<u8> {
        let id = header.packet_id;
        let generation = self.incoming.generation_for(id);
        let plain = cipher
            .decrypt(
                PacketRole::Client,
                0,
                id,
                generation,
                &header.mac,
                &header.aad_bytes(),
                body,
            )
            .unwrap();
        self.incoming.accept(id, generation);
        assert_eq!(plain[..2], id.to_be_bytes());
        plain
    }

    pub(super) async fn send_legacy_bundle(
        &mut self,
        socket: &UdpSocket,
        peer: SocketAddr,
        cipher: &PacketCipher,
    ) {
        // Three frames starting at 65535, followed by an optional trailer and a separate end marker.
        let bundle = [0xff, 0xff, 4, 3, 0x48, 1, 2, 0x48, 3, 4, 0x48, 5, 6, 9];
        self.send(socket, peer, cipher, 0x50, &bundle).await;
        self.send(socket, peer, cipher, 0, &[0, 2, 4]).await;
    }

    pub(super) async fn send(
        &mut self,
        socket: &UdpSocket,
        peer: SocketAddr,
        cipher: &PacketCipher,
        flags: u8,
        plain: &[u8],
    ) {
        let mut body = plain.to_vec();
        body.splice(2..2, 11u16.to_be_bytes());
        let packet = self.datagram(cipher, flags, PacketType::Voice, &body);
        socket.send_to(&packet, peer).await.unwrap();
    }

    fn datagram(
        &mut self,
        cipher: &PacketCipher,
        flags: u8,
        packet_type: PacketType,
        body: &[u8],
    ) -> Vec<u8> {
        let (id, generation) = self.outgoing.next_id_and_gen();
        let mut header = ServerHeader {
            mac: cipher.fake_mac(),
            packet_id: id,
            flags,
            packet_type,
        };
        let payload = if flags & header_flags::UNENCRYPTED == 0 {
            let (mac, encrypted) = cipher
                .encrypt(
                    PacketRole::Server,
                    packet_type as u8,
                    id,
                    generation,
                    &header.aad_bytes(),
                    body,
                )
                .unwrap();
            header.mac = mac;
            encrypted
        } else {
            body.to_vec()
        };
        let mut packet = header.encode().to_vec();
        packet.extend(payload);
        packet
    }

    pub(super) async fn send_boundaries(
        &mut self,
        socket: &UdpSocket,
        peer: SocketAddr,
        cipher: &PacketCipher,
    ) {
        for flags in [0x50, 0xd0] {
            // The first shape reproduces a >500-byte Android smoke input. The second uses
            // four maximum-width Opus segments and a trailer, 5,122 bytes on the wire.
            for (count, width) in [(3u8, 176), (4, 1276)] {
                let mut body = vec![0xff, 0xfe, 4, count];
                for i in 0..count {
                    body.push(0x78);
                    body.extend(std::iter::repeat_n(i + 1, width - 1));
                }
                body.push(9);
                self.send(socket, peer, cipher, flags, &body).await;
            }
        }
        self.send(socket, peer, cipher, 0, &[0, 2, 4]).await;
    }

    pub(super) async fn send_copies(
        &mut self,
        socket: &UdpSocket,
        peer: SocketAddr,
        cipher: &PacketCipher,
    ) {
        let bundle = self.datagram(
            cipher,
            0x50,
            PacketType::Voice,
            &[
                0xff, 0xff, 0, 11, 4, 3, 0x48, 1, 2, 0x48, 3, 4, 0x48, 5, 6, 9,
            ],
        );
        let later = self.datagram(
            cipher,
            0x80,
            PacketType::Voice,
            &[0, 3, 0, 11, 4, 0x78, 3, 4],
        );
        // Same plaintext outer header, different audio. Comparing just IDs would drop it.
        let mut earlier = later.clone();
        earlier[ts3_wire::SERVER_HEADER_LEN..].copy_from_slice(&[0, 2, 0, 11, 4, 0x78, 1, 2]);
        for packet in [&bundle, &later, &bundle, &earlier, &later, &earlier] {
            socket.send_to(packet, peer).await.unwrap();
        }
        self.send(socket, peer, cipher, 0, &[0, 4, 4]).await;
    }

    pub(super) async fn send_failures(
        &mut self,
        socket: &UdpSocket,
        peer: SocketAddr,
        cipher: &PacketCipher,
    ) {
        let voice = PacketType::Voice;
        let whisper = PacketType::VoiceWhisper;
        let good = [0, 9, 0, 11, 4, 0x78, 1, 2];
        for (flags, kind) in [(0x80, voice), (0, whisper)] {
            let mut bad = self.datagram(cipher, flags, kind, &good);
            bad[0] ^= 1;
            socket.send_to(&bad, peer).await.unwrap();
        }
        let short = self.datagram(cipher, 0, voice, &good[..4]);
        socket.send_to(&short, peer).await.unwrap();
        // A 2,049-byte ordinary datagram used to be silently clipped to 2,048.
        let mut oversized = good.to_vec();
        oversized.resize(2049 - 11, 1);
        for kind in [voice, whisper] {
            let packet = self.datagram(cipher, 0x80, kind, &oversized);
            socket.send_to(&packet, peer).await.unwrap();
        }
        // The first 5,122 bytes alone look like a perfect four-frame bundle.
        let mut too_large = vec![0, 3, 0, 11, 4, 4];
        for _ in 0..4 {
            too_large.push(0x78);
            too_large.extend([1; 1275]);
        }
        too_large.extend([9, 10]);
        let packet = self.datagram(cipher, 0xd0, voice, &too_large);
        assert_eq!(packet.len(), 5123);
        socket.send_to(&packet, peer).await.unwrap();
        too_large.resize(8192, 1);
        let packet = self.datagram(cipher, 0xd0, voice, &too_large);
        socket.send_to(&packet, peer).await.unwrap();
        self.send(socket, peer, cipher, 0, &[0, 8, 99, 1]).await;
        self.send(socket, peer, cipher, 0, &[0, 9, 4, 0x78, 1, 2])
            .await;
        self.send(socket, peer, cipher, 0, &[0, 10, 4]).await;
    }
}
