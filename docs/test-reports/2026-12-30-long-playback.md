# Long playback test, 2026-12-30

**Result: not passed.** Playback was continuous for 1 h 37 min. Then the Chromecast went to `PAUSED`. The target is 2 hours.

Setup: `long.mp4`, 4.71 GB, 2 h 05 min, 1080p30, 5 Mbit/s. Start at 16:25. Screen off, forced deep Doze.
The battery exemption was on. The phone was on real battery power. Same devices as in the short tests.

| Measurement | Value |
| --- | --- |
| Continuous playback | 0 s to 5857.7 s |
| Cast status samples during playback | 189, one each 31 s, all `PLAYING` |
| Largest position loss between two samples | 0.2 s |
| Largest gap in the app log (interval 10 s) | 10.1 s. Android did not suspend the CPU. |
| Median HTTP speed | 0.63 MB/s. This is the bitrate of the video. |
| SMB read errors | 0 |
| Battery | 81% to 66% in approximately 1 h 40 min |

## Event 1: the app lost the Cast session

- From approximately 16:55:35 to 16:56:05, the HTTP and SMB traffic of the phone stopped.
- At 16:55:50, the Cast SDK reported `SESSION_SUSPENDED(2256)`, then `SESSION_ENDED(2156)`.
- The SDK found the device again 0.3 s later. It did not open the session again.
- The traffic started again by itself. The Chromecast buffer covered the stall, and playback did not stop.
- After this event, the app served the video but could not see or control playback.
- The cause of the stall is not known. It occurred one time, approximately 30 minutes after the screen went off.

## Event 2: pause

- Between 18:02:49 and 18:03:20, the Chromecast went to `PAUSED` at 5857.7 s. The TV showed the pause icon.
- The HTTP speed was normal until the pause, and the stream was not interrupted. The state was not `BUFFERING`.
- The app had no Cast session. Thus it could not send the pause command.
- The source of the command is not known. Possible sources: TV remote, Google Home, a different phone.

Photo: `2026-12-30-long-playback-tv.jpg`. It is not in the repository, because it shows the home of the user.

## Commands

```bash
adb shell dumpsys deviceidle whitelist +com.tenaciouscast.app
adb shell 'am start -n com.tenaciouscast.app/.MainActivity --es action play --es url smb://<pc>:1445/videos/long.mp4 --es device "TV Sala"'
adb shell input keyevent KEYCODE_SLEEP
adb shell dumpsys deviceidle force-idle
tools/testlab/cast-status.py --host <chromecast> --interval 30 --count 245
```

After the test, the receiver, the service and the test share were stopped. Doze and the battery exemption were restored.
