#!/usr/bin/env python3
"""Enable or disable MacCon at login for the current macOS desktop user."""

import argparse
from pathlib import Path
import os
import plistlib
import subprocess
import sys
import tempfile


LABEL = "dev.maccon.companion"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("enable", "disable"))
    args = parser.parse_args()
    domain = f"gui/{os.getuid()}"
    target = f"{domain}/{LABEL}"
    agent = Path.home() / "Library/LaunchAgents" / (LABEL + ".plist")
    launchctl = "/bin/launchctl"

    if subprocess.run([launchctl, "print", domain], capture_output=True).returncode:
        parser.error("Open Terminal in the logged-in Mac desktop session.")
    if subprocess.run([launchctl, "print", target], capture_output=True).returncode == 0:
        subprocess.run([launchctl, "bootout", target], check=True)
    if args.action == "disable":
        agent.unlink(missing_ok=True)
        print("MacCon login agent disabled.")
        return
    agent.parent.mkdir(parents=True, exist_ok=True)
    log_dir = Path.home() / "Library/Logs/MacCon"
    log_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
    settings = {
        "Label": LABEL,
        "ProgramArguments": [sys.executable, str(Path(__file__).resolve().with_name("maccon.py"))],
        "RunAtLoad": True,
        "KeepAlive": True,
        "ThrottleInterval": 10,
        "StandardOutPath": str(log_dir / "companion.log"),
        "StandardErrorPath": str(log_dir / "companion-error.log"),
    }
    with tempfile.NamedTemporaryFile(dir=agent.parent, delete=False) as file:
        plistlib.dump(settings, file)
        temp = Path(file.name)
    temp.replace(agent)
    subprocess.run([launchctl, "bootstrap", domain, str(agent)], check=True)
    print("MacCon login agent enabled.")


if __name__ == "__main__":
    main()
