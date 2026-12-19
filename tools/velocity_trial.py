"""只给隔离试验使用的官方 Velocity 进程，两个端口都在本机。"""
from contextlib import contextmanager
import hashlib
from pathlib import Path
import re
import socket
import subprocess
import time
from zipfile import ZipFile

SHA256 = "b42e65870c967e066c4ec464fcebfa115658facb676e0cce6077116b094e0b78"


def spare_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


@contextmanager
def local_proxy(root, binary, backend, compress):
    path = Path(binary).resolve()
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != SHA256:
            raise ValueError("需要官方 Velocity 4.4.1 第 1 版")
    with ZipFile(path) as jar:
        config = jar.read("default-velocity.toml").decode("utf8")
    port = spare_port()
    if backend == port:
        raise ValueError("代理端口冲突")
    proxy = root / "proxy"
    proxy.mkdir()
    values = {"bind": f'"127.0.0.1:{port}"', "online-mode": "false", "force-key-authentication": "false",
              "login-ratelimit": "0", "compression-threshold": "256" if compress else "-1",
              "enable-player-address-logging": "false", "show-ping-requests": "false"}
    for key, value in values.items():
        config, count = re.subn("^" + re.escape(key) + r" = .*$", key + " = " + value, config, flags=re.M)
        if count != 1:
            raise ValueError("代理模板变动 " + key)
    config = config[:config.index("[servers]")] + (
        f'[servers]\nlobby = "127.0.0.1:{backend}"\ntry = ["lobby"]\n[forced-hosts]\n\n'
    ) + config[config.index("[advanced]"):]
    (proxy / "velocity.toml").write_text(config, "utf8")
    (proxy / "plugins/bStats").mkdir(parents=True)
    (proxy / "plugins/bStats/config.txt").write_text("enabled=false\n", "ascii")
    log = root / "proxy.log"
    with log.open("wb") as out:
        command = ["java", "-Xmx512M", "-XX:ActiveProcessorCount=3", "-Dterminal.jline=false",
                   "-Dterminal.ansi=false", "-jar", path]
        proc = subprocess.Popen(command, cwd=proxy, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 65
            while proc.poll() is None and time.monotonic() < deadline:
                text = log.read_text("utf8", errors="replace")
                if "127.0.0.1:" + str(port) in text and "Done (" in text:
                    break
                time.sleep(.15)
            else:
                raise RuntimeError("代理启动未确认 " + str(log))
            yield port
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"shutdown\n", timeout=20)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    if proc.returncode:
        raise RuntimeError("代理未正常退出 " + str(log))
