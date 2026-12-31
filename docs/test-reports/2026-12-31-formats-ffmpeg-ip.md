# Formats, FFmpeg and connection by IP, 2026-12-31

Same phone (Snapdragon 660) and Chromecast (model name `Chromecast`) as in the other tests. The phone was on battery power.
`tools/testlab/make-videos.sh formats` makes the samples. Each sample is 60 s, 1080p30 (XviD: 720x406).

## Direct playback, no conversion

| Sample | Cast status | Camera |
| --- | --- | --- |
| MKV, H.264 and AC-3 | `PLAYING` | Picture is correct |
| MKV, H.264 and E-AC-3 | `PLAYING` | Not checked |
| MKV, H.264 and DTS | `PLAYING` | Picture is correct |
| MKV, H.264 10-bit and AAC | `PLAYING` | Picture is correct |
| MKV, HEVC 10-bit and AC-3 | `PLAYING` | **Black screen** |
| AVI, XviD and MP3 | `PLAYING` | **Black screen** |

Photo: `2026-12-31-formats-tv.jpg`. It is not in the repository, because it shows the home of the user.

From left to right: AC-3, DTS, H.264 10-bit, HEVC 10-bit, XviD.

- The Cast status shows `PLAYING` and no error when the Chromecast cannot decode the video. The app cannot detect this problem from the status.
- The tests did not check the audio. The sample audio is almost silent. A format with no audio also shows `PLAYING`.
- The app sent the type `video/mp4` for all samples.
- A photo taken after these tests shows a correct picture. Thus the TV was on.

## FFmpeg on the phone

Library: `dev.ffmpegkit-maintained:ffmpeg-kit-full` 8.1.9, checked online on 2026-12-31.
All necessary codecs are present: AC-3, E-AC-3, DTS, TrueHD, FLAC, H.264, HEVC, MPEG-4, `h264_mediacodec`, AAC, WebVTT.
The input and the output were on the phone storage. Each run was 60 s of video, one time.

| Action | Time | Speed |
| --- | --- | --- |
| Remux MKV to MP4 | 0.9 s | 67x |
| Audio only, DTS to AAC | 7.9 s | 7.6x |
| Full, XviD 720x406 | 16.3 s | 3.7x |
| Full, H.264 10-bit 1080p, software decoder | 52.7 s | 1.1x |
| Full, HEVC 10-bit 1080p, software decoder | 57.7 s | 1.0x |
| Full, HEVC 10-bit 1080p, `hevc_mediacodec` decoder | 41.4 s | 1.4x |

- `h264_mediacodec` needs `-pix_fmt nv12` on this phone. The encoder does not start without it.
- A full transcode of a 2-hour 1080p movie takes approximately 1.5 to 2 hours. Long runs can be slower, because of heat.
- The output of the HEVC run is H.264 Baseline, level 4.0, 60.0 s.

## Connection by IP address

- **From the PC:** 5 of 5 direct mDNS queries to the Chromecast address got a unicast reply with its name and model.
- **From the PC:** pychromecast connected by IP address in all tests of phase 0, with no discovery.
- **From the phone:** the first attempts failed with `EPERM`. The phone blocked the network for the test lab app. The user then allowed it.
- **From the phone, after this:** the first mDNS query got a direct reply. The app connected by IP address in 155 ms.
  It opened the Default Media Receiver and loaded `short.mp4` from the PC. `PLAYING` came after 1.6 s. The position was 7.7 s after 8 s.
- This test did not use the Cast SDK. Thus `DirectCastGateway` is possible.

Command:

```bash
adb shell am start -n com.tenaciouscast.testlab/.SpikeActivity --es mode cast --es host <chromecast> --es url http://<pc>:8897/short.mp4
```
