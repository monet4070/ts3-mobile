"""Automated wireless-ADB A/B/A lock-screen power benchmark for TS3 Mobile Performance QA."""

from __future__ import annotations

import argparse
from dataclasses import asdict, dataclass
import datetime as dt
import hashlib
import json
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

DEFAULT_PACKAGE = "io.github.ts3mobile.app.perfqa"
DEFAULT_INVITE_SCHEME = "ts3server-perfqa"
CONNECT_BUTTON_LABELS = ("Connect", "连接", "Listen only", "仅收听", "先收听")
SKIP_DIALOG_LABELS = ("Listen only", "仅收听", "先收听", "Skip", "跳过", "Not now", "暂不", "以后再说")


@dataclass(frozen=True)
class BatterySnapshot:
    ac_powered: bool
    usb_powered: bool
    wireless_powered: bool
    level: int | None
    charge_counter_uah: int | None
    temperature_tenth_c: int | None

    @property
    def is_charging(self) -> bool:
        return self.ac_powered or self.usb_powered or self.wireless_powered


@dataclass(frozen=True)
class ThreadSample:
    tid: int
    comm: str
    utime_ticks: int
    stime_ticks: int
    voluntary_ctxt_switches: int
    nonvoluntary_ctxt_switches: int

    @property
    def total_ticks(self) -> int:
        return self.utime_ticks + self.stime_ticks


@dataclass(frozen=True)
class ProcessSnapshot:
    pid: int
    utime_ticks: int
    stime_ticks: int
    threads: dict[int, ThreadSample]

    @property
    def total_ticks(self) -> int:
        return self.utime_ticks + self.stime_ticks


def parse_battery_dump(text: str) -> BatterySnapshot:
    def bool_field(name: str) -> bool:
        match = re.search(rf"^\s*{re.escape(name)}:\s*(true|false)\s*$", text, re.MULTILINE | re.IGNORECASE)
        return bool(match and match.group(1).lower() == "true")

    def int_field(name: str) -> int | None:
        match = re.search(rf"^\s*{re.escape(name)}:\s*(-?\d+)\s*$", text, re.MULTILINE | re.IGNORECASE)
        return int(match.group(1)) if match else None

    return BatterySnapshot(
        ac_powered=bool_field("AC powered"),
        usb_powered=bool_field("USB powered"),
        wireless_powered=bool_field("Wireless powered"),
        level=int_field("level"),
        charge_counter_uah=int_field("Charge counter"),
        temperature_tenth_c=int_field("temperature"),
    )


def parse_proc_stat(text: str) -> tuple[str, int, int]:
    """Parse /proc/<pid>/stat or /proc/<pid>/task/<tid>/stat safely when comm has spaces."""
    start = text.find("(")
    end = text.rfind(")")
    if start < 0 or end <= start:
        raise ValueError(f"Unparseable /proc stat line: {text!r}")
    comm = text[start + 1 : end]
    fields = text[end + 2 :].split()
    # After ') ', field 0 is state (field 3 in proc(5)); utime is field 14 -> index 11, stime is field 15 -> index 12.
    if len(fields) < 13:
        raise ValueError(f"Too few fields in /proc stat line: {text!r}")
    return comm, int(fields[11]), int(fields[12])


def parse_proc_status_switches(text: str) -> tuple[int, int]:
    vol = 0
    nonvol = 0
    for line in text.splitlines():
        if line.startswith("voluntary_ctxt_switches:"):
            vol = int(line.split(":", 1)[1].strip())
        elif line.startswith("nonvoluntary_ctxt_switches:"):
            nonvol = int(line.split(":", 1)[1].strip())
    return vol, nonvol


def parse_thread_dump(raw: str) -> ProcessSnapshot:
    pid: int | None = None
    proc_utime = 0
    proc_stime = 0
    threads: dict[int, ThreadSample] = {}
    current_tid: int | None = None
    stat_by_tid: dict[int, tuple[str, int, int]] = {}
    status_lines: dict[int, list[str]] = {}
    mode = ""
    for line in raw.splitlines():
        if line.startswith("PID="):
            pid = int(line.split("=", 1)[1].strip())
        elif line.startswith("PROC_STAT="):
            _, proc_utime, proc_stime = parse_proc_stat(line.split("=", 1)[1].strip())
        elif line.startswith("TID_STAT="):
            rest = line.split("=", 1)[1].strip()
            tid_str, stat_text = rest.split(" ", 1)
            tid = int(tid_str)
            stat_by_tid[tid] = parse_proc_stat(stat_text)
        elif line.startswith("TID_STATUS="):
            current_tid = int(line.split("=", 1)[1].strip())
            status_lines[current_tid] = []
            mode = "status"
        elif line == "END_STATUS":
            current_tid = None
            mode = ""
        elif mode == "status" and current_tid is not None:
            status_lines[current_tid].append(line)

    if pid is None:
        raise ValueError("Missing PID in process dump")
    for tid, (comm, utime, stime) in stat_by_tid.items():
        vol, nonvol = parse_proc_status_switches("\n".join(status_lines.get(tid, ())))
        threads[tid] = ThreadSample(tid, comm, utime, stime, vol, nonvol)
    return ProcessSnapshot(pid=pid, utime_ticks=proc_utime, stime_ticks=proc_stime, threads=threads)


