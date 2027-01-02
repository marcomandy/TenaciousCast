# CLAUDE.md

Instructions for Claude Code in the TenaciousCast repository.

## Language

- Write all repository content in Simplified Technical English: code, comments, documentation, commit messages, log messages, test reports and default UI strings.
- Put Italian UI translations only in `values-it/strings.xml`.
- Chat replies to the user (Marco) can be in simplified technical Italian. Do not put Italian text in the repository, except the UI translation file.
- Simplified Technical English: short sentences (maximum 20 words for instructions, 25 for descriptions), active voice, one instruction for each sentence, simple and consistent words.

## Before each change

- Read `docs/DESIGN.md` before each change.
- If the code must be different from the design, first propose the change to the design document. Update the document in the same commit as the code.
- Work only on the phase that the user selects. Do not add features from later phases.
- Before you add or update a library, check its current version online.

## Architecture rules

- Only the playback controller changes the playback state, through events. The UI, the HTTP server and Cast SDK callbacks never change it directly.
- Call the Cast SDK only from the main thread and only in `:cast`.
- Do SMB and HTTP I/O only on `Dispatchers.IO`.
- `:core`, `:smb` and `:server` have no Android dependency.
- The rest of the app must not know which `CastGateway` is active.

## Code quality

- For each bug fix, first write a test that reproduces the bug.
- Do not ignore exceptions. Log each one with the state, the load ID and the cause.
- Never write passwords or tokens to logs.

## Network drive safety

- Never change, rename or delete videos on a network drive.
- The app writes only these files: `.<video>.progress.json`, `.tenaciouscast-library.json` and their `.tmp` files.
- Each file that the app writes to a drive starts with a dot.
- In tests, use only the Samba test share on the PC. Never use the real network drive.

## Test lab

The test lab lets you run device tests yourself. See "Test lab" in `docs/DESIGN.md`.

- The Android test phone connects with `adb` over Wi-Fi. Its rear camera points at a TV with a Chromecast.
- The phone, the PC and the Chromecast are on the same home Wi-Fi network.
- Run device tests yourself. Use the oracles in this order: Cast status from the PC, app logs, camera frames.
- The camera needs the screen on. During screen-off tests, use the Cast status and the logs.
- If a test needs a physical step (for example unplug the Chromecast), tell the user the exact step and wait. Then check the result yourself.
- Do not report a test as passed without evidence. Write each run to `docs/test-reports/<date>-<test-id>.md`.
- Do not reboot or reset the Chromecast with software commands. Do not change router or network settings.
- Do not install or remove apps on the phone, except TenaciousCast and its test lab app.
- At the end of each test, restore Wi-Fi, battery state and screen settings.
- If `adb` disconnects after a Wi-Fi test, run `adb connect` again before you continue.

## Private data

- `CLAUDE.local.md` contains the private data of the home network and the real drive. Git ignores it. Never copy its values to a commit.

## Commands

Build and test on the PC. Set `JAVA_HOME` to a JDK 17 or later. Set `sdk.dir` in `local.properties`.

- Build: `./gradlew :app:assembleDebug :testlab:assembleDebug`
- All tests: start the test share. Then run `SMB_TEST_HOST=127.0.0.1 ./gradlew :core:test :smb:test :server:test :cast:testDebugUnitTest :media:testDebugUnitTest :app:testDebugUnitTest`. The `:media` tests use the `ffmpeg` program of the PC.
- Without `SMB_TEST_HOST`, Gradle skips the SMB tests. A skipped test is not a passed test.

Test lab. The lab files are in `~/.cache/tenaciouscast-lab`. Install `PyChromecast==14.1.1` in a Python environment there.

- Test shares: `tools/testlab/samba.sh start|stop|restart|status`. `videos` is for guests and read-only. `private` and `library` permit writes (user `tester`, password `test-password`).
- The `:smb` tests delete all files in the lab folder `private`.
- Toxiproxy: put the official program at `~/.cache/tenaciouscast-lab/toxiproxy-server`. The `:smb` tests start it.
- Test videos: `tools/testlab/make-videos.sh short|formats|long|library|mixed|peaks|sound|all`. `mixed` is a folder with 8 different formats. `peaks.mp4` has two bitrate peaks. `sound` has audible tones.
- Install: `adb -s <phone> install -r -g app/build/outputs/apk/debug/app-debug.apk` (and `testlab`)
- Control the app: `adb -s <phone> shell 'am start -n com.tenaciouscast.app/.lab.AdbActivity --es action <action> <extras>'`. `AdbActivity` is only in debug builds. It has no screen. Each result goes to the app log.

