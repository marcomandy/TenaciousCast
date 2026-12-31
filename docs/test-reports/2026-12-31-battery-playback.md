# Real drive and long playback on battery, 2026-12-31

**Result: both tests passed.** The phone had no charger connected. The screen was off. The battery exemption was on.

| Measurement | Real drive, 10 minutes | `long.mp4`, 4.71 GB |
| --- | --- | --- |
| Time | 10:38 to 10:48 | 10:48:35 to 12:53:36 |
| End | Stopped by the next test | `IDLE_FINISHED` |
| Cast status samples, all `PLAYING` | 41 | 260 |
| Largest position loss between two samples | Not calculated | 0.2 s |
| SMB read errors | 0 | 0 |
| Forced deep Doze | No | Yes |
| Battery | Not measured alone | 78% to 68% |

- The real drive test used `Fireplace.mp4`, 720p, 1.7 Mbit/s. The app only read from the drive.
- The long test used one HTTP request for the full file.
- The recorder stopped for 7 s at 12:47, between its two runs. The app log covers this period and shows no interruption.
- After the end of the video, `cast-watch.py` started an empty receiver on the TV. This was an error in the script. It is corrected.
