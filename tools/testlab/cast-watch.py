#!/usr/bin/env python3
"""Records each status change of the Chromecast. It never sends a playback command.

It also writes one position line each --interval seconds.
Stop conditions: --hours, or the video is not PLAYING for --grace seconds.
Usage: cast-watch.py --host IP [--hours 2.2] [--interval 30] [--grace 90] [--queue]
"""
import argparse
import datetime
import sys
import threading
import time

import pychromecast

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--host", required=True, help="IP address of the Chromecast")
parser.add_argument("--hours", type=float, default=2.2)
parser.add_argument("--interval", type=float, default=30)
parser.add_argument("--grace", type=float, default=90)
parser.add_argument("--queue", action="store_true", help="Continue after the end of a video")
args = parser.parse_args()
lock = threading.Lock()


def log(text):
    with lock:
        print(datetime.datetime.now().isoformat(timespec="milliseconds"), text, flush=True)


class Listener:
    media = receiver = None

    def new_media_status(self, status):
        value = (status.player_state, status.idle_reason, status.playback_rate, status.media_session_id)
        if value != self.media:
            self.media = value
            log(f"MEDIA state={value[0]} idle={value[1]} rate={value[2]} session={value[3]} "
                f"pos={status.current_time}")

    def load_media_failed(self, queue_item_id, error_code):
        log(f"LOAD_FAILED item={queue_item_id} error={error_code}")

    def new_cast_status(self, status):
        value = (status.display_name, status.is_active_input, status.is_stand_by,
                 status.volume_level, status.volume_muted)
        if value != self.receiver:
            self.receiver = value
            log("RECEIVER app=%s active_input=%s standby=%s volume=%s muted=%s" % value)

    def new_connection_status(self, status):
        log(f"CONNECTION {status.status}")


listener = Listener()
cast = pychromecast.get_chromecast_from_host((args.host, 8009, None, None, None))
cast.media_controller.register_status_listener(listener)
cast.register_status_listener(listener)
cast.register_connection_listener(listener)
cast.wait(timeout=20)
end = time.monotonic() + args.hours * 3600
last_good = time.monotonic()
code = 0
while time.monotonic() < end:
    try:
        # A status request with no active receiver starts the receiver. Do not send it in this case.
        if cast.status and cast.status.app_id == "CC1AD845":
            cast.media_controller.update_status()
        time.sleep(1)
        status = cast.media_controller.status
        log(f"SAMPLE state={status.player_state} idle={status.idle_reason} pos={status.current_time}")
        if status.player_state == "PLAYING":
            last_good = time.monotonic()
        if status.idle_reason == "FINISHED" and not args.queue:
            break
    except Exception as error:  # Keep the time series. Show each failure.
        log(f"ERROR {error!r}")
    if time.monotonic() - last_good > args.grace:
        log("NOT_PLAYING")
        code = 1
        break
    time.sleep(args.interval - 1)
cast.disconnect()
sys.exit(code)
