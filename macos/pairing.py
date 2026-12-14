"""One-time six-digit pairing using SRP-6a and a separate per-client key."""

import hashlib
import hmac
import json
import os
import re
import secrets
import tempfile
import threading
import time


# RFC 5054 Appendix A, 2048-bit group, with SHA-256 for this protocol.
N_HEX = (
    "ac6bdb41324a9a9bf166de5e1389582faf72b6651987ee07fc3192943db56050"
    "a37329cbb4a099ed8193e0757767a13dd52312ab4b03310dcd7f48a9da04fd50"
    "e8083969edb767b0cf6095179a163ab3661a05fbd5faaae82918a9962f0b93b8"
    "55f97993ec975eeaa80d740adbf4ff747359d041d5c33ea71d281e446b14773b"
    "ca97b43a23fb801676bd207a436c6481f1d2b9078717461a5b9d32e688f87748"
    "544523b524b0d57d5ea77a2775d2ecfa032cfbdbf52fb3786160279004e57ae6"
    "af874e7303ce53299ccc041c7bc308d82a5698f3a8d0c38271ae35f8e9dbfbb6"
    "94b5c803d89f7ae435de236d525f54759b65e372fcd68ef20fa7111f9e4aff73"
)
N = int(N_HEX, 16)
G = 2
WIDTH = 256
CONTEXT = b"maccon-pair-v1"
CODE_TTL = 300
MAX_ATTEMPTS = 5


def hash_parts(*parts):
    return hashlib.sha256(b"".join(parts)).digest()


def number(data):
    return int.from_bytes(data, "big")


def padded(value):
    return value.to_bytes(WIDTH, "big")


MULTIPLIER = number(hash_parts(padded(N), padded(G)))


class PairingError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


def save_json(path, value):
    # mkstemp gives even the temporary file user-only permissions.
    descriptor, filename = tempfile.mkstemp(dir=path.parent, prefix="." + path.name)
    try:
        with os.fdopen(descriptor, "w") as output:
            json.dump(value, output)
            output.flush()
            os.fsync(output.fileno())
        os.replace(filename, path)
    finally:
        if os.path.exists(filename):
            os.unlink(filename)


def read_json(path):
    try:
        with path.open() as source:
            return json.load(source)
    except FileNotFoundError:
        return {}


class Pairing:
    def __init__(self, identity_path):
        self.offer_path = identity_path.with_suffix(".pairing.json")
        self.clients_path = identity_path.with_suffix(".clients.json")
        self.lock = threading.Lock()
        self.generation = None
        self.attempts = 0
        self.sessions = {}
        self.clients = read_json(self.clients_path)

    def issue(self):
        code = f"{secrets.randbelow(1_000_000):06d}"
        salt = secrets.token_bytes(16)
        x = number(hash_parts(salt, hash_parts(CONTEXT, b":", code.encode("ascii"))))
        offer = {
            "id": secrets.token_hex(16),
            "expires": time.time() + CODE_TTL,
            "salt": salt.hex(),
            "verifier": format(pow(G, x, N), "x"),
        }
        save_json(self.offer_path, offer)
        return code

    def key(self, client):
        with self.lock:
            entry = self.clients.get(client)
            return entry["key"] if entry else None

    def active_offer(self):
        offer = read_json(self.offer_path)
        if (offer.get("expires", 0) <= time.time()
                or any(entry["offer"] == offer.get("id") for entry in self.clients.values())):
            raise PairingError(410, "Mac에서 새 연결 코드를 발급해 주세요.")
        if offer["id"] != self.generation:
            self.generation = offer["id"]
            self.attempts = 0
            self.sessions.clear()
        return offer

    def begin(self, request):
        value = request.get("a")
        if not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{512}", value):
            raise PairingError(400, "Invalid SRP public value")
        a_public = int(value, 16)
        if not 0 < a_public < N:
            raise PairingError(400, "Invalid SRP public value")
        with self.lock:
            offer = self.active_offer()
            if self.attempts >= MAX_ATTEMPTS:
                raise PairingError(429, "연결 시도 횟수를 초과했습니다. Mac에서 새 코드를 발급해 주세요.")
            self.attempts += 1
            verifier = int(offer["verifier"], 16)
            secret = secrets.randbits(256) + 1
            b_public = (MULTIPLIER * verifier + pow(G, secret, N)) % N
            scrambling = number(hash_parts(padded(a_public), padded(b_public)))
            if b_public == 0 or scrambling == 0:
                raise PairingError(503, "다시 연결해 주세요.")
            shared = pow(a_public * pow(verifier, scrambling, N) % N, secret, N)
            if shared == 0:
                raise PairingError(400, "Invalid SRP shared value")
            session_key = hash_parts(padded(shared))
            client = secrets.token_bytes(16)
            transcript = hash_parts(CONTEXT, client, bytes.fromhex(offer["salt"]), padded(a_public), padded(b_public))
            proof = hmac.digest(session_key, b"client proof:" + transcript, "sha256")
            server_proof = hmac.digest(session_key, b"server proof:" + transcript, "sha256")
            client_key = hmac.digest(session_key, b"device key:" + transcript, "sha256")
            self.sessions[client.hex()] = (proof, server_proof, client_key)
            return {"client": client.hex(), "salt": offer["salt"], "b": padded(b_public).hex()}

    def finish(self, request):
        client = request.get("client")
        proof = request.get("proof")
        if (not isinstance(client, str) or not re.fullmatch(r"[0-9a-f]{32}", client)
                or not isinstance(proof, str) or not re.fullmatch(r"[0-9a-f]{64}", proof)):
            raise PairingError(400, "Invalid pairing proof")
        with self.lock:
            offer = self.active_offer()
            session = self.sessions.pop(client, None)
            if session is None:
                raise PairingError(410, "연결 세션이 끝났습니다. 다시 시도해 주세요.")
            expected, reply, key = session
            if not hmac.compare_digest(bytes.fromhex(proof), expected):
                raise PairingError(401, "연결 코드가 일치하지 않습니다.")
            updated = {**self.clients, client: {"key": key.hex(), "offer": offer["id"]}}
            save_json(self.clients_path, updated)
            self.clients = updated
            self.sessions.clear()
            return {"proof": reply.hex()}
