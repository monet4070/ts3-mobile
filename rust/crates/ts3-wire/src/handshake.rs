use crate::{
    datagram::{receive_buffer, MAX_STANDARD_DATAGRAM},
    CommandRow, DecodedServerPacket, EncodedReliableFragment, HandshakeConfig, Init1Step,
    OutgoingCommand, PacketType, ParsedCommand, WireCodec, WireError,
};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use rand::RngCore;
use std::{
    collections::BTreeMap,
    net::IpAddr,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use tokio::net::UdpSocket;
use ts3_crypto::{
    crypto_init2, crypto_init_legacy, generate_client_ek_proof, hash_password,
    solve_rsa_puzzle_until, verify_server_proof, LocalIdentity,
};

const INIT_STEP_RETRY_INTERVAL: Duration = Duration::from_millis(400);
pub(crate) const COMMAND_RESEND_INTERVAL: Duration = Duration::from_millis(500);
const HANDSHAKE_TRANSIENT_BACKOFF: Duration = Duration::from_millis(50);
/// Brief wait for the server's `clientek` ACK before sending `clientinit`, avoiding
/// UDP reordering while never stalling against servers that do not send an encrypted ACK.
const CLIENTEK_ACK_GRACE: Duration = Duration::from_millis(200);

struct CancelOnDrop(Arc<AtomicBool>);

impl Drop for CancelOnDrop {
    fn drop(&mut self) {
        self.0.store(true, Ordering::Release);
    }
}

fn current_unix_secs() -> u32 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as u32
}

fn decode_field(row: &CommandRow, name: &str) -> Result<Vec<u8>, WireError> {
    let field = row
        .get(name)
        .ok_or(WireError::InvalidPacket("missing handshake parameter"))?;
    BASE64
        .decode(field)
        .map_err(|_| WireError::InvalidPacket("invalid base64 handshake parameter"))
}

async fn send_handshake_datagram(socket: &UdpSocket, datagram: &[u8]) -> Result<(), WireError> {
    match socket.send(datagram).await {
        Ok(_) => Ok(()),
        Err(err) if WireError::is_transient_datagram_io(&err) => Ok(()),
        Err(err) => Err(WireError::Io(err)),
    }
}

async fn solve_puzzle_bounded(
    x: [u8; 64],
    n: [u8; 64],
    level: u32,
    deadline: Instant,
) -> Result<[u8; 64], WireError> {
    let now = Instant::now();
    if now >= deadline {
        return Err(WireError::Timeout);
    }
    let cancel = Arc::new(AtomicBool::new(false));
    let _guard = CancelOnDrop(Arc::clone(&cancel));
    let cancel_bg = Arc::clone(&cancel);
    let mut task = tokio::task::spawn_blocking(move || {
        solve_rsa_puzzle_until(&x, &n, level, || cancel_bg.load(Ordering::Acquire))
    });
    tokio::select! {
        res = &mut task => {
            match res {
                Ok(Ok(Some(solution))) => Ok(solution),
                Ok(Ok(None)) => Err(WireError::Timeout),
                Ok(Err(err)) => Err(err.into()),
                Err(_) => Err(WireError::Closed),
            }
        }
        _ = tokio::time::sleep_until(tokio::time::Instant::from_std(deadline)) => {
            cancel.store(true, Ordering::Release);
            Err(WireError::Timeout)
        }
    }
}

async fn verify_and_derive_modern_bounded(
    omega: Vec<u8>,
    license: Vec<u8>,
    proof: Vec<u8>,
    alpha: [u8; 10],
    beta: Vec<u8>,
    ek_priv: zeroize::Zeroizing<[u8; 32]>,
    deadline: Instant,
) -> Result<ts3_crypto::SecureChannelParameters, WireError> {
    let now = Instant::now();
    if now >= deadline {
        return Err(WireError::Timeout);
    }
    let mut task = tokio::task::spawn_blocking(move || {
        verify_server_proof(&omega, &license, &proof)?;
        crypto_init2(&license, &alpha, &beta, &ek_priv)
    });
    tokio::select! {
        res = &mut task => match res {
            Ok(Ok(params)) => Ok(params),
            Ok(Err(err)) => Err(err.into()),
            Err(_) => Err(WireError::Closed),
        },
        _ = tokio::time::sleep_until(tokio::time::Instant::from_std(deadline)) => {
            Err(WireError::Timeout)
        }
    }
}

