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

## Commands

Add the build, test and test lab commands here in phase 0. Keep this section current.
