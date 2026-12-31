# Short phase 0 tests, 2026-12-30

Phone: Nokia 7 plus, Android 15 (LineageOS), 2.4 GHz Wi-Fi, 72 Mbit/s maximum link speed.
Chromecast: "TV Sala", model name `Chromecast`. Test share: Samba 4.23.6 on the PC, SMB1 only, port 1445.
Test video: `short.mp4`, 10 minutes, 1080p30, 8 Mbit/s. The phone was on battery power.

| Test | Oracle | Result |
| --- | --- | --- |
| SMB read speed, 64 MiB for each run | App log | 1 connection: 3.62 MB/s. 2 connections: 5.70 MB/s. 4 connections: 6.14 MB/s. |
| Start of playback | App log | `PLAYING` 3 s after the command, with the device already found. |
| Picture on the TV | Camera | The timecode 00:00:27.633 and the frame counter F829 are easy to read. |
| Playback, screen on | Cast status | Position 13.4 s to 32.5 s, always `PLAYING`. |
| Test share stopped for approximately 9 s, screen off | Cast status, app log | The app opened the SMB connections again. Always `PLAYING`, 52 s to 80 s. |
| Forced deep Doze for 1 minute, screen off, no battery exemption | Cast status, app log | Always `PLAYING`, 90 s to 140 s. |
| Seek to 400, 60, 550 and 5 s | Cast status | Playback continued after 3.7, 4.6, 4.1 and 3.7 s. |
| `moov-at-end.mp4` | Cast status, app log | The Chromecast read the index at the end of the file. Then playback started. |
| End of video | App log, `dumpsys` | `IDLE_FINISHED`. The service stopped and released the locks. |

Photo: `2026-12-30-short-tests-tv.jpg`. It is not in the repository, because it shows the home of the user.

## Notes

- `dumpsys wifi` shows 0 high performance locks and 3 low latency locks. Android changed the requested mode.
- The low latency lock was active for 164 s. The locks were held for approximately 310 s in total. The lock is not active with the screen off.
- In the first attempt, the test command contained extra quotation marks in the device name. The app did not find the device. This was an error in the command.

## Commands

```bash
adb shell am start -n com.tenaciouscast.app/.MainActivity --es action test --es url smb://<pc>:1445/videos/short.mp4
adb shell 'am start -n com.tenaciouscast.app/.MainActivity --es action play --es url smb://<pc>:1445/videos/short.mp4 --es device "TV Sala"'
tools/testlab/samba.sh stop; sleep 8; tools/testlab/samba.sh start
adb shell dumpsys deviceidle force-idle
tools/testlab/cast-seek.py --host <chromecast> 400 60 550 5
```