const MAX_EARLY_COMMANDS: usize = 256;
const MAX_EARLY_COMMAND_METADATA_BYTES: usize = 1024 * 1024;
const MAX_EARLY_COMMAND_ROWS: usize = 4_096;

#[derive(Default)]
struct EarlyCommandBuffer {
    commands: Vec<ParsedCommand>,
    metadata_bytes: usize,
    rows: usize,
}

impl EarlyCommandBuffer {
    fn clear(&mut self) {
        self.commands.clear();
        self.metadata_bytes = 0;
        self.rows = 0;
    }

    fn push(&mut self, cmd: ParsedCommand) -> Result<(), WireError> {
        if self.commands.len() >= MAX_EARLY_COMMANDS {
            return Err(WireError::InvalidPacket(
                "too many commands before initserver",
            ));
        }
        let bytes = cmd.estimated_metadata_bytes();
        let rows = cmd.rows.len();
        if self.metadata_bytes.saturating_add(bytes) > MAX_EARLY_COMMAND_METADATA_BYTES {
            return Err(WireError::InvalidPacket(
                "too many command bytes before initserver",
            ));
        }
        if self.rows.saturating_add(rows) > MAX_EARLY_COMMAND_ROWS {
            return Err(WireError::InvalidPacket(
                "too many command rows before initserver",
            ));
        }
        self.metadata_bytes += bytes;
        self.rows += rows;
        self.commands.push(cmd);
        Ok(())
    }
}

