# Long playback test 2, 2026-12-31

**Result: passed.** The 4.71 GB file played from the start to the end, 2 h 05 min, with the phone locked.

Setup: the same file, phone, Chromecast and commands as in the test of 2026-12-30.
The user turned on the TV again and disabled its automatic power-off timer before the test.
The screen was off and deep Doze was forced. The battery exemption was on.
The phone was on a charger. The test simulated battery power with `dumpsys battery unplug`.

| Measurement | Value |
| --- | --- |
| Start and end | 01:34:17 to 03:39:18, end state `IDLE_FINISHED` |
| Cast status samples during playback | 261, all `PLAYING` |
| Largest position loss between two samples | 0.2 s |
| HTTP requests | 1. One response sent all 4,710,642,716 bytes. |
| SMB read errors | 0 |
| Cast session | Connected until the end |
| Largest gap in the app log (interval 10 s) | 14.3 s |
| Median HTTP speed | 0.63 MB/s. This is the bitrate of the video. |

The network stall and the pause of the first test did not occur again.
The recorder stopped for 7 s at 03:33, between its two runs. The app log covers this period and shows no interruption.

Limit: the battery use with no charger comes only from the first test (81% to 66% in approximately 1 h 40 min).

## Real drive

Before this test, `Fireplace.mp4` from the real drive played on the TV. The camera showed the picture.
Seeks to 9000 s and 100 s took 4.6 s and 4.2 s. The test took less than 1 minute.
