# Phase 1 results

Last update: 2026-12-31. **The exit criterion passed:** the tests pass on Samba SMB1 and on `Range` reads, also above 4 GB.

Full report: [phase 1 tests](test-reports/2026-12-31-phase1.md). The real network drive was not tested in this phase.

## Content

| Module | Content |
| --- | --- |
| `:core` | `NetworkSource`, common errors, read-ahead, retries, list of files that the app can write |
| `:smb` | jcifs implementation: list, stat, block reads, small file writes |
| `:server` | `GET` and `HEAD`, ranges, token, 64-bit sizes, maximum of two responses for each video |
| `:app` | Drives and Folders screens. Credentials encrypted with an Android Keystore key. |
| `:app`, debug only | The playback code of phase 0, connected to the new modules. Phase 2 removes it. |

## New libraries

Checked online on 2026-12-31. The exact versions are in `gradle/libs.versions.toml`.

| Library or tool | Version |
| --- | --- |
| Compose BOM | 2026.09.00 (Compose 1.12.1, Material 3 1.4.0) |
| Activity / Lifecycle | 1.13.1 / 2.11.1 |
| Navigation 3 | 1.2.2 |
| DataStore / kotlinx-serialization | 1.3.0 / 1.13.0 |
| Toxiproxy (PC only) | 2.13.0 |

Compose 1.13 needs `compileSdk 37.1`. The PC has only 37.0. Install the platform 37.1 before you update Compose.

## Findings

1. **jcifs can make files.** `openRandomAccess("r")` makes an empty file if the file does not exist and the share permits writes. The code of phase 0 had this problem. `:smb` now opens files in a safe sequence, and a test checks this.
2. **jcifs hides missing folders.** It gives an empty list for a folder that does not exist. `:smb` now gives "not found".
3. **Ktor in a coroutine block.** In a coroutine scope, Kotlin selects `CoroutineScope.embeddedServer`. The block then waits for the end of the server. The server code is outside such a block.
4. **Silent connection.** The 10 s read timeout finds a connection that is open but sends no data. The read then continues on a new connection.
5. **SMB speed.** This time, the phone read 7.93 MB/s with two connections. In phase 0, it was 5.70 MB/s. Four connections gave 10.80 MB/s, thus 36% more than two. Measure this again on the real drive before you change the number of connections.

## Limits

- The user must type the share name. The app does not list the shares of a drive.
- The Folders screen uses alphabetical order. Thus `Episode 10` comes before `Episode 2`. Phase 4 adds natural order.
- To save a change to a drive, the drive must be on. The app always tests the connection first.
- In debug builds, the app shows on top of the lock screen. The test lab needs this. Release builds do not do this.

## Tests that stay open

| ID | Test | Mode |
| --- | --- | --- |
| U1 | Add the real drive in the app, with its real user name or guest access | The user types the credentials on the phone |
| U2 | Open real folders, also with many files and accented names. Compare them with a PC. | User |
| U3 | Turn Wi-Fi off, open a folder, turn Wi-Fi on, tap "Try again" | User |
| U4 | Read speed on the real drive with the new modules | Automatic, if the user gives a file address with guest access |
| U5 | Use the app with large text and with the dark theme | User |
