# Phase 3 results

Last update: 2027-01-02. **Status: in progress.** The automatic failure tests passed. A 2-hour video played to the end with the app closed and the screen off, with both gateways. The three physical tests are not complete.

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

## Limits

- If the phone has no connection to the Chromecast, "Stop" closes only the app. The TV plays until its buffer is empty.
- After a kill, the saved position can be 10 s old. This has an effect only if the player on the TV closed.
- The position is lost 30 minutes after a pause or an interruption. Phase 4 saves it.
- Files with high bitrate peaks can stop for some seconds on a slow network. Phase 5 adds the check and the copy before playback.