def parse_batterystats_summary(text: str) -> dict[str, str | float | int | None]:
    def find(pattern: str) -> str | None:
        match = re.search(pattern, text, re.MULTILINE)
        return match.group(1).strip() if match else None

    power_str = find(r"Estimated power use.*?\n(?:.*\n)*?.*Uid\s+\S+:\s+([0-9.]+)")
    if power_str is None:
        power_str = find(r"^\s*Uid\s+\S+:\s+([0-9.]+)\s*\(")
    return {
        "cpu_line": find(r"^\s*Total cpu time:\s*(.+)$"),
        "wakelock_line": find(r"^\s*Total wake lock:\s*(.+)$"),
        "wifi_line": find(r"^\s*Wi-Fi network:\s*(.+)$"),
        "estimated_uid_mah": float(power_str) if power_str else None,
    }


def find_button_center(xml_text: str, labels: tuple[str, ...]) -> tuple[int, int] | None:
    root = ET.fromstring(xml_text)
    lowered = {label.lower() for label in labels}
    for node in root.iter("node"):
        text = (node.attrib.get("text") or "").strip()
        desc = (node.attrib.get("content-desc") or "").strip()
        if text.lower() in lowered or desc.lower() in lowered:
            bounds = node.attrib.get("bounds", "")
            match = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
            if match:
                x1, y1, x2, y2 = (int(v) for v in match.groups())
                return (x1 + x2) // 2, (y1 + y2) // 2
    return None


def compute_round_metrics(
    before_bat: BatterySnapshot,
    after_bat: BatterySnapshot,
    before_proc: ProcessSnapshot,
    after_proc: ProcessSnapshot,
    duration_seconds: float,
    clk_tck: int = 100,
) -> dict[str, object]:
    if before_proc.pid != after_proc.pid:
        raise RuntimeError(f"Process restarted during sleep: pid {before_proc.pid} -> {after_proc.pid}")
    ticks_to_ms = 1000.0 / clk_tck
    proc_cpu_ms = round((after_proc.total_ticks - before_proc.total_ticks) * ticks_to_ms, 1)

    thread_deltas: list[dict[str, object]] = []
    audio_cpu_ms = 0.0
    audio_vol_switches = 0
    for tid, after_t in after_proc.threads.items():
        before_t = before_proc.threads.get(tid)
        d_ticks = after_t.total_ticks - (before_t.total_ticks if before_t else 0)
        d_vol = after_t.voluntary_ctxt_switches - (before_t.voluntary_ctxt_switches if before_t else 0)
        d_nonvol = after_t.nonvoluntary_ctxt_switches - (before_t.nonvoluntary_ctxt_switches if before_t else 0)
        cpu_ms = round(d_ticks * ticks_to_ms, 1)
        if "AudioThrea" in after_t.comm:
            audio_cpu_ms += cpu_ms
            audio_vol_switches += d_vol
        thread_deltas.append(
            {
                "tid": tid,
                "comm": after_t.comm,
                "cpu_ms": cpu_ms,
                "voluntary_switches": d_vol,
                "nonvoluntary_switches": d_nonvol,
            }
        )
    thread_deltas.sort(key=lambda item: (item["voluntary_switches"], item["cpu_ms"]), reverse=True)

    charge_delta_uah: int | None = None
    drain_mah_per_hour: float | None = None
    if before_bat.charge_counter_uah is not None and after_bat.charge_counter_uah is not None:
        charge_delta_uah = before_bat.charge_counter_uah - after_bat.charge_counter_uah
        if duration_seconds > 0:
            drain_mah_per_hour = round((charge_delta_uah / 1000.0) * (3600.0 / duration_seconds), 2)

    temp_start_c = before_bat.temperature_tenth_c / 10.0 if before_bat.temperature_tenth_c is not None else None
    temp_end_c = after_bat.temperature_tenth_c / 10.0 if after_bat.temperature_tenth_c is not None else None

    return {
        "pid": after_proc.pid,
        "duration_seconds": round(duration_seconds, 1),
        "process_cpu_ms": proc_cpu_ms,
        "audio_thread_cpu_ms": round(audio_cpu_ms, 1),
        "audio_thread_voluntary_switches": audio_vol_switches,
        "charge_delta_uah": charge_delta_uah,
        "drain_mah_per_hour": drain_mah_per_hour,
        "level_start": before_bat.level,
        "level_end": after_bat.level,
        "temp_start_c": temp_start_c,
        "temp_end_c": temp_end_c,
        "top_threads": thread_deltas[:8],
    }


