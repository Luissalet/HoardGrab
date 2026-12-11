"""Hoard Grab stdio tools for a paired Android device."""

import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
from urllib.parse import urlsplit

from mcp.server.fastmcp import FastMCP

server = FastMCP("Hoard Grab")
PACKAGE = "com.luissalet.hoardgrab"


def shell(*args: str) -> str:
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    if not sdk:
        sdk = Path(os.getenv("LOCALAPPDATA", "")) / "Android" / "Sdk"
    adb = shutil.which("adb") or Path(sdk) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    # adb shell interprets one command on the device, even when the host uses argv.
    result = subprocess.run(
        [adb, "shell", shlex.join(args)], capture_output=True, encoding="utf-8", timeout=30
    )
    if result.returncode or result.stderr.strip().startswith(("Error", "adb:")):
        raise RuntimeError(result.stderr.strip() or "ADB failed. Check the paired device and ANDROID_SERIAL.")
    return result.stdout.strip()


@server.tool()
def grab_prepare(urls: list[str]) -> dict:
    """Open links on the paired Android device for review. The user starts downloads on screen."""
    if not urls:
        raise ValueError("Provide at least one URL.")
    for url in urls:
        parts = urlsplit(url)
        if parts.scheme not in ("https", "http") or not parts.hostname or re.search(r"[\s<>'\"\x00]", url):
            raise ValueError("Expected one HTTP(S) URL per item.")
    output = shell(
        "am", "start", "-W", "-n", PACKAGE + "/.MainActivity",
        "--es", "android.intent.extra.TEXT", "\n".join(urls),
        "--ez", PACKAGE + ".REVIEW", "true",
    )
    if "Status: ok" not in output:
        raise RuntimeError("Could not open Hoard Grab. Check the installed app and device.")
    return {"sent": len(urls), "status": "sent_for_review"}


@server.tool()
def grab_sources(limit: int = 30, offset: int = 0) -> dict:
    """Read distinct recent post URLs. Pass import_links to the Links Hoard tool of that name."""
    if limit < 1 or offset < 0:
        raise ValueError("Use a positive limit and a non-negative offset.")
    output = shell("content", "query", "--uri", "content://" + PACKAGE + ".sources/history")
    urls = []
    if output != "No result found.":
        for line in output.splitlines():
            match = re.fullmatch(r"Row: \d+ source=(https?://\S+)", line, re.I)
            if not match:
                raise RuntimeError("Could not read the Hoard Grab history on this device.")
            urls.append(match[1])
    page = urls[offset:offset + limit]
    end = offset + len(page)
    return {
        "total": len(urls),
        "next_offset": end if end < len(urls) else None,
        "import_links": {"format": "urls", "content": "\n".join(page)} if page else None,
    }


@server.tool()
def grab_queue() -> dict:
    """Read counts from the Android queue. Ready includes the active download, if any."""
    output = shell("content", "query", "--uri", "content://" + PACKAGE + ".sources/queue")
    match = re.fullmatch(r"Row: 0 ready=(\d+), failed=(\d+), paused=(true|false), active=(true|false)", output)
    if not match:
        raise RuntimeError("Could not read the queue. Check that Hoard Grab 1.4 or newer is installed.")
    ready, failed, paused, active = match.groups()
    return {"ready": int(ready), "failed": int(failed), "paused": paused == "true", "active": active == "true"}


if __name__ == "__main__":
    server.run()