pub(crate) async fn run_handshake(
    socket: &UdpSocket,
    codec: &mut WireCodec,
    config: &HandshakeConfig,
    identity: &LocalIdentity,
    deadline: Instant,
    generate_ephemeral: impl Fn() -> ([u8; 32], [u8; 32]),
) -> Result<(ParsedCommand, Vec<ParsedCommand>), WireError> {
    let mut random_a0 = [0u8; 4];
    rand::rngs::OsRng.fill_bytes(&mut random_a0);
    let mut alpha = [0u8; 10];
    rand::rngs::OsRng.fill_bytes(&mut alpha);

    let mut current_init_datagram = codec.encode_init1(&Init1Step::Step0 {
        timestamp: current_unix_secs(),
        random: random_a0,
    })?;
    send_handshake_datagram(socket, &current_init_datagram).await?;

    enum Stage {
        AwaitStep1,
        AwaitStep3,
        AwaitInitIvExpand,
        AwaitInitServer {
            pending_acks: BTreeMap<(PacketType, u16), (Vec<u8>, Instant)>,
            deferred_clientinit: Option<(Vec<EncodedReliableFragment>, Instant)>,
        },
    }

    let mut stage = Stage::AwaitStep1;
    let mut last_init_sent = Instant::now();
    let mut recv_buf = receive_buffer(MAX_STANDARD_DATAGRAM);
    let mut early_commands = EarlyCommandBuffer::default();

    loop {
        let now = Instant::now();
        if now >= deadline {
            return Err(WireError::Timeout);
        }

        // Check periodic retries on every iteration so frequent incoming datagrams
        // cannot starve retransmission of dropped handshake packets.
        match &mut stage {
            Stage::AwaitStep1 | Stage::AwaitStep3 | Stage::AwaitInitIvExpand => {
                if now.duration_since(last_init_sent) >= INIT_STEP_RETRY_INTERVAL {
                    send_handshake_datagram(socket, &current_init_datagram).await?;
                    last_init_sent = Instant::now();
                }
            }
            Stage::AwaitInitServer {
                pending_acks,
                deferred_clientinit,
            } => {
                if let Some((frags, send_after)) = deferred_clientinit.as_ref() {
                    if now >= *send_after {
                        let frags = frags.clone();
                        *deferred_clientinit = None;
                        for frag in frags {
                            send_handshake_datagram(socket, &frag.datagram).await?;
                            pending_acks.insert(
                                (frag.packet_type, frag.packet_id),
                                (frag.datagram, Instant::now()),
                            );
                        }
                    }
                }
                for (dg, sent_at) in pending_acks.values_mut() {
                    if now.duration_since(*sent_at) >= COMMAND_RESEND_INTERVAL {
                        send_handshake_datagram(socket, dg).await?;
                        *sent_at = Instant::now();
                    }
                }
            }
        }

        let now = Instant::now();
        if now >= deadline {
            return Err(WireError::Timeout);
        }
        let next_retry = match &stage {
            Stage::AwaitStep1 | Stage::AwaitStep3 | Stage::AwaitInitIvExpand => {
                last_init_sent + INIT_STEP_RETRY_INTERVAL
            }
            Stage::AwaitInitServer {
                pending_acks,
                deferred_clientinit,
            } => {
                let resend_at = pending_acks
                    .values()
                    .map(|(_, sent_at)| *sent_at + COMMAND_RESEND_INTERVAL)
                    .min()
                    .unwrap_or(deadline);
                match deferred_clientinit {
                    Some((_, send_after)) => resend_at.min(*send_after),
                    None => resend_at,
                }
            }
        };
        let wait = deadline
            .min(next_retry)
            .saturating_duration_since(now)
            .min(Duration::from_millis(100));

        match tokio::time::timeout(wait, socket.recv(&mut recv_buf)).await {
            Ok(Ok(len)) if len > MAX_STANDARD_DATAGRAM => continue,
            Ok(Ok(len)) => {
                let decoded = match codec.decode_server_datagram(&recv_buf[..len]) {
                    Ok(pkt) => pkt,
                    Err(_) => continue,
                };
                match decoded {
                    DecodedServerPacket::Init1(step) => match (&mut stage, *step) {
                        (
                            Stage::AwaitStep1,
                            Init1Step::Step1 {
                                server_stuff,
                                a0_reversed,
                            },
                        ) => {
                            if a0_reversed
                                != [random_a0[3], random_a0[2], random_a0[1], random_a0[0]]
                            {
                                continue;
                            }
                            current_init_datagram = codec.encode_init1(&Init1Step::Step2 {
                                server_stuff,
                                a0_reversed,
                            })?;
                            send_handshake_datagram(socket, &current_init_datagram).await?;
                            last_init_sent = Instant::now();
                            stage = Stage::AwaitStep3;
                        }
                        (
                            Stage::AwaitStep3,
                            Init1Step::Step3 {
                                x,
                                n,
                                level,
                                server_stuff,
                            },
                        ) => {
                            let y = solve_puzzle_bounded(x, n, level, deadline).await?;
                            let client_iv_cmd =
                                build_clientinitiv(&alpha, identity, config.remote_addr.ip());
                            current_init_datagram = codec.encode_init1(&Init1Step::Step4 {
                                x,
                                n,
                                level,
                                server_stuff,
                                y,
                                client_iv_command: client_iv_cmd.encode().into_bytes(),
                            })?;
                            send_handshake_datagram(socket, &current_init_datagram).await?;
                            last_init_sent = Instant::now();
                            stage = Stage::AwaitInitIvExpand;
                        }
                        (
                            Stage::AwaitStep1 | Stage::AwaitStep3 | Stage::AwaitInitIvExpand,
                            Init1Step::Step127,
                        ) => {
                            *codec = WireCodec::new();
                            early_commands.clear();
                            let backoff = Duration::from_millis(250)
                                .min(deadline.saturating_duration_since(Instant::now()));
                            if backoff.is_zero() {
                                return Err(WireError::Timeout);
                            }
                            tokio::time::sleep(backoff).await;
                            if Instant::now() >= deadline {
                                return Err(WireError::Timeout);
                            }
                            rand::rngs::OsRng.fill_bytes(&mut random_a0);
                            rand::rngs::OsRng.fill_bytes(&mut alpha);
                            current_init_datagram = codec.encode_init1(&Init1Step::Step0 {
                                timestamp: current_unix_secs(),
                                random: random_a0,
                            })?;
                            send_handshake_datagram(socket, &current_init_datagram).await?;
                            last_init_sent = Instant::now();
                            stage = Stage::AwaitStep1;
                        }
                        _ => {}
                    },
                    DecodedServerPacket::Command {
                        packet_type,
                        ack_packet_id,
                        commands,
                    } => {
                        let ack_dg = codec
                            .encode_ack(ack_packet_id, packet_type == PacketType::CommandLow)?;
                        send_handshake_datagram(socket, &ack_dg).await?;

                        let mut commands = commands.into_iter();
                        while let Some(cmd) = commands.next() {
                            if cmd.name.eq_ignore_ascii_case("error") {
                                if let Some(row) = cmd.first_row() {
                                    let err_id = row.get_i32("id").unwrap_or(-1);
                                    if err_id != 0 {
                                        return Err(parse_server_rejection(err_id, row));
                                    }
                                } else {
                                    return Err(WireError::ServerRejected {
                                        error_id: -1,
                                        message: "handshake rejected".to_string(),
                                        extra_message: None,
                                        retry_after_seconds: None,
                                    });
                                }
                                continue;
                            }

                            match &mut stage {
                                Stage::AwaitInitIvExpand
                                    if cmd.name.eq_ignore_ascii_case("initivexpand") =>
                                {
                                    let row = cmd
                                        .first_row()
                                        .ok_or(WireError::InvalidPacket("empty initivexpand"))?;
                                    let srv_alpha: [u8; 10] =
                                        decode_field(row, "alpha")?.try_into().map_err(|_| {
                                            WireError::InvalidPacket("alpha != 10 bytes")
                                        })?;
                                    let beta = decode_field(row, "beta")?;
                                    let omega = decode_field(row, "omega")?;

                                    let params =
                                        crypto_init_legacy(&srv_alpha, &beta, &omega, identity)?;
                                    codec.set_secure_parameters(params);

                                    let mut pending_acks = BTreeMap::new();
                                    let clientinit = build_clientinit(config, identity);
                                    for frag in codec.encode_command(&clientinit, false)? {
                                        send_handshake_datagram(socket, &frag.datagram).await?;
                                        pending_acks.insert(
                                            (frag.packet_type, frag.packet_id),
                                            (frag.datagram, Instant::now()),
                                        );
                                    }
                                    stage = Stage::AwaitInitServer {
                                        pending_acks,
                                        deferred_clientinit: None,
                                    };
                                }
                                Stage::AwaitInitIvExpand
                                    if cmd.name.eq_ignore_ascii_case("initivexpand2") =>
                                {
                                    let row = cmd
                                        .first_row()
                                        .ok_or(WireError::InvalidPacket("empty initivexpand2"))?;
                                    if row.get("ot") != Some("1") {
                                        return Err(WireError::Protocol(
                                            "initivexpand2 ot != 1".into(),
                                        ));
                                    }
                                    let license = decode_field(row, "l")?;
                                    let beta = decode_field(row, "beta")?;
                                    let omega = decode_field(row, "omega")?;
                                    let proof = decode_field(row, "proof")?;

                                    let (ek_pub, ek_priv) = generate_ephemeral();
                                    let ek_priv = zeroize::Zeroizing::new(ek_priv);
                                    let params = verify_and_derive_modern_bounded(
                                        omega,
                                        license,
                                        proof,
                                        alpha,
                                        beta.clone(),
                                        ek_priv,
                                        deadline,
                                    )
                                    .await?;

                                    let client_proof =
                                        generate_client_ek_proof(&ek_pub, &beta, identity)?;
                                    let clientek = OutgoingCommand::new("clientek")
                                        .param("ek", BASE64.encode(ek_pub))
                                        .param("proof", BASE64.encode(client_proof));

                                    // `clientek` MUST be encrypted under InitPacketTransformation.
                                    let mut pending_acks = BTreeMap::new();
                                    for frag in codec.encode_command(&clientek, false)? {
                                        send_handshake_datagram(socket, &frag.datagram).await?;
                                        pending_acks.insert(
                                            (frag.packet_type, frag.packet_id),
                                            (frag.datagram, Instant::now()),
                                        );
                                    }

                                    // Switch to session encryption and pre-encode `clientinit` so
                                    // packet IDs stay sequential, then give `clientek` a brief ACK
                                    // window before transmitting `clientinit` to prevent reordering.
                                    codec.set_secure_parameters(params);

                                    let clientinit = build_clientinit(config, identity);
                                    let clientinit_frags =
                                        codec.encode_command(&clientinit, false)?;
                                    stage = Stage::AwaitInitServer {
                                        pending_acks,
                                        deferred_clientinit: Some((
                                            clientinit_frags,
                                            Instant::now() + CLIENTEK_ACK_GRACE,
                                        )),
                                    };
                                }
                                Stage::AwaitInitServer { .. } => {
                                    if cmd.name.eq_ignore_ascii_case("initserver") {
                                        codec.clear_handshake_fallback();
                                        // Reassembly can release the login and several notifications at once.
                                        // Budget every remaining command in the same batch before returning.
                                        for extra in commands {
                                            early_commands.push(extra)?;
                                        }
                                        return Ok((cmd, early_commands.commands));
                                    }
                                    early_commands.push(cmd)?;
                                }
                                _ => {}
                            }
                        }
                    }
                    DecodedServerPacket::Ack {
                        low_priority,
                        acked_packet_id,
                    } => {
                        if let Stage::AwaitInitServer {
                            pending_acks,
                            deferred_clientinit,
                        } = &mut stage
                        {
                            let pt = if low_priority {
                                PacketType::CommandLow
                            } else {
                                PacketType::Command
                            };
                            pending_acks.remove(&(pt, acked_packet_id));
                            if pending_acks.is_empty() {
                                if let Some((frags, _)) = deferred_clientinit.take() {
                                    for frag in frags {
                                        send_handshake_datagram(socket, &frag.datagram).await?;
                                        pending_acks.insert(
                                            (frag.packet_type, frag.packet_id),
                                            (frag.datagram, Instant::now()),
                                        );
                                    }
                                }
                            }
                        }
                    }
                    DecodedServerPacket::Ping { packet_id } => {
                        let pong = codec.encode_pong(packet_id);
                        let _ = send_handshake_datagram(socket, &pong).await;
                    }
                    _ => {}
                }
            }
            Ok(Err(io_err)) => {
                if WireError::is_transient_datagram_io(&io_err) {
                    let backoff = HANDSHAKE_TRANSIENT_BACKOFF
                        .min(deadline.saturating_duration_since(Instant::now()));
                    if !backoff.is_zero() {
                        tokio::time::sleep(backoff).await;
                    }
                } else {
                    return Err(WireError::Io(io_err));
                }
            }
            Err(_) => {}
        }
    }
}

