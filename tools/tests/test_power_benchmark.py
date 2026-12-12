import importlib.util
from pathlib import Path
import sys
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "run-power-benchmark.py"
SPEC = importlib.util.spec_from_file_location("run_power_benchmark", SCRIPT)
MODULE = importlib.util.module_from_spec(SPEC)
assert SPEC and SPEC.loader
sys.modules[SPEC.name] = MODULE
SPEC.loader.exec_module(MODULE)


class PowerBenchmarkParsersTest(unittest.TestCase):
    def test_parse_battery_dump_reads_charging_and_charge_counter(self):
        sample = """
        Current Battery Service state:
          AC powered: false
          USB powered: false
          Wireless powered: false
          Charge counter: 3648000
          level: 84
          temperature: 312
        """
        bat = MODULE.parse_battery_dump(sample)
        self.assertFalse(bat.is_charging)
        self.assertEqual(3648000, bat.charge_counter_uah)
        self.assertEqual(84, bat.level)
        self.assertEqual(312, bat.temperature_tenth_c)

    def test_parse_proc_stat_handles_spaces_and_parentheses_in_thread_name(self):
        line = "12345 (TS3J AudioThread) S 1 2 3 4 5 6 7 8 9 10 42 18 0 0 20 0"
        comm, utime, stime = MODULE.parse_proc_stat(line)
        self.assertEqual("TS3J AudioThread", comm)
        self.assertEqual(42, utime)
        self.assertEqual(18, stime)

    def test_parse_thread_dump_and_compute_round_metrics(self):
        before_raw = "\n".join(
            [
                "PID=5000",
                "PROC_STAT=5000 (app.perfqa) S 1 2 3 4 5 6 7 8 9 10 100 50 0 0 20 0",
                "TID_STAT=5010 5010 (TS3J AudioThrea) S 1 2 3 4 5 6 7 8 9 10 10 5 0 0 20 0",
                "TID_STATUS=5010",
                "voluntary_ctxt_switches:\t100",
                "nonvoluntary_ctxt_switches:\t2",
                "END_STATUS",
            ]
        )
        after_raw = "\n".join(
            [
                "PID=5000",
                "PROC_STAT=5000 (app.perfqa) S 1 2 3 4 5 6 7 8 9 10 140 60 0 0 20 0",
                "TID_STAT=5010 5010 (TS3J AudioThrea) S 1 2 3 4 5 6 7 8 9 10 25 10 0 0 20 0",
                "TID_STATUS=5010",
                "voluntary_ctxt_switches:\t90100",
                "nonvoluntary_ctxt_switches:\t5",
                "END_STATUS",
            ]
        )
        before_proc = MODULE.parse_thread_dump(before_raw)
        after_proc = MODULE.parse_thread_dump(after_raw)
        before_bat = MODULE.BatterySnapshot(False, False, False, 80, 3_500_000, 310)
        after_bat = MODULE.BatterySnapshot(False, False, False, 79, 3_460_000, 305)

        metrics = MODULE.compute_round_metrics(before_bat, after_bat, before_proc, after_proc, duration_seconds=1800.0)
        self.assertEqual(500.0, metrics["process_cpu_ms"])
        self.assertEqual(200.0, metrics["audio_thread_cpu_ms"])
        self.assertEqual(90000, metrics["audio_thread_voluntary_switches"])
        self.assertEqual(40_000, metrics["charge_delta_uah"])
        self.assertEqual(80.0, metrics["drain_mah_per_hour"])

    def test_compute_round_metrics_rejects_restarted_pid(self):
        before_proc = MODULE.ProcessSnapshot(100, 0, 0, {})
        after_proc = MODULE.ProcessSnapshot(200, 0, 0, {})
        bat = MODULE.BatterySnapshot(False, False, False, 80, 3_500_000, 310)
        with self.assertRaises(RuntimeError):
            MODULE.compute_round_metrics(bat, bat, before_proc, after_proc, 60.0)

    def test_find_button_center_matches_localized_connect_button(self):
        xml = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
        <hierarchy rotation="0">
          <node text="取消" bounds="[100,200][300,280]" />
          <node text="连接" bounds="[400,200][600,280]" />
        </hierarchy>"""
        self.assertEqual((500, 240), MODULE.find_button_center(xml, MODULE.CONNECT_BUTTON_LABELS))

    def test_render_markdown_report_formats_summary_table(self):
        report = MODULE.render_markdown_report(
            [
                {
                    "round": 1,
                    "label": "baseline",
                    "metrics": {
                        "duration_seconds": 1800.0,
                        "process_cpu_ms": 850.0,
                        "audio_thread_cpu_ms": 320.0,
                        "audio_thread_voluntary_switches": 90012,
                        "charge_delta_uah": 45000,
                        "drain_mah_per_hour": 90.0,
                        "temp_start_c": 31.0,
                        "temp_end_c": 30.2,
                    },
                }
            ]
        )
        self.assertIn("`baseline`", report)
        self.assertIn("90012", report)
        self.assertIn("90.0 mAh/h", report)


if __name__ == "__main__":
    unittest.main()
