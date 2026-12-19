"""用原有入口和独立包入口重放同一批本机角色的进服、位置和心跳。"""
from io import BytesIO
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest

import flights_trial
import item_trial
import legacy_trial
import peak_reader
import player_trial
import trial_protocol as protocol


class SocketStub:
    def __init__(self):
        self.out = []

    def sendall(self, data):
        self.out.append(data)


def frame(kind, content=b""):
    data = protocol.number(kind) + content
    return protocol.number(len(data)) + data


class TrialProtocolTest(unittest.TestCase):
    def test_common_handshake_position_and_heartbeat(self):
        self.assertIs(flights_trial.FrameBuffer, protocol.FrameBuffer)
        self.assertIs(item_trial.profile, protocol.profile)
        self.assertIs(player_trial.LocalPlayer, protocol.LocalPlayer)
        self.assertEqual(protocol.PROTOCOL, player_trial.reference.BASE["mojang"]["protocolVersion"])
        for client in (legacy_trial.Client, peak_reader.PeakClient):
            sock = SocketStub()
            actor = client(sock, 25565, "CocoBase0")
            handshake = protocol.number(protocol.PROTOCOL) + protocol.string("127.0.0.1") + struct.pack(">HB", 25565, 2)
            self.assertEqual(sock.out[0], frame(0, handshake))
            self.assertEqual(sock.out[1], frame(0, protocol.string("CocoBase0")
                                                + bytes.fromhex("19e37acf2faf3d0a96ae0e55f582352e")))
            for packet in (frame(2), frame(15), frame(3), frame(73, b"\x06" + bytes(56)), frame(45, bytes(8))):
                actor.receive(BytesIO(packet))
            self.assertEqual(actor.state, "play")
            self.assertEqual(actor.confirmations, 1)
            self.assertEqual(sock.out[-3:], [frame(0, b"\x06" + bytes(32)), frame(44), frame(28, bytes(8))])

    def test_two_files_run_without_a_checkout(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            for module in (protocol, peak_reader):
                source = Path(module.__file__)
                (path / source.name).write_bytes(source.read_bytes())
            script = ('import sys; sys.path.insert(0, "."); import json, peak_reader, trial_protocol as p; '
                      'print(json.dumps([p.PROTOCOL, len({p.profile("Base%d"%n) for n in range(200)})]))')
            result = subprocess.run([sys.executable, "-I", "-B", "-c", script], cwd=path, capture_output=True,
                                    timeout=20, check=True)
            self.assertEqual(json.loads(result.stdout), [777, 200])