fn parse_server_rejection(error_id: i32, row: &CommandRow) -> WireError {
    let message = row.get("msg").unwrap_or("handshake rejected").to_string();
    let extra_message = row
        .get("extra_msg")
        .or_else(|| row.get("reasonmsg"))
        .filter(|value| !value.trim().is_empty())
        .map(str::to_string);
    let retry_after_seconds = row
        .get_u32("bantime")
        .filter(|&secs| secs > 0)
        .or_else(|| extra_message.as_deref().and_then(parse_retry_after_seconds))
        .or_else(|| parse_retry_after_seconds(&message));
    WireError::ServerRejected {
        error_id,
        message,
        extra_message,
        retry_after_seconds,
    }
}

fn parse_retry_after_seconds(text: &str) -> Option<u32> {
    let lower = text.to_ascii_lowercase();
    let marker = "retry in ";
    let idx = lower.find(marker)?;
    let rest = lower[idx + marker.len()..].trim_start();
    let digits: String = rest.chars().take_while(|c| c.is_ascii_digit()).collect();
    if digits.is_empty() {
        return None;
    }
    let after = rest[digits.len()..].trim_start();
    if !after.is_empty() && !after.starts_with("sec") {
        return None;
    }
    digits.parse::<u32>().ok().filter(|&secs| secs > 0)
}

