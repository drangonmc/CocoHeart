import io
import json
from pathlib import Path
import struct
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from peak_reader import Monitor, PeakClient
from peak_trial import run
from player_trial import number


class InMemory:
    def __init__(self):
        self.blocks = []
        self.out = []

    def recv(self, limit):
        return self.blocks.pop(0)

    def sendall(self, data):
        self.out.append(data)


def heartbeat(value):
    return number(9) + number(45) + struct.pack(">q", value)


def user():
    sock = InMemory()
    client = PeakClient(sock, 25565, "CocoPeak000", 1000)
    client.state = "play"
    sock.out.clear()
    return client


class PeakReaderTest(unittest.TestCase):
    def test_partial_frame_never_blocks_other_actor(self):
        a, b = user(), user()
        a.connection.blocks.extend([heartbeat(15)[:3], heartbeat(15)[3:]])
        b.connection.blocks.append(heartbeat(21) + heartbeat(22))
        a.read_ready(None)
        self.assertEqual((a.frames, a.replies, len(a.buffer.data)), (0, 0, 3))
        b.read_ready(None)
        self.assertEqual((b.frames, b.replies, b.cycles), (2, 2, 1))
        a.read_ready(None)
        self.assertEqual((a.frames, a.replies, len(a.buffer.data)), (1, 1, 0))
        self.assertEqual(a.connection.out, [bytes([9, 28]) + struct.pack(">q", 15)])

    def test_original_and_buffered_keep_order(self):
        a, b = user(), user()
        frames = b"".join(heartbeat(i) for i in range(128))
        stream = io.BytesIO(frames)
        for _ in range(128):
            a.read_ready(stream)
        b.connection.blocks.append(frames)
        b.read_ready(None)
        self.assertEqual(a.connection.out, b.connection.out)
        self.assertEqual((a.cycles, b.cycles), (128, 1))
        b.connection.blocks.append(b"")
        self.assertRaises(EOFError, b.read_ready, None)

    def test_timeout_missing_measurements_and_clock_drift(self):
        client = user()
        client.connection.blocks.append(heartbeat(35))
        with patch("peak_reader.time.time_ns", return_value=1040_000_000):
            client.read_ready(None)
        obs = Monitor("buffered", True)
        obs.clients.append(client)
        log = ("PEAK_EPOCH 1000\nPEAK_ARRIVED 1\nPEAK_LINK i=0 sent=1 writes=1 replies=0 "
               "writeMax=6 roundTripMax=-1\nCocoPeak000 was kicked due to keepalive timeout!\n"
               "PEAK_EARLY_LEAVE i=0\n")
        stats = obs.report(log + "PEAK_EPOCH 1001")
        self.assertEqual(stats["clients"][0]["clientArrivalMaxMs"], 5)
        self.assertIsNone(stats["clients"][0]["server"]["roundTripMax"])
        self.assertEqual((stats["timeouts"], stats["earlyLeaves"]), ([0], [0]))
        self.assertFalse(stats["completed"])
        self.assertIsNone(obs.report(log)["clients"][0]["clientArrivalMaxMs"])
        self.assertIsNone(obs.report(log + "PEAK_EPOCH 1020")["clients"][0]["clientArrivalMaxMs"])
        self.assertRaises(ValueError, obs.report, log + log)

    def test_read_failure_cannot_keep_first_round_as_pass(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            server = root / "fixture"
            server.write_bytes(b"trial")
            def prepare(home, case):
                home.mkdir()
                (home / "server.properties").touch()

            def launch(home, jar, brand, phase, reverse, **kwargs):
                path = root / (phase + ".log")
                if phase.startswith("read-"):
                    path.write_text("PEAK_ARRIVED 1\nCocoPeak000 was kicked due to keepalive timeout!\n", "utf8")
                    raise TimeoutError("synthetic partial phase")
                from item_trial import profile
                files = home / "cocoheart_trial_peak/players/data"
                files.mkdir(parents=True)
                (files / (str(profile("CocoPeak000")) + ".dat")).touch()
                text = ("PEAK_CAPACITY CocoPeak000 allowed=true\n" * 2
                        + "PEAK_ARRIVED 1\nPEAK_CLOCK site=0 owner=4 count=40 median=5 p95=6 p99=7 max=8 slow=0\n"
                        + "PEAK_DONE 1\nPEAK_LEFT 1\n")
                path.write_text(text, "utf8")
                return text

            options = SimpleNamespace(players=1, sites=1, candidate=server, check_full=False,
                                      ticks=40, reader="buffered", trace=False)
            with (patch("peak_trial.region_trial.select_server", return_value=(server, "CocoHeart")),
                  patch("peak_trial.reference.CLASSES", root), patch("peak_trial.reference.compile_checks"),
                  patch("peak_trial.tempfile.mkdtemp", return_value=str(root)),
                  patch("peak_trial.world_trial.prepare", side_effect=prepare),
                  patch("peak_trial.player_trial.configure_port", return_value=25565),
                  patch("peak_trial.region_trial.launch", side_effect=launch)):
                self.assertRaises(TimeoutError, run, options)
            report = json.loads((root / "report.json").read_text("utf8"))
            self.assertEqual(report["failedPhase"], "read")
            self.assertFalse(report["passed"])
            self.assertEqual(report["phases"]["seed"]["playerFiles"], 1)
            self.assertEqual(report["phases"]["read"]["traffic"]["timeouts"], [0])
            self.assertNotIn("synthetic partial phase", json.dumps(report))
