#!/usr/bin/env python3
"""Seeks the current video from the PC and measures the time until playback continues.

Usage: cast-seek.py --host IP SECONDS [SECONDS ...]
"""
import argparse
import time

import pychromecast

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--host", required=True, help="IP address of the Chromecast")
parser.add_argument("seconds", type=float, nargs="+")
args = parser.parse_args()

cast = pychromecast.get_chromecast_from_host((args.host, 8009, None, None, None))
cast.wait(timeout=15)
media = cast.media_controller
media.update_status()
time.sleep(1)
if "/v/" not in (media.status.content_id or ""):
    raise SystemExit("The current video is not from TenaciousCast")
for target in args.seconds:
    begin = time.monotonic()
    media.seek(target)
    result = "TIMEOUT"
    while time.monotonic() - begin < 20:
        time.sleep(0.5)
        media.update_status()
        status = media.status
        position = status.current_time or 0
        if status.player_state == "PLAYING" and target < position < target + 25:
            result = f"PLAYING at {position:.1f} s"
            break
    print(f"seek {target:.0f} s: {result} after {time.monotonic() - begin:.1f} s", flush=True)
    time.sleep(3)
cast.disconnect()
