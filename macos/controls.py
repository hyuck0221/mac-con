"""Dispatch the fixed MacCon command set in the logged-in desktop session."""

import json
import os
from pathlib import Path
import re
import selectors
import subprocess
import tempfile


DISPLAY = {
    "sleep": ("/usr/bin/pmset", "displaysleepnow"),
    "wake": ("/usr/bin/caffeinate", "-u", "-t", "2"),
}
VOLUME = {"volume-up", "volume-down", "mute"}
NATIVE = {"brightness-up", "brightness-down", "play-pause", "previous", "next"}
ACTIONS = DISPLAY.keys() | VOLUME | NATIVE


class ControlError(Exception):
    pass


class Controls:
    def __init__(self):
        self.helper = None

    def execute(self, action):
        if action in DISPLAY:
            result = subprocess.run(DISPLAY[action], capture_output=True, text=True, timeout=6)
            if result.returncode or (action == "sleep" and result.stderr.strip()):
                raise ControlError("Mac 데스크톱 세션에서 맥컨을 실행해 주세요.")
            return {"ok": True}
        if action in VOLUME:
            return self.volume(action)
        return self.native(action)

    def volume(self, action):
        current = subprocess.run(
            ["/usr/bin/osascript", "-e", "get volume settings"],
            capture_output=True, text=True, timeout=5,
        )
        level = re.search(r"output volume:(\d+)", current.stdout)
        muted = re.search(r"output muted:(true|false)", current.stdout)
        if current.returncode or not level or not muted:
            return self.native("hdmi-" + action)

        value = int(level.group(1))
        is_muted = muted.group(1) == "true"
        if action == "mute":
            is_muted = not is_muted
            command = "set volume output muted " + str(is_muted).lower()
        else:
            value = max(0, min(100, value + (6 if action == "volume-up" else -6)))
            is_muted = False
            command = f"set volume output volume {value} without output muted"
        changed = subprocess.run(
            ["/usr/bin/osascript", "-e", command], capture_output=True, text=True, timeout=5,
        )
        if changed.returncode:
            raise ControlError("Mac에서 현재 출력의 음량을 조절할 수 없습니다.")
        return {"ok": True, "volume": value, "muted": is_muted}

    def native(self, action):
        if self.helper is None or self.helper.poll() is not None:
            binary = self.build_helper()
            self.helper = subprocess.Popen(
                [binary], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL, text=True, bufsize=1,
            )
        try:
            self.helper.stdin.write(action + "\n")
            self.helper.stdin.flush()
            with selectors.DefaultSelector() as selector:
                selector.register(self.helper.stdout, selectors.EVENT_READ)
                if not selector.select(timeout=4):
                    raise ControlError("Mac 제어 도우미가 응답하지 않습니다.")
                line = self.helper.stdout.readline()
            reply = json.loads(line)
        except (OSError, ValueError, ControlError) as error:
            self.close()
            raise ControlError("Mac 제어 도우미가 응답하지 않습니다.") from error
        if "error" in reply:
            raise ControlError(reply["error"])
        return reply

    @staticmethod
    def build_helper():
        source = Path(__file__).with_name("display_controls.m")
        directory = source.parent / ".build"
        binary = directory / "MacConControls"
        if binary.exists() and binary.stat().st_mtime_ns >= source.stat().st_mtime_ns:
            return binary
        directory.mkdir(mode=0o700, exist_ok=True)
        descriptor, filename = tempfile.mkstemp(prefix=".MacConControls-", dir=directory)
        os.close(descriptor)
        path = Path(filename)
        try:
            result = subprocess.run(
                ["/usr/bin/clang", "-fobjc-arc", "-O2", "-framework", "AppKit",
                 "-framework", "IOKit", str(source), "-o", str(path)],
                capture_output=True, text=True, timeout=45,
            )
            if result.returncode:
                raise ControlError("Mac 제어 도우미 빌드에 실패했습니다. Xcode Command Line Tools를 확인해 주세요.")
            path.replace(binary)
        finally:
            path.unlink(missing_ok=True)
        return binary

    def close(self):
        if self.helper is not None:
            if self.helper.poll() is None:
                self.helper.stdin.close()
                try:
                    self.helper.wait(timeout=2)
                except subprocess.TimeoutExpired:
                    self.helper.kill()
                    self.helper.wait()
            self.helper = None
