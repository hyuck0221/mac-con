"""Dispatch the fixed MacCon command set in the logged-in desktop session."""

import json
import os
from pathlib import Path
import re
import selectors
import subprocess
import tempfile
import sys


DISPLAY = {
    "sleep": ("/usr/bin/pmset", "displaysleepnow"),
    "wake": ("/usr/bin/caffeinate", "-u", "-t", "2"),
}
POWER = {"shutdown": "shut down", "restart": "restart"}
VOLUME = {"volume-up", "volume-down", "mute"}
MEDIA_VOLUME = {"media-volume-up", "media-volume-down"}
NATIVE = {"brightness-up", "brightness-down", "play-pause", "previous", "next"}
ACTIONS = DISPLAY.keys() | POWER.keys() | VOLUME | MEDIA_VOLUME | NATIVE


class ControlError(Exception):
    pass


class Controls:
    def __init__(self):
        self.helper = None
        self.brightness = 100

    def levels(self):
        state = {}
        try:
            volume, muted = self.system_volume(timeout=2)
            state.update(volume=volume, muted=muted)
        except (ControlError, OSError, subprocess.TimeoutExpired):
            # Audio availability must not affect the connection or the brightness gauge.
            pass
        helper = self.helper
        state["brightness"] = self.brightness if helper is not None and helper.poll() is None else 100
        return state

    def execute(self, action):
        if action in DISPLAY:
            result = subprocess.run(DISPLAY[action], capture_output=True, text=True, timeout=6)
            if result.returncode or (action == "sleep" and result.stderr.strip()):
                raise ControlError("Mac 데스크톱 세션에서 맥컨을 실행해 주세요.")
            return {"ok": True}
        if action in POWER:
            result = subprocess.run(
                ["/usr/bin/osascript", "-e", f'tell application id "com.apple.systemevents" to {POWER[action]}'],
                capture_output=True, text=True, timeout=20,
            )
            if result.returncode:
                if "(-1743)" in result.stderr:
                    raise ControlError("Mac의 시스템 설정 → 개인정보 보호 및 보안 → 자동화에서 System Events 제어를 허용해 주세요.")
                raise ControlError("Mac 데스크톱 세션에서 시스템 종료 또는 재시동을 요청할 수 없습니다.")
            return {"ok": True}
        if action in VOLUME:
            return self.volume(action)
        if action in MEDIA_VOLUME:
            return self.media_volume(action)
        return self.native(action)

    @staticmethod
    def system_volume(*commands, timeout=5):
        script = [argument for command in commands for argument in ("-e", command)]
        result = subprocess.run(
            ["/usr/bin/osascript", *script, "-e", "get volume settings"],
            capture_output=True, text=True, timeout=timeout,
        )
        level = re.search(r"output volume:(\d+)", result.stdout)
        muted = re.search(r"output muted:(true|false)", result.stdout)
        if result.returncode or not level or not muted:
            raise ControlError("Mac에서 현재 출력의 음량을 조절할 수 없습니다.")
        return int(level.group(1)), muted.group(1) == "true"

    def volume(self, action):
        value, is_muted = self.system_volume()
        if action == "mute":
            is_muted = not is_muted
            command = "set volume output muted " + str(is_muted).lower()
        else:
            value = max(0, min(100, value + (6 if action == "volume-up" else -6)))
            command = f"set volume output volume {value} without output muted"
        actual, muted = self.system_volume(command)
        if (action == "mute" and muted != is_muted) or (action != "mute" and abs(actual - value) > 1):
            raise ControlError("Mac에서 현재 출력의 음량을 조절할 수 없습니다.")
        return {"ok": True, "volume": actual, "muted": muted}

    @staticmethod
    def media_volume(action):
        script = Path(__file__).with_name("media_volume.js")
        step = "6" if action == "media-volume-up" else "-6"
        try:
            result = subprocess.run(
                ["/usr/bin/osascript", "-l", "JavaScript", str(script), step],
                capture_output=True, text=True, timeout=15,
            )
            reply = json.loads(result.stdout) if not result.returncode else {}
        except (subprocess.TimeoutExpired, ValueError):
            reply = {}
        if "error" in reply:
            raise ControlError(reply["error"])
        if "mediaVolume" not in reply:
            raise ControlError("미디어 음량을 조절할 수 없습니다. Mac의 자동화 권한과 플레이어 설정을 확인해 주세요.")
        return {"ok": True, "mediaVolume": reply["mediaVolume"]}

    def native(self, action):
        if self.helper is None or self.helper.poll() is not None:
            binary = self.build_helper()
            self.brightness = 100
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
        if "brightness" in reply:
            self.brightness = reply["brightness"]
        return reply

    @staticmethod
    def build_helper():
        if getattr(sys, "frozen", False):
            return Path(__file__).with_name("MacConControls")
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
                 str(source), "-o", str(path)],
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