| Action | Extras | Result |
| --- | --- | --- |
| `drive` | `--es host`, `--ei port`, `--es share`, `--es user`, `--es password` | Tests and saves a drive. Do this one time for each test share. |
| `play` | `--es share videos --es path short.mp4 --es device "<name or IP>" --ei seconds 0` | Plays a video from a saved drive. Without `seconds`, it starts from the saved position. |
| `pause`, `resume`, `stop` | | Same as the UI |
| `seek` | `--ei seconds 300` | Goes to a position |
| `retry` | | Same as the "Try again" button |
| `network` | `--es host 10.0.0.9` | Simulates a change of the phone IP address |
| `search`, `devices` | | Searches for Chromecasts with the network scan. Writes the registry to the log. |
| `add` | `--es host <chromecast>` | Adds a Chromecast by its IP address |
| `simulate` | `--es gateway AUTO`, `CAST_SDK` or `DIRECT`. `--es off CAST_SDK,MDNS,DIRECT_QUERY,NETWORK_SCAN` | Selects the gateway and disables discovery channels, until the process ends |
| `connections` | `--ei count 2` | Number of SMB connections for the next video |
| `profile` | `--es name ULTRA` | Uses the profile of a different Chromecast model, until the process ends. Without `name`, uses the real model. |
| `dolby` | `--es castId <id>`, `--ez enabled true` | Same as the Dolby switch in the picker |
| `copy` | `--ez enabled false` | Disables the copy of videos with a high bitrate, until the process ends |
| `next`, `autoplay` | `--ez enabled true` for `autoplay` | Next video of the queue, automatic next video |
| `writes` | `--es share`, `--ez permitted true` | Permits writes on the drive |
| `root` | `--es share`, `--es path`, `--es kind SERIES` or `MOVIES` | Adds a library root. Without `kind`, removes it. |
| `refresh`, `library` | | Scans all roots. Waits for the scans and writes the classification, status and filters to the log. |
| `mark`, `undo` | `--es share`, `--es path`, `--ez watched true` | Marks a video or all videos below a folder |
| `correct` | `--es share`, `--es path`, `--es kind SEASON`, `--ei season 2` | Corrects a folder |
| `progress` | `--es share`, `--es path` | Saved position and resume position |
| `speed`, `verify` | `--es share`, `--es path` | SMB speed. SHA-256 of the full file through the HTTP server. Use a file that plays directly: a conversion changes the bytes. |

- The app must be open one time before `play`, because the Cast SDK scan starts with the app.
- Clear the Chromecast registry: stop the app, then `adb -s <phone> shell "run-as com.tenaciouscast.app sh -c 'rm databases/cast.db*'"`
- Close the app as a swipe does: find the task with `am stack list`, then `am stack remove <task>`
- Cast status: `tools/testlab/cast-status.py --host <chromecast> --interval 10 --count 6`
- Cast event recorder for long tests: `tools/testlab/cast-watch.py --host <chromecast> --hours 2.2`
- Raw Cast messages, with no URLs or titles: `tools/testlab/cast-record.py --host <chromecast> --hours 2.2`. The `requestId` is a hint for the source of a command. See "External pause" in `docs/DESIGN.md`.
- Kill the app as Android does: `adb -s <phone> shell 'run-as com.tenaciouscast.app kill -9 $(pidof com.tenaciouscast.app)'`. Two `am crash` in a short time delay the restart by 30 minutes.
- Seek test: `tools/testlab/cast-seek.py --host <chromecast> 400 60`
- TV photo: `PHONE=<phone> tools/testlab/capture.sh <name> <folder>`. Take it only during playback: the idle screen of the Chromecast can show private photos.
- App log: `adb -s <phone> pull /sdcard/Android/data/com.tenaciouscast.app/files/app.log`
