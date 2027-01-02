# Phase 4 results

Last update: 2027-01-02. **The exit criterion passed.** The test library gets the expected classification. The filters and "mark as watched" are correct. A series with 2 seasons plays in order with no action. The position stays after a reinstall.

Full report: [phase 4 tests](test-reports/2027-01-02-phase4.md).

## Content

| Module | Content |
| --- | --- |
| `:core` | Progress files, pending writes, queue, name rules, library classification, scan, library index |
| `:smb` | Small files with the `.tmp` sequence. Separate connections for control and for lists. |
| `:app` | Room database, permission for writes, Home, Series, Series detail and Movies screens, corrections, next video, autoplay |
| Test lab | Share `library`, `make-videos.sh library`, new actions of `AdbActivity`, `cast-watch.py --queue` |

Room 3.0.3 and KSP 2.3.16 are now also in `:app`. No other library was added or updated.

## Decisions

The user approved these changes to the design. `docs/DESIGN.md` contains them.

| Topic | Decision |
| --- | --- |
| Permission | The app asks one time for each drive before it writes. Without permission, the positions stay on the phone. |
| Queue | It is part of the saved playback state. A process kill does not lose it. |
| End before the real end | This is a failure, not the end of the video. The next episode does not start. |
| New root | The app shows the index on the drive first, then always scans |
| Season folder | The folder is stronger than the season in the file name |
| Loose video in a category | A series with one episode |
| Movie categories | Known names, or folders that contain a collection |
| `CD1`/`CD2` | Always one movie. `Part 1`/`Part 2` only if the folder has no other video. |

These details were decided during the work, without a separate approval:

- Two files with the same episode number are two versions. The queue plays one version, if possible not HEVC. Without this rule, the episode plays two times.
- The index contains the file list and the corrections, not the tree. Thus better rules apply without a new scan.
- A first scan that Android stopped starts again with the app.

## Findings

1. **Patterns on Android.** Android refuses a regular expression with a `}` that has no escape. The PC accepts it. The app stopped when it opened the library. A unit test now checks all name patterns.
2. **Recovery from phase 3.** Each reload without progress went 5 s further back. Three stalls on a slow network looked like a damaged file. Both faults are repaired.
3. **Speed.** 40 episodes are marked on the drive in less than 2 s. A scan of 51 videos takes 1.4 s on the test share.

## Limits

- The files in the queue are not checked before playback. A file with HEVC or E-AC-3 can show a black picture or have no sound. Phase 5 adds the check.
- The library does not refresh by itself. New files and the progress of other phones show after "Refresh".
- If an episode is in the wrong season folder, it shows in that season. Move the file, or correct the folder.
- A correction applies to a folder, not to one file.
- The drive keeps the positions only if the user permits writes. Without permission, a reinstall loses them.

## Manual tests for the user

| ID | Test | Expected result |
| --- | --- | --- |
| M1 | Add the real series and movie folders to the library. Look at the lists. | The names and seasons are correct. Use "Correct" for the wrong ones. |
| M2 | Permit writes for the real drive in Folders. Play a video for 2 minutes and stop it. | The file `.<video>.progress.json` is next to the video. The video did not change. |
| M3 | Play a real series in the evening, with the phone locked and not on the charger | The next episodes start with no action |
| M4 | Install the app on a second phone. Add the same drive and the same folders. | The library, the corrections and the positions are there |
| M5 | Turn phone Wi-Fi off during an episode, wait 2 minutes and turn it on | The video continues, and the queue continues after it |
| M6 | Mark a season as watched, then touch "Undo" | All episodes have their previous status |

## First message for phase 5

```text
Read CLAUDE.md, CLAUDE.local.md, docs/DESIGN.md and docs/FASE4.md. Work only on phase 5 (transcoding), from the branch develop. Phase 4 is complete.

Results of the manual phase 4 tests: M1 ..., M2 ..., M3 ..., M4 ..., M5 ..., M6 ...

Goals:
- Analysis of each file with FFprobe before playback. The result is in the library index.
- Device profiles for all Chromecast models. The app always selects the lowest-cost action.
- Remux, audio only and full transcode with FFmpeg before playback. Cache on the phone with a maximum size.
- Preparation of the next video of the queue during playback.
- The notification and the Control screen show the progress of the preparation.
- The recovery of phase 3 and the queue and positions of phase 4 must continue to work. Positions always refer to the source video.

Rules:
- Addresses, devices and permissions are in CLAUDE.local.md. Put no private data, device name or video title in commits.
- Never change, rename or delete my files on the real drive. Write transcoded files only on the phone.
- Do not turn off the phone Wi-Fi with adb. Tell me the physical step and wait.
- For each fault, write the test first. Commit on develop after each complete and tested step.
- No features of later phases: Chromecast switch, subtitles.

Before you write code: check the library versions online, propose a plan and the necessary design changes, and wait for my approval.

Exit criterion: a folder with mixed formats plays with no user action, on an H.264-only model and on a 4K model. If no 4K model is available, tell me how to check that part.
At the end: docs/FASE5.md, the list of tests that I must do, and the message for phase 6.
```
