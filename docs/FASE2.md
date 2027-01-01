# Phase 2 results

Last update: 2027-01-01. **The exit criterion passed:** a compatible file plays to the end with the app closed and the screen off, with the Cast SDK and with `DirectCastGateway`. The checks used the Cast status, the app log and the camera. The videos were 4 min 30 s and 10 min long.

**An additional 2-hour run did not pass.** The Chromecast went to `PAUSED` after 1 h 41 min. The app did not send this command. The cause is not known.

Full report: [phase 2 tests](test-reports/2027-01-01-phase2.md).

## Content

| Module | Content |
| --- | --- |
| `:core` | `CastGateway`, `PreparedMedia`, state machine, `PlaybackController`, `FakeCastGateway` for tests |
| `:cast` | Cast SDK gateway, `DirectCastGateway`, automatic selection, Chromecast registry (Room), five discovery channels |
| `:app` | Playback service, notification with MediaSession, Control screen, Chromecast picker, manual add by IP address |
| `:app`, debug only | `AdbActivity`: playback commands through `adb`. It replaces the code of phase 0. |

The state machine is a pure function: state and event in, new state and commands out. Phase 3 can add states without a change to the gateways.

## New libraries

Checked online on 2027-01-01. The exact versions are in `gradle/libs.versions.toml`.

| Library or tool | Version | Minimum `compileSdk` |
| --- | --- | --- |
| Room 3 (`androidx.room3`) | 3.0.3 | 37.0 is sufficient |
| KSP | 2.3.16 | Not applicable |

The app does not use Media3 or a protobuf library. The platform `MediaSession` is sufficient. The Cast v2 messages have only a small number of fields, thus `:cast` has its own codec.

## Decisions

The user approved these changes to the design. `docs/DESIGN.md` contains them.

| Topic | Decision |
| --- | --- |
| Fifth discovery channel | Scan of port 8009 in the home network |
| Chromecast in the state "Searching" | The user can select it. After 15 s of SDK scan, the app uses the direct gateway. |
| External pause | The app never restarts playback by itself. "TV off" changes only the message. |
| Connection that ends before the load | New attempts after 1 s and 2 s, then an error |
| Failure during playback | State "Interrupted" with "Try again", until phase 3 |
| SMB connections | 4 for each video, after a playback test from the real drive |

## Findings

1. **The drive limits the bitrate.** With 4 connections, a 16 Mbit/s video played with no rebuffer. A 25 Mbit/s video stopped one or two times. Such files need a copy to the cache before playback.
2. **Temporary SDK routes.** During a session, the Cast SDK adds routes with random IDs for the same Chromecast. The app must ignore them.
3. **A different app on the TV.** The Cast SDK reports it as a session end with code 2055. The app must read the reason, not only the code.
4. **Position during a load.** The first status after a load can have position 0. The app keeps the start position until the seek is complete.
5. **Standby values.** This Chromecast does not send the standby and active input values. Thus the app can find "TV off" only from a lost connection.
6. **Pause with no command.** It occurred two times: 6.6 s after the start, and after 1 h 41 min. Phase 0 had the same effect, one time after 1 h 37 min. In the long run, the TV stayed on, and the network and the connection were correct. Thus TV standby is not the cause of that pause. Ask first if a person paused the video.

## Limits

- After an interruption, the HTTP server closes after 30 minutes, also if the TV still plays.
- The app does not continue after Android stops its process. Phase 3 adds this.
- The app keeps the wake lock and the Wi-Fi lock during a pause. After a pause of 30 minutes, it stops playback. In the one long pause that was measured, the Chromecast closed the player earlier, after 20 minutes. In the two cases, the position is lost. Phase 4 saves it.
- The user cannot change the Chromecast during playback, only in the states "Idle" and "Interrupted". Phase 6 adds the switch.
- The app does not check the codecs before phase 5. An incompatible video can give a black screen with the status `PLAYING`.
- Media buttons: the system command had no effect in the test. Headset buttons are not tested.

## Manual tests for the user

| ID | Test | Expected result |
| --- | --- | --- |
| M1 | Start a video. Swipe the app away from recent apps. | Playback continues. The notification stays. |
| M2 | Accept the battery exemption when the app asks for it | The message does not show again |
| M3 | Play a full movie from the real drive, with the phone locked. Do not use the remote control or other phones. | It plays to the end. If it pauses, write down the time. |
| M4 | Turn the TV to standby during playback. Wait 2 minutes. Turn it on again. | The app shows a pause or "TV off". It does not restart playback by itself. |
| M5 | Turn the phone Wi-Fi off for 60 s, then on. Tap "Try again". | The state is "Interrupted". After the tap, playback continues from the same position. |
| M6 | Unplug the Chromecast. Plug it in again. Wait until it starts. Tap "Try again". | The same as M5 |
| M7 | Block multicast on the router. Open the app. Play a video. | The known Chromecast stays selectable. Playback starts within 20 s. |
| M8 | Use the buttons of a headset and of the lock screen | Play and pause work |

M5 and M6 close the open risk of phase 0: find the Chromecast again after an interruption.
