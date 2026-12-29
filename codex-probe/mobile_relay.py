"""Encrypted, one-phone relay for the selected Codex Desktop session."""

import base64
import hashlib
import ipaddress
import json
import secrets
import shutil
import socket
import ssl
import subprocess
import threading
import time
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


PAIRING_SECONDS = 300
FRESHNESS_SECONDS = 25
PORT = 47831
PRIVATE_NETWORKS = tuple(ipaddress.IPv4Network(network) for network in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8",
))


def local_address():
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
        try:
            probe.connect(("192.0.2.1", 9))
            return probe.getsockname()[0]
        except OSError:
            return ""


def openssl_path():
    if path := shutil.which("openssl"):
        return path
    if git := shutil.which("git"):
        candidate = Path(git).resolve().parents[1] / "mingw64" / "bin" / "openssl.exe"
        if candidate.is_file():
            return str(candidate)
    raise OSError("找不到 OpenSSL。安装 Git for Windows 后可以使用它自带的 OpenSSL。")


def server_tls(directory):
    directory.mkdir(parents=True, exist_ok=True)
    certificate = directory / "phone-cert.pem"
    key = directory / "phone-key.pem"
    if not certificate.exists() or not key.exists():
        subprocess.run(
            [openssl_path(), "req", "-x509", "-newkey", "rsa:2048", "-nodes",
             "-sha256", "-days", "3650", "-subj", "/CN=Huici",
             "-keyout", str(key), "-out", str(certificate)],
            cwd=directory, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0), timeout=12,
        )
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(certificate, key)
    der = ssl.PEM_cert_to_DER_cert(certificate.read_text(encoding="ascii"))
    return context, hashlib.sha256(der).hexdigest()


def token_digest(token):
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


class MobileRelay:
    def __init__(self, address, directory, port=PORT):
        ip = ipaddress.IPv4Address(address)
        if not any(ip in network for network in PRIVATE_NETWORKS):
            raise ValueError("请输入这台电脑的局域网 IPv4 地址。")
        self.address = address
        self.directory = directory.resolve()
        self.device_file = self.directory / "phone-device"
        self.lock = threading.Lock()
        self.pair_code = None
        self.pair_until = 0
        self.turn = None
        self.version = 0
        self.fresh_until = 0
        self.started_at = 0
        context, self.fingerprint = server_tls(self.directory)
        self.device = self.device_file.read_text(encoding="ascii").strip() if self.device_file.exists() else None
        self.server = RelayServer((address, port), context, self)
        self.worker = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.1}, daemon=True)
        self.worker.start()

    @property
    def port(self):
        return self.server.server_port

    def new_pairing(self):
        with self.lock:
            self.pair_code = secrets.token_urlsafe(24)
            self.pair_until = time.monotonic() + PAIRING_SECONDS
            payload = json.dumps({
                "address": self.address, "port": self.port,
                "pin": self.fingerprint, "code": self.pair_code,
            }, separators=(",", ":")).encode("utf-8")
        return "huici1." + base64.urlsafe_b64encode(payload).decode("ascii").rstrip("=")

    def pair(self, code):
        with self.lock:
            if not self.pair_code or time.monotonic() > self.pair_until or not secrets.compare_digest(
                self.pair_code, code
            ):
                return None
            token = secrets.token_urlsafe(32)
            digest = token_digest(token)
            temporary = self.device_file.with_suffix(".tmp")
            temporary.write_text(digest, encoding="ascii")
            temporary.replace(self.device_file)
            self.device = digest
            self.pair_code = None
            return token

    def is_paired(self):
        with self.lock:
            return self.device is not None

    def permits(self, token):
        return bool(self.device) and secrets.compare_digest(self.device, token_digest(token))

    def unpair(self, token=None):
        with self.lock:
            if token is not None and not self.permits(token):
                return False
            self.device_file.unlink(missing_ok=True)
            self.device = None
            self.pair_code = None
            return True

    def publish(self, turn, *, selected=""):
        advertised = None
        fresh_until = 0
        started_at = 0
        if turn and turn.get("phase") == "running" and turn.get("round") and turn.get("title"):
            try:
                started = datetime.fromisoformat(turn["startedAt"].replace("Z", "+00:00"))
                if started.tzinfo is not None:
                    started_at = started.timestamp()
            except (AttributeError, TypeError, ValueError, KeyError):
                pass
            if started_at:
                choices = turn.get("checkpoints") or []
                thought = selected if selected in choices else ""
                advertised = {"round": turn["round"], "title": turn["title"], "thought": thought}
                # An open Windows log can grow without its modification time changing.
                progress = max(started_at, turn.get("progressAtMs", 0) / 1000)
                age = time.time() - progress
                if 0 <= age < FRESHNESS_SECONDS:
                    fresh_until = time.monotonic() + FRESHNESS_SECONDS - age
        with self.lock:
            if advertised != self.turn:
                self.version += 1
                self.turn = advertised
            self.fresh_until = fresh_until
            self.started_at = started_at

    def read(self, token):
        with self.lock:
            if not self.permits(token):
                return 401, None
            remaining = int((self.fresh_until - time.monotonic()) * 1000)
            if not self.turn or remaining <= 0:
                return 204, None
            return 200, {
                **self.turn, "version": self.version, "validForMs": remaining,
                "startedAgoMs": max(0, int((time.time() - self.started_at) * 1000)),
            }

    def close(self):
        self.publish(None)
        self.server.shutdown()
        self.server.server_close()


class RelayServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, context, relay):
        self.context = context
        self.relay = relay
        super().__init__(address, RelayHandler)

    def process_request_thread(self, request, address):
        request.settimeout(2)
        try:
            request = self.context.wrap_socket(request, server_side=True)
        except OSError:
            request.close()
            return
        super().process_request_thread(request, address)


class RelayHandler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def send_json(self, status, data=None):
        content = json.dumps(data, ensure_ascii=False).encode("utf-8") if data is not None else b""
        self.send_response(status)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(content)))
        if content:
            self.send_header("Content-Type", "application/json; charset=utf-8")
        self.end_headers()
        if content:
            self.wfile.write(content)

    def bearer(self):
        authorization = self.headers.get("Authorization", "")
        return authorization.removeprefix("Bearer ") if authorization.startswith("Bearer ") else ""

    def do_GET(self):
        if self.path == "/state":
            self.send_json(*self.server.relay.read(self.bearer()))
        else:
            self.send_json(404)

    def do_POST(self):
        if self.path == "/unpair":
            self.send_json(204 if self.server.relay.unpair(self.bearer()) else 401)
            return
        if self.path != "/pair":
            self.send_json(404)
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 256:
                raise ValueError
            code = json.loads(self.rfile.read(length))["code"]
            if not isinstance(code, str) or not code.isascii():
                raise ValueError
        except (ValueError, TypeError, KeyError):
            self.send_json(400)
            return
        token = self.server.relay.pair(code)
        if token:
            self.send_json(200, {"token": token})
        else:
            self.send_json(403)
