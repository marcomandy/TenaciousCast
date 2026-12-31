# Real drive and MKV tests, 2026-12-30

The user allowed the use of the real drive in these tests. The app and the PC only read from it.
Drive: SMB1 share of the router, guest access. Same phone and Chromecast as in the short tests.

| Test | Oracle | Result |
| --- | --- | --- |
| SMB read speed, 64 MiB for each run | App log | 1 connection: 1.66 MB/s. 2 connections: 2.59 MB/s. 4 connections: 2.83 MB/s. |
| MKV with H.264 and AAC, no remux | Cast status | Played. A seek to 200 s took 4.6 s. The app sent the type `video/mp4`. |
| MP4 from the real drive, attempt 1 | App log | The session ended 0.1 s after the connection started: `SESSION_ENDED(2156)`. No playback. |
| MP4 from the real drive, attempt 2 | App log, Cast status, camera | Playback started 11 s after the connection. It went to `PAUSED` after approximately 5 s. See below. |

## The TV went off during attempt 2

| Time | Event |
| --- | --- |
| 19:51:33 | `PLAYING` |
| 19:51:38 | `PAUSED`. The app and the PC sent no pause command. |
| 19:51:44 | The PC sent a seek, as part of the test. The Chromecast sent a new HTTP request. |
| 19:52:22 | `SESSION_SUSPENDED(2256 reason=6)`, then `SESSION_ENDED`. Reason 6 is `CAST_SOCKET_ERROR`. |
| 19:52:24 | The Chromecast did not reply on the network. |
| Then | The photo shows a dark TV with only its red light on. |

Photo: `2026-12-30-tv-off.jpg`. It is not in the repository, because it shows the home of the user.

The probable sequence: the TV went to standby, the Chromecast paused the video, then it lost power.
The reason why the TV went off is not known. Also not known: if the Chromecast gets its power from the TV.