def render_markdown_report(rounds: list[dict[str, object]]) -> str:
    lines = [
        "# TS3 Mobile Lock-Screen Power Benchmark",
        "",
        "| Round | Variant | Duration | Process CPU | `TS3J AudioThread` CPU | `TS3J AudioThread` Wakeups | Charge Delta | Drain Rate | Temp (°C) |",
        "| :---: | :--- | ---: | ---: | ---: | ---: | ---: | ---: | :---: |",
    ]
    for item in rounds:
        m = item["metrics"]
        charge = f"{m['charge_delta_uah'] / 1000.0:.2f} mAh" if m["charge_delta_uah"] is not None else "n/a"
        rate = f"{m['drain_mah_per_hour']:.1f} mAh/h" if m["drain_mah_per_hour"] is not None else "n/a"
        temp = f"{m['temp_start_c']:.1f} → {m['temp_end_c']:.1f}" if m["temp_start_c"] is not None else "n/a"
        lines.append(
            f"| {item['round']} | `{item['label']}` | {m['duration_seconds']:.0f}s "
            f"| {m['process_cpu_ms']:.1f} ms | {m['audio_thread_cpu_ms']:.1f} ms "
            f"| {m['audio_thread_voluntary_switches']} | {charge} | {rate} | {temp} |"
        )
    lines.append("")
    return "\n".join(lines)


class AdbClient:
    def __init__(self, adb_bin: str, serial: str):
        self.adb_bin = adb_bin
        self.serial = serial

    def run(self, *args: str, check: bool = True, timeout: int = 60) -> str:
        cmd = [self.adb_bin, "-s", self.serial, *args]
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, check=False)
        if check and proc.returncode != 0:
            raise RuntimeError(f"ADB command failed ({proc.returncode}): {' '.join(cmd)}\n{proc.stderr.strip()}")
        return proc.stdout

    def shell(self, script: str, check: bool = True, timeout: int = 60) -> str:
        return self.run("shell", script, check=check, timeout=timeout)


def snapshot_process(adb: AdbClient, package: str) -> ProcessSnapshot:
    script = (
        f"P=$(pidof {package} | awk '{{print $1}}'); "
        "if [ -z \"$P\" ]; then echo NO_PID; exit 1; fi; "
        "echo PID=$P; "
        "echo PROC_STAT=$(cat /proc/$P/stat); "
        "for t in /proc/$P/task/*; do "
        "  tid=${t##*/}; "
        "  if [ -r \"$t/stat\" ]; then echo \"TID_STAT=$tid $(cat $t/stat)\"; fi; "
        "  if [ -r \"$t/status\" ]; then echo \"TID_STATUS=$tid\"; grep -E '^(voluntary|nonvoluntary)_ctxt_switches:' \"$t/status\"; echo END_STATUS; fi; "
        "done"
    )
    return parse_thread_dump(adb.shell(script))


def dump_ui_xml(adb: AdbClient) -> str:
    adb.shell("uiautomator dump /sdcard/ts3_power_ui.xml >/dev/null 2>&1 || true", check=False)
    return adb.shell("cat /sdcard/ts3_power_ui.xml 2>/dev/null || true", check=False)


def ensure_screen_unlocked(adb: AdbClient) -> None:
    adb.shell("input keyevent KEYCODE_WAKEUP", check=False)
    adb.shell("wm dismiss-keyguard", check=False)
    time.sleep(1.0)
    win = adb.shell("dumpsys window | grep -E 'mShowingLockscreen|isStatusBarKeyguard|mDreamingLockscreen' || true", check=False)
    if "mShowingLockscreen=true" in win or "isStatusBarKeyguard=true" in win:
        print("Phone lock screen is active. Please unlock the phone screen to continue...", flush=True)
        for _ in range(120):
            time.sleep(1.0)
            win = adb.shell("dumpsys window | grep -E 'mShowingLockscreen|isStatusBarKeyguard' || true", check=False)
            if "mShowingLockscreen=true" not in win and "isStatusBarKeyguard=true" not in win:
                return
        raise RuntimeError("Timed out waiting for phone unlock")