fn build_clientinitiv(
    alpha: &[u8; 10],
    identity: &LocalIdentity,
    remote_ip: IpAddr,
) -> OutgoingCommand {
    OutgoingCommand::new("clientinitiv")
        .param("alpha", BASE64.encode(alpha))
        .param("omega", identity.public_key_base64())
        .param("ot", "1")
        .param("ip", remote_ip.to_string())
}

fn build_clientinit(config: &HandshakeConfig, identity: &LocalIdentity) -> OutgoingCommand {
    let pw_hash = if config.server_password.is_empty() {
        String::new()
    } else {
        hash_password(&config.server_password)
    };
    let ch_pw_hash = if config.default_channel_password.is_empty() {
        String::new()
    } else {
        hash_password(&config.default_channel_password)
    };
    OutgoingCommand::new("clientinit")
        .param("client_nickname", &config.nickname)
        .param("client_version", &config.client_version)
        .param("client_platform", &config.client_platform)
        .param("client_version_sign", &config.client_version_sign)
        .param("client_input_hardware", "1")
        .param("client_output_hardware", "1")
        .param("client_default_channel", &config.default_channel)
        .param("client_default_channel_password", ch_pw_hash)
        .param("client_server_password", pw_hash)
        .param("client_nickname_phonetic", "")
        .param("client_meta_data", "")
        .param("client_default_token", "")
        .param("client_key_offset", identity.key_offset().to_string())
        .param("hwid", &config.hwid)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn command(rows: usize, value_bytes: usize) -> ParsedCommand {
        let params = if value_bytes == 0 {
            "k=v".to_string()
        } else {
            format!("k={}", "x".repeat(value_bytes))
        };
        let raw = std::iter::repeat_n(params.as_str(), rows)
            .collect::<Vec<_>>()
            .join("|");
        ParsedCommand::parse(&format!("notifytest {raw}")).unwrap()
    }

    #[test]
    fn early_command_buffer_enforces_count_bytes_and_rows() {
        let mut by_count = EarlyCommandBuffer::default();
        for _ in 0..MAX_EARLY_COMMANDS {
            by_count.push(command(1, 0)).unwrap();
        }
        assert!(by_count.push(command(1, 0)).is_err());

        let mut by_rows = EarlyCommandBuffer::default();
        for _ in 0..4 {
            by_rows.push(command(1_000, 0)).unwrap();
        }
        assert!(by_rows.push(command(100, 0)).is_err());

        let mut by_bytes = EarlyCommandBuffer::default();
        let mut pushed = 0usize;
        while by_bytes.push(command(1, 64 * 1024)).is_ok() {
            pushed += 1;
            assert!(pushed <= MAX_EARLY_COMMANDS);
        }
        assert!(pushed >= 1);
        assert!(by_bytes.metadata_bytes <= MAX_EARLY_COMMAND_METADATA_BYTES);

        by_bytes.clear();
        assert!(by_bytes.push(command(1, 0)).is_ok());
    }
}
