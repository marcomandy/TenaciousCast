#!/usr/bin/env python3
"""Reads the Chromecast status. It does not use the phone and does not change playback.

Usage: cast-status.py --host IP [--interval SECONDS --count N]
Install: pip install PyChromecast==14.1.1
"""
import argparse
import datetime
import re
import time

import pychromecast

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--host", required=True, help="IP address of the Chromecast")
parser.add_argument("--interval", type=float, default=0)
parser.add_argument("--count", type=int, default=1)
args = parser.parse_args()

cast = pychromecast.get_chromecast_from_host((args.host, 8009, None, None, None))
cast.wait(timeout=15)
media = cast.media_controller
for index in range(args.count):
    if index:
        time.sleep(args.interval)
    now = datetime.datetime.now().isoformat(timespec="seconds")
    try:
        app = cast.status.display_name if cast.status else None
        if app == "Default Media Receiver":
            media.update_status()
            time.sleep(1)
        status = media.status
        url = re.sub(r"/v/[0-9a-f]+/", "/v/<token>/", status.content_id or "-")
        print(f"{now} app={app!r} state={status.player_state} idle={status.idle_reason} "
              f"pos={status.adjusted_current_time or 0:.1f} dur={status.duration or 0:.1f} url={url}", flush=True)
    except Exception as error:  # Keep the time series. Show each failure.
        print(f"{now} ERROR {error!r}", flush=True)
cast.disconnect()