def connect_via_invite(adb: AdbClient, package: str, scheme: str, host: str, port: int) -> ProcessSnapshot:
    ensure_screen_unlocked(adb)
    adb.shell(f"am force-stop {package}")
    time.sleep(1.0)
    uri = f"{scheme}://{host}:{port}?nickname=PowerQA"
    adb.shell(f"am start -a android.intent.action.VIEW -d '{uri}' {package}")
    deadline = time.monotonic() + 45.0
    while time.monotonic() < deadline:
        time.sleep(1.5)
        try:
            snap = snapshot_process(adb, package)
            if any("TS3J" in t.comm for t in snap.threads.values()):
                return snap
        except Exception:
            pass
        xml = dump_ui_xml(adb)
        if xml.startswith("<?xml") or "<hierarchy" in xml:
            pos = find_button_center(xml, CONNECT_BUTTON_LABELS) or find_button_center(xml, SKIP_DIALOG_LABELS)
            if pos is not None:
                adb.shell(f"input tap {pos[0]} {pos[1]}", check=False)
    raise RuntimeError("Timed out waiting for TS3j session threads to connect")


def start_disposable_ts3server(source_dir: Path, bind_ip: str, voice_port: int) -> tuple[subprocess.Popen, tempfile.TemporaryDirectory]:
    temp = tempfile.TemporaryDirectory(prefix="ts3-power-server-")
    work = Path(temp.name) / "server"
    shutil.copytree(source_dir, work, ignore=shutil.ignore_patterns("logs", "files", "ts3server.sqlitedb*"))
    (work / ".ts3server_license_accepted").write_text("accepted\n")
    (work / "query_ip_allowlist.txt").write_text("127.0.0.1\n::1\n")
    cmd = [
        str(work / "ts3server"),
        "license_accepted=1",
        f"voice_ip={bind_ip}",
        f"default_voice_port={voice_port}",
        f"filetransfer_ip={bind_ip}",
        "filetransfer_port=30033",
        "query_ip=127.0.0.1",
        "query_port=10011",
        "query_protocols=raw",
        "create_default_virtualserver=1",
        "logappend=0",
    ]
    proc = subprocess.Popen(cmd, cwd=work, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    deadline = time.monotonic() + 20.0
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            out = proc.stdout.read() if proc.stdout else ""
            temp.cleanup()
            raise RuntimeError(f"ts3server exited early:\n{out}")
        try:
            with socket.create_connection(("127.0.0.1", 10011), timeout=0.5):
                return proc, temp
        except OSError:
            time.sleep(0.3)
    proc.terminate()
    temp.cleanup()
    raise RuntimeError("Timed out waiting for local ts3server to start")


def sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def parse_apk_map(entries: list[str]) -> dict[str, Path]:
    result: dict[str, Path] = {}
    for entry in entries:
        if "=" not in entry:
            raise ValueError(f"Expected label=path for --apk, got {entry!r}")
        label, raw_path = entry.split("=", 1)
        path = Path(raw_path).resolve()
        if not path.is_file():
            raise FileNotFoundError(f"APK not found: {path}")
        result[label.strip()] = path
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Wireless ADB device serial, e.g. <phone-ip>:5555")
    parser.add_argument("--adb", default="adb", help="Path to adb binary")
    parser.add_argument("--host", required=True, help="TeamSpeak server IP reachable from the phone")
    parser.add_argument("--port", type=int, default=9987, help="TeamSpeak voice UDP port")
    parser.add_argument("--ts3server-dir", type=Path, help="Optional local teamspeak3-server_mac dir to run a clean temporary server")
    parser.add_argument("--apk", action="append", required=True, help="Variant APK as label=/path/to/app.apk")
    parser.add_argument("--sequence", default="baseline,candidate,baseline", help="Comma-separated A/B/A sequence of variant labels")
    parser.add_argument("--duration-seconds", type=int, default=1800, help="Lock-screen measurement duration per round")
    parser.add_argument("--cooldown-seconds", type=int, default=180, help="Cooldown pause between rounds")
    parser.add_argument("--settle-seconds", type=int, default=10, help="Post-connect settle window before measurement")
    parser.add_argument("--package", default=DEFAULT_PACKAGE, help="Target QA applicationId")
    parser.add_argument("--invite-scheme", default=DEFAULT_INVITE_SCHEME, help="Invite URI scheme for the QA build")
    parser.add_argument("--allow-powered", action="store_true", help="Allow running while USB/AC powered (dry-run only)")
    parser.add_argument("--out", type=Path, help="Output directory for JSON and Markdown reports")
    args = parser.parse_args(argv)

    apks = parse_apk_map(args.apk)
    sequence = [item.strip() for item in args.sequence.split(",") if item.strip()]
    for label in sequence:
        if label not in apks:
            raise ValueError(f"Sequence label {label!r} missing from --apk definitions")

    out_dir = args.out or Path(f"build/power-benchmark-{dt.datetime.now().strftime('%Y%m%d-%H%M%S')}")
    out_dir.mkdir(parents=True, exist_ok=True)
    adb = AdbClient(args.adb, args.serial)

    server_proc: subprocess.Popen | None = None
    server_temp: tempfile.TemporaryDirectory | None = None
    try:
        if args.ts3server_dir is not None:
            print(f"Starting temporary ts3server on {args.host}:{args.port}...", flush=True)
            server_proc, server_temp = start_disposable_ts3server(args.ts3server_dir.resolve(), args.host, args.port)

        rounds: list[dict[str, object]] = []
        for index, label in enumerate(sequence, start=1):
            apk = apks[label]
            print(f"\n=== Round {index}/{len(sequence)}: {label} ({apk.name}) ===", flush=True)
            bat_check = parse_battery_dump(adb.shell("dumpsys battery"))
            if bat_check.is_charging and not args.allow_powered:
                raise RuntimeError("Phone is still charging (AC/USB/Wireless). Unplug USB cable before power benchmarking.")

            print("Installing APK...", flush=True)
            adb.run("install", "-r", "-d", str(apk), timeout=120)
            adb.shell(f"dumpsys deviceidle whitelist +{args.package}", check=False)

            print("Connecting QA app to test server...", flush=True)
            connect_via_invite(adb, args.package, args.invite_scheme, args.host, args.port)
            print(f"Connected. Settling for {args.settle_seconds}s...", flush=True)
            time.sleep(args.settle_seconds)

            adb.shell("dumpsys batterystats --reset")
            before_bat = parse_battery_dump(adb.shell("dumpsys battery"))
            before_proc = snapshot_process(adb, args.package)
            started_at = time.monotonic()

            print(f"Turning screen off and sleeping silently for {args.duration_seconds}s...", flush=True)
            adb.shell("input keyevent KEYCODE_SLEEP")
            time.sleep(args.duration_seconds)

            elapsed = time.monotonic() - started_at
            after_bat = parse_battery_dump(adb.shell("dumpsys battery"))
            after_proc = snapshot_process(adb, args.package)
            bstats_raw = adb.shell(f"dumpsys batterystats {args.package}", check=False)
            bstats = parse_batterystats_summary(bstats_raw)

            metrics = compute_round_metrics(before_bat, after_bat, before_proc, after_proc, elapsed)
            record = {
                "round": index,
                "label": label,
                "apk_sha256": sha256_file(apk),
                "before_battery": asdict(before_bat),
                "after_battery": asdict(after_bat),
                "metrics": metrics,
                "batterystats": bstats,
            }
            rounds.append(record)
            (out_dir / f"round-{index:02d}-{label}.json").write_text(json.dumps(record, indent=2) + "\n")
            print(
                f"Round {index} ({label}): cpu={metrics['process_cpu_ms']}ms, "
                f"audioThread={metrics['audio_thread_cpu_ms']}ms / {metrics['audio_thread_voluntary_switches']} wakeups, "
                f"drain={metrics['drain_mah_per_hour']} mAh/h",
                flush=True,
            )

            adb.shell(f"am force-stop {args.package}")
            if index < len(sequence) and args.cooldown_seconds > 0:
                print(f"Cooling down for {args.cooldown_seconds}s...", flush=True)
                time.sleep(args.cooldown_seconds)

        report_md = render_markdown_report(rounds)
        (out_dir / "results.json").write_text(json.dumps(rounds, indent=2) + "\n")
        (out_dir / "SUMMARY.md").write_text(report_md)
        print("\n" + report_md, flush=True)
        print(f"Saved benchmark artifacts to {out_dir}", flush=True)
        return 0
    finally:
        if server_proc is not None:
            server_proc.terminate()
            try:
                server_proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                server_proc.kill()
        if server_temp is not None:
            server_temp.cleanup()


if __name__ == "__main__":
    sys.exit(main())
