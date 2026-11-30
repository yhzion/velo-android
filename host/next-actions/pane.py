"""Local, opt-in next-action providers for a Rex pane. The private socket shares the Rex SSH login."""
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
from urllib.parse import unquote, urlsplit

BLOCK = re.compile(r"block:([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})")

def private_endpoint():
    block = BLOCK.fullmatch(os.environ.get("REX_BLOCK", ""))
    if not block:
        raise ValueError("Open this provider in a Rex terminal pane.")
    info = subprocess.check_output(["rex", "server", "status", "--json"], timeout=2)
    endpoint = urlsplit(json.loads(info)["endpoint"])
    if endpoint.scheme != "unix" or endpoint.netloc:
        raise ValueError("A local Rex Unix socket is required.")
    parent = Path(unquote(endpoint.path)).parent
    attrs = parent.stat()
    if not parent.is_absolute() or attrs.st_uid != os.getuid() or stat.S_IMODE(attrs.st_mode) & 0o077:
        raise ValueError("The Rex socket directory must be private to this user.")
    return parent / ("velo-" + block[1] + ".sock")

def focused(session, window, block):
    if block != os.environ.get("REX_BLOCK") or not BLOCK.fullmatch(block):
        return False
    if not re.fullmatch(r"session:[0-9a-f-]{36}", session) or not re.fullmatch(r"window:[0-9a-f-]{36}", window):
        return False
    try:
        view = json.loads(subprocess.check_output(["rex", "session", "inspect", session, "--json"], timeout=1.5))
        return (view.get("session_id") == session and view.get("active_window_id") == window
                and any(w.get("window_id") == window and w.get("focused_block_id") == block for w in view["windows"]))
    except (OSError, subprocess.SubprocessError, ValueError, KeyError):
        return False

if __name__ == "__main__":
    if sys.argv[1:] == ["path"]:
        print(private_endpoint())
    elif len(sys.argv) == 5 and sys.argv[1] == "wake":
        session, window, block = sys.argv[2:]
        if not focused(session, window, block):
            sys.exit(1)
        # A private key invokes the editor widget. No command bytes or Enter are written to
        # the terminal. The widget checks the retained request and its own buffer again.
        subprocess.run(["rex", "block", "call", "-s", session, "-b", block, "write",
                        json.dumps({"data": "\x1b[7877~"})], check=True, timeout=1, stdout=subprocess.DEVNULL)
    elif len(sys.argv) == 5 and sys.argv[1] == "focus":
        sys.exit(0 if focused(*sys.argv[2:]) else 1)
    else:
        sys.exit(2)
