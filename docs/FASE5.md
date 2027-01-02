# Phase 5 results

Last update: 2027-01-02. **The exit criterion passed on the H.264-only models. The 4K model is not verified**, because no 4K Chromecast was available. See "Check on a 4K Chromecast".

Full report: [phase 5 tests](test-reports/2027-01-02-phase5.md).

## Content

| Module | Content |
| --- | --- |
| `:core` | Results of FFprobe, device profiles, selection of the action, FFmpeg command, long preparation and next video in the state machine |
| `:media` (new) | FFmpeg in its own process, conversions, cache, copy during playback |
| `:app` | Analysis in the library index and in the phone database, limits for battery and temperature, progress in the notification and on the Control screen, Dolby switch in the Chromecast picker |
| Test lab | `make-videos.sh mixed`, `peaks` and `sound`. New actions `profile`, `dolby` and `copy` of `AdbActivity`. |

New library: `dev.ffmpegkit-maintained:ffmpeg-kit-full` 8.1.9 (LGPL). The app now needs a 64-bit phone. The debug APK has approximately 55 MB.

## Decisions

The user approved the changes to the design before the work. `docs/DESIGN.md` contains them. These details were decided during the work, without a separate approval:

- **Closed player during a conversion.** The Chromecast closes an idle player after some minutes. The app ignores this during a conversion, and opens the player again when the video is ready. It never replaces a different app.
- **The preparation of the next video starts 10 s after the start of playback.** The current video fills its buffer first.
- **The copy of a video with a high bitrate is polite.** The Chromecast has priority on the Wi-Fi. See finding 2.
- **If Android stops the FFmpeg process,** the app starts the same command again, two times at most.

## Findings

1. **The Chromecasts play more than the documentation says.** Generations 1 and 3 play MKV. Generation 1 also played a 1080p30 file with level 5.1.
2. **A fast copy is worse than no copy.** The first version took the Wi-Fi from the Chromecast, and the video stalled after a seek. The repaired version stays only 4 MB ahead until the Chromecast has sufficient video. The benefit at bitrate peaks is not proven: the Wi-Fi speed changed more between the runs than between the versions.
3. **A fault of phase 3.** A drive that goes off can send an SMB error without an exact cause. The app stopped permanently. It now tries again.
4. **An analysis takes 1 to 8 s** at the first playback of a file. The next time, the result comes from the library index or from the phone.
5. **Full conversion:** approximately 1.2 times real time for 1080p HEVC with 10 bits during playback, and 2 to 3 times for SD videos.

6. **The Wi-Fi of a Chromecast can be the limit.** During the last test, the 3rd generation Chromecast received only 0.3 to 0.6 MB/s from the phone. The 1st generation on the same TV had a good connection. No conversion repairs this.

## Limits

- A full conversion of a movie with HEVC takes approximately the duration of the movie. Start it early, or let the queue prepare it.
- HDR videos do not play on models without HDR. The queue stops with a message.
- The app cannot tell Chromecast generations 1, 2 and 3 apart. Thus a 1080p60 video gets a conversion also for generation 3.
- If the third error at the same position comes from the network, the app can select a conversion that is not necessary. It remembers this for the file and the profile.
- A conversion that Android stopped with the app starts again from the beginning.
- There is no screen for the cache. Phase 8 adds the setting.

## Check on a 4K Chromecast

This takes approximately 10 minutes. It needs a Chromecast Ultra, a Chromecast with Google TV 4K or a Google TV Streamer, and a 4K or HDR TV.

1. Open a video with HEVC in the app. Select the 4K Chromecast.
2. Look at the Control screen before playback. It must show "Preparing the video" or nothing. If it shows "Converting the video", the app does not know the model.
3. Check the picture, the colors and the sound for one minute. Status `PLAYING` is not sufficient: a Chromecast can show a black picture with no error.
4. Do the same with a 2160p video and with an HDR video, if you have them.
5. Play a folder with mixed formats. All videos must play with no action.

If a step fails, send the app log and the model name to Claude Code. The line `Plan:` in the log shows the profile and the action.

## Manual tests for the user

| ID | Test | Expected result |
| --- | --- | --- |
| M1 | Set the TV volume low. Play the folder `sound` of the test share `videos`. Listen to each of the 8 videos. | A regular tone in all 8 videos, on both Chromecasts |
| M2 | Play a real folder with different formats, in the evening, with the phone locked | All videos play in order. Between two videos there can be a wait with the progress in the notification. |
| M3 | Look at a fast scene of a converted real video. Look at the lips during a dialog after 30 minutes. | The motion is regular. Picture and sound are together. |
| M4 | In the Chromecast picker, set Dolby on for one Chromecast. Play `03 ac3.mkv` and `04 ac351.mkv`. | With sound, leave it on. With no sound, set it off. |
| M5 | Play a folder whose next video needs a conversion. Turn phone Wi-Fi off during playback, wait 2 minutes and turn it on. | The video continues. The preparation of the next video also continues. |
| M6 | Install the app on a second phone. Add the same drive and the same folders. This is M4 of phase 4. | The library, the corrections and the positions are there |

M5 also covers the test M5 of phase 4.

## First message for phase 6

```text
Read CLAUDE.md, CLAUDE.local.md, docs/DESIGN.md and docs/FASE5.md. Work only on phase 6 (Chromecast switch), from the branch develop. Phase 5 is complete. The 4K model is not verified yet.

Results of the manual phase 5 tests: M1 ..., M2 ..., M3 ..., M4 ..., M5 ..., M6 ...
Check on a 4K Chromecast: not done / done with model ...

Goals:
- Switch from one Chromecast to another in the app, with no loss of position. The old device plays until the new one can receive the video.
- If the profile of the new device needs a different file, convert it while the old device continues. Show the progress.
- If the switch fails, go back to the old device at the same position and show a message.
- A second switch during the first one replaces the target. The sequences do not overlap.
- Support a move that starts from Google Home.
- The next video is prepared for the new device.
- The recovery of phase 3, the queue and positions of phase 4 and the conversions of phase 5 must continue to work.

Rules:
- Addresses, devices and permissions are in CLAUDE.local.md. Put no private data, device name or video title in commits.
- Never change, rename or delete my files on the real drive. Write converted files only on the phone.
- Do not turn off the phone Wi-Fi with adb. Tell me the physical step and wait.
- For each fault, write the test first. Commit on develop after each complete and tested step.
- No features of later phases: subtitles, settings.

Before you write code: check the library versions online, propose a plan and the necessary design changes, and wait for my approval.

Exit criterion: 20 consecutive switches pass, with a maximum position error of 5 s, also between profiles that need different files. Both of my Chromecasts use the same profile. Thus tell me how you check that part.
At the end: docs/FASE6.md, the list of tests that I must do, and the message for phase 7.
```
