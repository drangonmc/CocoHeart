"""逐人核对两端观测，不能把服务器已发出的数据算作角色已经收到。"""
import io
import struct
import unittest

from flights_trial import Downstream, FrameBuffer, Pilot, exit_warnings, inspect, verdict


def scene():
    lines, records = [], []
    for i in range(4):
        for leg in (1, 2):
            lines.append(f"FLIGHTS_LEG id={i} leg={leg} region={i} created={200 if leg == 1 else 0} "
                         "missing=0 ahead=0 first=0 last=8500000000 gap95=50000000 tickMax=53000000")
            records.append(dict(id=i, leg=leg, missing=0, ahead=1, received=20))
    return "\n".join([*lines, "FIELD_DONE flights"]), records


class FlightsTests(unittest.TestCase):
    def test_downstream_end_positions(self):
        meter = Downstream()
        rows = [[10, 5, 100, 20], [21, 4, 5, 23]]
        meter.source = io.BytesIO(b"12345")
        self.assertEqual(meter.read(8), b"12345")
        self.assertEqual(meter.locate(rows, meter.offset), rows[0])
        meter.source = io.BytesIO(b"6789")
        meter.read(1)
        self.assertEqual(meter.locate(rows, meter.offset), rows[1])
        self.assertIsNone(meter.locate(rows, 0))
        self.assertIsNone(meter.locate(rows, 10))

    def test_packets_split_at_all_positions(self):
        import player_trial as protocol
        frames = [protocol.number(len(body)) + body for body in (b"a", bytes(140), b"b")]
        stream = b"".join(frames)
        for cut in range(1, len(stream)):
            reader = FrameBuffer()
            seen = list(reader.feed(stream[:cut])) + list(reader.feed(stream[cut:]))
            self.assertEqual([part.getvalue() for part in seen], frames)
            self.assertEqual(len(reader.data), 0)

    def test_independent_partial_packets_and_bounds(self):
        import player_trial as protocol
        first, second = FrameBuffer(), FrameBuffer()
        long_frame = protocol.number(24000) + bytes(24000)
        self.assertEqual(list(first.feed(long_frame[:2])), [])
        self.assertEqual([f.getvalue() for f in second.feed(bytes([1, 11]))], [bytes([1, 11])])
        self.assertEqual([f.getvalue() for f in first.feed(long_frame[2:])], [long_frame])
        for invalid in (bytes([0]), bytes([128, 128, 128])):
            with self.assertRaises(ValueError):
                list(FrameBuffer().feed(invalid))
        with self.assertRaises(EOFError):
            list(FrameBuffer().feed(b""))

    def test_compressed_and_small_frames(self):
        import zlib
        import player_trial as protocol
        player = object.__new__(Pilot)
        player.state = "play"
        player.compression = 256
        player.meter = Downstream()
        player.wire_bytes = player.unpacked = player.wait_ns = 0
        player.arrivals = 0
        player.chunks = set()
        full = protocol.number(46) + struct.pack(">ii", 266, 752) + bytes(512)
        body = protocol.number(len(full)) + zlib.compress(full)
        player.receive(io.BytesIO(protocol.number(len(body)) + body))
        self.assertIn((266, 752), player.chunks)
        self.assertLess(player.wire_bytes, player.unpacked)
        self.assertEqual(player.meter.offset, len(protocol.number(len(body))) + len(body))
        short = b"\x00" + protocol.number(38) + struct.pack(">ii", 752, 266)
        player.receive(io.BytesIO(protocol.number(len(short)) + short))
        self.assertFalse(player.chunks)
        with self.assertRaises(ValueError):
            part = body[:-1]
            player.receive(io.BytesIO(protocol.number(len(part)) + part))

    def test_coordinates_and_forget(self):
        p = object.__new__(Pilot)
        p.arrivals = 0
        p.chunks = set()
        p.observe_play(46, io.BytesIO(struct.pack(">ii", -9, 15)))
        self.assertEqual(p.chunks, {(-9, 15)})
        p.observe_play(38, io.BytesIO(struct.pack(">ii", 15, -9)))
        self.assertEqual((p.arrivals, p.chunks), (1, set()))

    def test_exit_only_and_no_identifiers(self):
        region = "Tick region located in world 'demo' around chunk '[256, 752]' has not responded in 10.312s:"
        trace = "\n".join([region, "WindowsNativeDispatcher.CreateFile0(Native Method)",
                           "ServerStatsCounter.save(ServerStatsCounter.java:96)", "PlayerList.remove(PlayerList.java:552)",
                           "unrelated text"])
        self.assertEqual(exit_warnings(trace), [])
        logged = trace + "\nFIELD_DONE flights\n" + trace + "\n" + region
        self.assertEqual(exit_warnings(logged), [
            dict(x=256, z=752, seconds=10.312, action="stats-open"),
            dict(x=256, z=752, seconds=10.312, action="other")])

    def test_missing_client_or_region(self):
        lines, rows = scene()
        self.assertEqual(inspect(lines, rows)[0]["ahead"], 1)
        self.assertEqual(rows[0]["serverAhead"], 0)
        self.assertEqual(verdict(rows), 2)
        for row in rows:
            row["ahead"] = 0
        self.assertEqual(verdict(rows), 0)
        rows[-1]["serverMissing"] = 1
        self.assertEqual(verdict(rows), 2)
        for change in (lines.replace("region=1", "region=0"), lines.replace("id=1", "id=0", 1),
                       lines.replace("created=200", "created=0", 1),
                       lines.replace("first=0", "first=4000000000", 1), lines.replace("FIELD_DONE", "")):
            with self.assertRaises(ValueError):
                inspect(change, rows)
        rows[1]["received"] = 0
        with self.assertRaises(ValueError):
            inspect(lines, rows)

    def test_correction_during_flight_is_not_success(self):
        p = object.__new__(Pilot)
        p.results = [dict(missing=0, ahead=0)]
        p.ack = 2
        p.confirmations = 3
        with self.assertRaises(ValueError):
            p.step(1, 1)
