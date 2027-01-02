#!/usr/bin/env python3
"""Records the raw Cast messages that the Chromecast sends. It never sends a playback command.

Use it to find who paused a video. Look at the first MEDIA_STATUS with PAUSED:
- requestId is not 0: a Cast sender (an app or a phone) sent the command.
- requestId is 0: the command did not come from a Cast sender.
The output contains no URL and no title. Thus it contains no token.
Usage: cast-record.py --host IP [--hours 2.2]
"""
import argparse
import datetime
import logging
import re
import time

import pychromecast

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--host", required=True, help="IP address of the Chromecast")
parser.add_argument("--hours", type=float, default=2.2)
args = parser.parse_args()


class Recorder(logging.Handler):
    last = None

    def emit(self, record):
        text = record.getMessage()
        if "Received:" not in text or "tp.heartbeat" in text:
            return
        text = text[text.index("Received:") + 10:]
        text = re.sub(r"'(contentId|contentUrl|title|url|entity)': (?:'[^']*'|\"[^\"]*\")", r"'\1': '...'", text)
        text = re.sub(r"https?://[^'\"\s]+", "...", text)
        # The replies to the regular status requests of this tool differ only in the number and the position.
        key = re.sub(r"'(requestId|currentTime)': [-0-9.e]+", "", text)
        if " to sender-" in text and key == self.last:
            return
        self.last = key
        print(datetime.datetime.now().isoformat(timespec="milliseconds"), text, flush=True)


logger = logging.getLogger("pychromecast")
logger.setLevel(logging.DEBUG)
logger.propagate = False
logger.addHandler(Recorder())
cast = pychromecast.get_chromecast_from_host((args.host, 8009, None, None, None))
cast.wait(timeout=20)
end = time.monotonic() + args.hours * 3600
while time.monotonic() < end:
    # Only a sender that talks to the player gets its messages. Do not start the player.
    if cast.status and cast.status.app_id == "CC1AD845":
        try:
            cast.media_controller.update_status()
        except Exception as error:  # Keep the recorder on. Show each failure.
            print(datetime.datetime.now().isoformat(timespec="milliseconds"), f"ERROR {error!r}", flush=True)
    time.sleep(20)
cast.disconnect()
