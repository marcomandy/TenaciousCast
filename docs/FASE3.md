# Phase 3 results

Last update: 2027-01-02. **The exit criterion passed:** all failure tests of the design pass, except those of later phases. A 2-hour video plays to the end with the app closed and the screen off, with both gateways.

Full report: [phase 3 tests](test-reports/2027-01-02-phase3.md).

## Content

| Module | Content |
| --- | --- |
| `:core` | States "Recovering" and "Waiting", failure table, stall check, attach, limits for attempts |
| `:cast` | `DirectCastGateway` joins an open player. `AutoCastGateway` uses it for each recovery and searches for the Chromecast again. |
| `:server` | The token can stay the same after a restart of the process |
| `:app` | Saved playback state (encrypted), network monitor, service restart, "Try again" button with text |
| Test lab | `cast-record.py`, and the `retry` and `network` actions of `AdbActivity` |

No library was added or updated.

## Decisions

The user approved these changes to the design. `docs/DESIGN.md` contains them.

| Topic | Decision |
| --- | --- |
| Video URL | The port and the token stay the same during a recovery. The saved token is encrypted. |
| Video that still plays | Attach with no reload |
| Different app on the TV | Stop. Do not take control back. |
| Video in pause | Connect again, but never start playback |
| Slow network | This is not a stall for the first 60 s |
| Three failures at the same position | Stop the automatic attempts and show the error |
| "Waiting" | 30 minutes maximum |

## Findings

1. **The Chromecast continues by itself.** If the URL stays the same, it reads again after an interruption. Thus the app attaches, and the picture does not restart.
2. **Source of a pause.** The TV remote control gives a pause with the raw `requestId` 1. The Cast SDK of the app gives a large number. Other senders can also use small numbers. Thus the value is a hint, not a proof. Other phones on the network can send a pause from their system controls.
3. **Service restart.** Android started the service 20 s and 32 s after a kill. After two crashes in a short time, it waits for approximately 30 minutes. Then the user must open the app.
4. **Cast SDK status.** The SDK does not report a status that did not change. The app must use the reply to each request.

5. **"Casting stopped" is not a user decision.** The Cast SDK also reports it when the phone loses Wi-Fi. The app must ask the Chromecast.
6. **Time of the recovery.** After a Wi-Fi interruption, the Chromecast itself can wait 16 s before it reads again. The app cannot make this shorter without a reload.

## Limits

- If the phone has no connection to the Chromecast, "Stop" closes only the app. The TV plays until its buffer is empty.
- After a kill, the saved position can be 10 s old. This has an effect only if the player on the TV closed.
- The Chromecast closes a paused player after approximately 20 minutes. Then the app stops, and the position is lost. It is also lost 30 minutes after an interruption. Phase 4 saves it.
- Files with high bitrate peaks can stop for some seconds on a slow network. Phase 5 adds the check and the copy before playback.
- "Blocked multicast" is only a simulation in the app. The router did not block it.
- The notification in the state "Waiting" and the end of "Waiting" after 30 minutes have no device test. Unit tests cover the 30 minutes.

## Manual tests for the user

| ID | Test | Expected result |
| --- | --- | --- |
| M1 | Play a full movie from the real drive, with the phone locked and not on the charger | It plays to the end. If it stops, write down the time. |
| M2 | Restart the network drive during playback | Playback continues within 30 s after the drive is available |
| M3 | Stop the video from the Google Home app | The app stops. The video does not start again. |
| M4 | Turn Wi-Fi off for 12 minutes, then on | The app shows "Waiting" in the notification. Then it continues by itself. |
