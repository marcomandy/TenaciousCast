# Phase 0 results

Last update: 2026-12-31. **The 2-hour exit criterion passed.** All technical tests for phase 0 are complete, except the tests that the user skipped or moved to a later phase.

The app in `:app` is throwaway code. It has no recovery, because recovery is part of phase 3.

## Library versions

Checked online on 2026-12-30. The exact versions are in `gradle/libs.versions.toml`.

| Library or tool | Version |
| --- | --- |
| Android Gradle Plugin / Gradle | 9.5.3 / 9.9.4 |
| Kotlin / coroutines | 2.5.0 / 1.11.0 |
| `org.codelibs:jcifs` | 2.1.40 |
| Ktor server CIO | 3.6.3 |
| `play-services-cast-framework` / `mediarouter` | 23.0.0 / 1.9.1 |
| SDK | `minSdk 26`, `targetSdk 36`, `compileSdk 37` (`mediarouter` 1.9.1 needs 37) |
| `ffmpeg-kit-full` (test lab app only) | 8.1.9 |
| PyChromecast (PC only) | 14.1.1 |

## Results

Reports, in time order:
[short tests](test-reports/2026-12-30-short-tests.md),
[long playback 1](test-reports/2026-12-30-long-playback.md),
[real drive and MKV](test-reports/2026-12-30-real-drive.md),
[long playback 2](test-reports/2026-12-31-long-playback.md),
[Wi-Fi off](test-reports/2026-12-31-wifi-off.md),
[formats, FFmpeg and IP](test-reports/2026-12-31-formats-ffmpeg-ip.md),
[long playback 3 and real drive](test-reports/2026-12-31-battery-playback.md).

| ID | Test | Result |
| --- | --- | --- |
| P1 | Unit tests: `Range`, HTTP above 4 GB, SMB1 read compared with the local file | Passed on the PC |
| P2 | jcifs on Android: connect and read | Passed |
| P3 | SMB speed with 1, 2 and 4 connections, test share | 3.62, 5.70 and 6.14 MB/s on 2.4 GHz Wi-Fi |
| P4 | Playback on the Default Media Receiver, camera check | Passed |
| P5 | Seek, index at the end of the file, end of video | Passed |
| P6 | Test share stopped for approximately 9 s | Passed |
| P7 | 1 minute of forced Doze, no battery exemption | Passed |
| P8 | File larger than 4 GB for 2 hours, phone locked | **Passed two times:** on a charger and on battery. The first of three runs stopped after 1 h 37 min. |
| P9 | SMB speed from the real drive, 1, 2 and 4 connections | 1.66, 2.59 and 2.83 MB/s |
| P10 | MKV with no remux, H.264 video | Passed in short tests, also with AC-3 and DTS tracks. Audio not checked. |
| P11 | MP4 from the real drive | Passed: 10 minutes, screen off, on battery |
| P12 | Phone Wi-Fi off for 60 s | Partial. The Wi-Fi did not come back until the user turned it on. |
| P13 | FFmpeg codecs and speed | Passed. Full 1080p transcode: 1.0x to 1.4x of real time. |
| P14 | HEVC and XviD with no conversion | Black screen, as expected for this model. The status is `PLAYING`. |
| P15 | Direct mDNS query and connection by IP, from the PC | Passed |
| P16 | Battery exemption with the app button | Passed. The user did it. |
| P17 | Direct mDNS query and connection by IP, from the phone, with no Cast SDK | Passed: connected in 155 ms, `PLAYING` after 1.6 s |

## Findings

1. **`PLAYING` does not prove that there is a picture.** HEVC and XviD give a black screen with no error. The app must decide from the codecs, before the load.
2. **Cast session loss.** In the first long run, a network stall of approximately 30 s ended the Cast session. The video continued, but the app lost control. Phase 3 must attach to the active video with no reload.
3. **Cast session resume.** After the long Wi-Fi outage, the SDK tried to resume the session by itself. It failed because the receiver was closed. The service was alive for the full time.
4. **Pause with no command.** It occurred two times on 2026-12-30. The second time, the TV went off. It did not occur in the two long runs after the user disabled the automatic power-off of the TV. The cause of the first pause is not proven.
5. **Design conflict.** The design treats an external pause as a user decision. A TV that goes to standby can give the same signal. Decide this before phase 3.
6. **Session end 2156.** One time, the session ended immediately after the connection. The next attempt worked. The connection needs a retry.
7. **Wi-Fi lock.** Android 15 changes the high performance lock to a low latency lock. This lock is not active with the screen off. Playback did not need it.
8. **SMB speed.** Two connections are much faster than one. Four connections add little. The real drive gives a maximum of approximately 22 Mbit/s with this phone.
9. **Battery.** One run used 10% in 2 h 05 min. The first run used 15% in approximately 1 h 40 min.
10. **FFmpeg.** `h264_mediacodec` needs `-pix_fmt nv12` on this phone.
11. **Camera.** The timecode is easy to read in the dark and in daylight.

## Tests that stay open

| ID | Test | Status |
| --- | --- | --- |
| T5 | Buttons and device list by hand | The user does it later |
| T2 | App swiped from recent apps | The user skipped it. Phase 3 has this test. |
| T3 | Chromecast unplugged with the screen off | The user skipped it. **This risk of the design stays open:** find the Chromecast again from the background. Phase 3 has this test. |
| T6 | Phone Wi-Fi off for 60 s | Phase 3 has this test. The user must turn Wi-Fi off and on. |
| T7 | 5 GHz network | Skipped. The user does not plan to use it for the Chromecasts. |
| T11 | Camera at different TV brightness levels | Skipped by the user |
| T14 | Audio of AC-3, E-AC-3 and DTS | Do it in phase 5, with a sample that has audible sound |

Use the real network drive in tests only when the user allows it, and only to read.
