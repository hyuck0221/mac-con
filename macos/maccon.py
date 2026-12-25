#!/usr/bin/env python3
"""MacCon's authenticated LAN companion. Run from the Mac desktop session."""

import argparse
import hashlib
import hmac
import http.server
import json
import os
from pathlib import Path
import re
import secrets
import signal
import socket
import subprocess
import sys
import threading
import time
import uuid

from controls import ACTIONS, ControlError, Controls
from pairing import Pairing, PairingError


DEFAULT_CONFIG = Path.home() / "Library/Application Support/MacCon/identity.json"
SERVICE = "_maccon._tcp"
COMMANDS = {
    "/v1/display/sleep": "sleep",
    "/v1/display/wake": "wake",
    **{f"/v1/control/{action}": action for action in ACTIONS},
}
VALID_ROUTES = {("GET", "/v1/status"), *(("POST", path) for path in COMMANDS)}
HEX_32 = re.compile(r"[0-9a-f]{32}")
HEX_64 = re.compile(r"[0-9a-f]{64}")
SKEW = 60
POINTER = re.compile(r"/v1/pointer/(?:(?:ready|release|left|right|double)/0/0|(?:move|scroll|drag)/-?[0-9]{1,4}/-?[0-9]{1,4})")


def identity(path):
    try:
        path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        with path.open() as file:
            saved = json.load(file)
        path.chmod(0o600)
    except FileNotFoundError:
        candidate = {"id": uuid.uuid4().hex, "key": secrets.token_hex(32)}
        # Publish only a complete file, even if two instances start together.
        temp = path.with_name("." + path.name + "." + secrets.token_hex(8))
        descriptor = os.open(temp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        try:
            with os.fdopen(descriptor, "w") as file:
                json.dump(candidate, file)
            try:
                os.link(temp, path)
            except FileExistsError:
                pass
        finally:
            temp.unlink()
        return identity(path)

    if not HEX_32.fullmatch(saved["id"]) or not HEX_64.fullmatch(saved["key"]):
        raise ValueError("Invalid identity file")
    return saved


def signature(key, message):
    return hmac.new(bytes.fromhex(key), message.encode(), hashlib.sha256).hexdigest()


class Companion(http.server.ThreadingHTTPServer):
    address_family = socket.AF_INET6
    daemon_threads = True

    def __init__(self, port, saved, name, pairing):
        self.identity = saved
        self.pairing = pairing
        self.instance = secrets.token_hex(16)
        self.device = {"version": 1, "id": saved["id"], "name": name, "os": "macOS", "instance": self.instance}
        self.nonces = {}
        self.nonce_lock = threading.Lock()
        self.command_lock = threading.Lock()
        self.controls = Controls()
        self.requests = threading.BoundedSemaphore(32)
        super().__init__(("::", port), Handler)

    def server_bind(self):
        self.socket.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
        super().server_bind()

    def get_request(self):
        connection, address = super().get_request()
        connection.settimeout(5)
        return connection, address

    def process_request(self, request, address):
        if not self.requests.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except BaseException:
            self.requests.release()
            raise

    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.requests.release()

    def accept_nonce(self, nonce, timestamp, now):
        with self.nonce_lock:
            self.nonces = {key: expires for key, expires in self.nonces.items() if expires >= now}
            if nonce in self.nonces or len(self.nonces) >= 16384:
                return False
            self.nonces[nonce] = timestamp + SKEW
            return True


class Handler(http.server.BaseHTTPRequestHandler):
    disable_nagle_algorithm = True

    def log_message(self, *_):
        pass

    def do_GET(self):
        self.handle_command()

    def do_POST(self):
        if self.path in ("/v1/pair/start", "/v1/pair/finish"):
            self.handle_pairing()
        else:
            self.handle_command()

    def handle_pairing(self):
        length = self.headers.get("Content-Length", "")
        if not re.fullmatch(r"[0-9]{1,4}", length) or not 0 < int(length) <= 1024:
            self.reply(400, {"error": "Invalid pairing request"})
            return
        try:
            data = json.loads(self.rfile.read(int(length)))
            if not isinstance(data, dict):
                raise ValueError("Expected JSON object")
        except (ValueError, OSError):
            self.reply(400, {"error": "Invalid pairing request"})
            return
        try:
            result = self.server.pairing.begin(data) if self.path.endswith("/start") else self.server.pairing.finish(data)
            self.reply(200, result)
        except PairingError as error:
            self.reply(error.status, {"error": str(error)})
        except OSError:
            self.reply(503, {"error": "Mac에서 연결 정보를 저장하거나 읽을 수 없습니다."})

    def reply(self, code, data, nonce=None, key=None):
        body = json.dumps(data, ensure_ascii=True, separators=(",", ":"))
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        if not self.close_connection:
            self.send_header("Connection", "keep-alive")
        if nonce:
            proof = signature(key, f"maccon-v1-response\n{nonce}\n{code}\n{body}")
            self.send_header("X-MacCon-Proof", proof)
        self.end_headers()
        self.wfile.write(body.encode())

    def handle_command(self):
        # The complete path, including the bounded deltas, is covered by the request HMAC.
        pointer = self.command == "POST" and POINTER.fullmatch(self.path)
        if not pointer and (self.command, self.path) not in VALID_ROUTES:
            self.reply(404, {"error": "Unknown route"})
            return

        when = self.headers.get("X-MacCon-Time", "")
        nonce = self.headers.get("X-MacCon-Nonce", "")
        proof = self.headers.get("X-MacCon-Proof", "")
        instance = self.headers.get("X-MacCon-Instance", "")
        client = self.headers.get("X-MacCon-Client", "")
        now = int(time.time())
        if not (re.fullmatch(r"[0-9]{1,12}", when) and HEX_32.fullmatch(nonce) and HEX_64.fullmatch(proof)):
            self.reply(401, {"error": "Authentication required"})
            return
        if instance != (self.server.instance if self.command == "POST" else ""):
            self.reply(401, {"error": "Invalid session"})
            return
        message = f"maccon-v1-request\n{self.command}\n{self.path}\n{when}\n{nonce}\n{instance}"
        key = self.server.identity["key"] if not client else (
            self.server.pairing.key(client) if HEX_32.fullmatch(client) else None
        )
        expected = signature(key, message) if key else ""
        if abs(now - int(when)) > SKEW or not hmac.compare_digest(proof, expected):
            self.reply(401, {"error": "Invalid proof or clock mismatch"})
            return
        if not self.server.accept_nonce(nonce, int(when), now):
            self.reply(409, {"error": "Duplicate request"}, nonce, key)
            return

        if self.command == "GET":
            self.reply(200, {**self.server.device, **self.server.controls.levels()}, nonce, key)
            return

        if pointer:
            if self.headers.get("Content-Length", "0") != "0" or "Transfer-Encoding" in self.headers:
                self.reply(400, {"error": "Unexpected body"}, nonce, key)
                return
            # Reuse the authenticated client's TCP connection for the next frame.
            if self.request_version == "HTTP/1.1" and self.headers.get("Connection", "").lower() != "close":
                self.close_connection = False
        with self.server.command_lock:
            try:
                if pointer:
                    result = self.server.controls.native(self.path.removeprefix("/v1/"))
                else:
                    result = self.server.controls.execute(COMMANDS[self.path])
            except ControlError as error:
                self.reply(503, {"error": str(error)}, nonce, key)
                return
            except (OSError, subprocess.TimeoutExpired):
                self.reply(503, {"error": "Mac에서 명령을 실행할 수 없습니다."}, nonce, key)
                return
        self.reply(200, result, nonce, key)


def desktop_session(server):
    """Private pipes to the menu bar app. EOF also stops an orphaned server."""
    pairing = server.pairing
    try:
        for command in sys.stdin:
            if command.strip() == "issue":
                with pairing.lock:
                    print("code " + pairing.issue(), flush=True)
    finally:
        server.shutdown()


def stop_service(*_):
    raise KeyboardInterrupt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--desktop", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--port", type=int, default=47283)
    parser.add_argument("--name", default=socket.gethostname().removesuffix(".local"))
    parser.add_argument("--config", type=Path, default=DEFAULT_CONFIG)
    parser.add_argument("--show-code", action="store_true", help="Issue a new one-time six-digit pairing code")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("Port must be between 1 and 65535")
    saved = identity(args.config)
    pairing = Pairing(args.config)
    if args.show_code:
        print(pairing.issue())
        return
    if os.uname().sysname != "Darwin":
        parser.error("The companion requires macOS")

    service_name = args.name.encode("utf-8")[:63].decode("utf-8", "ignore") or "MacCon"
    with Companion(args.port, saved, args.name, pairing) as server:
        awake = subprocess.Popen(["/usr/bin/caffeinate", "-i", "-w", str(os.getpid())])
        try:
            advertisement = subprocess.Popen(
                ["/usr/bin/dns-sd", "-R", service_name, SERVICE, "local",
                 str(server.server_port), "id=" + saved["id"], "os=macOS", "version=1"],
                stdout=subprocess.DEVNULL,
            )
            try:
                if args.desktop:
                    pairing.on_paired = lambda: print("paired", flush=True)
                    print("ready " + saved["id"], flush=True)
                    threading.Thread(target=desktop_session, args=(server,), daemon=True).start()
                    server.serve_forever(poll_interval=0.1)
                    return
                print(f"MacCon is listening on port {server.server_port}.", flush=True)
                if sys.stdout.isatty():
                    print(f"연결 코드: {pairing.issue()} (1회 사용, 시간 제한 없음)", flush=True)
                print("To issue a new code, run maccon.py with --show-code.", flush=True)
                signal.signal(signal.SIGTERM, stop_service)
                try:
                    server.serve_forever()
                except KeyboardInterrupt:
                    pass
            finally:
                advertisement.terminate()
                advertisement.wait()
        finally:
            server.controls.close()
            awake.terminate()
            awake.wait()


if __name__ == "__main__":
    main()
