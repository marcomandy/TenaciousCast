# TenaciousCast

TenaciousCast is an Android app that casts videos from an SMB1 network drive to a Chromecast. Its primary goal is stability: when you start a video, it plays to the end with no action on the phone.

> **Status:** in development. The app can save drives, browse folders and play a compatible video on a Chromecast. It continues playback after network, drive and process failures. It saves the watched position, plays the next episode and shows a library of movies and series. It converts files that are not compatible before playback, and prepares the next video during playback. See [`docs/DESIGN.md`](docs/DESIGN.md).

## Why

Other apps can cast from a network drive, but they are not stable. They stop when the phone screen is off, they lose the Chromecast, or they do not resume after a network problem. TenaciousCast puts recovery at the center of the design.

## Features

- **Plays from SMB1 network drives.** Other protocols (SMB 2/3, NFS, WebDAV, DLNA) can come later through a common interface.
- **Works with the phone locked.** A foreground service keeps playback active with the screen off.
- **Recovers automatically.** After a Wi-Fi drop, a Chromecast restart or a drive restart, playback continues from the same position.
- **No live transcoding.** The app knows the formats of each Chromecast model. If a file is not compatible, the app converts it before playback starts. It always selects the lowest-cost action: direct play, remux, audio only or full transcode.
- **Remembers what you watched.** Small hidden text files next to the videos keep the position and the watched status. All phones share them.
- **Library of movies and series.** The app identifies series, seasons, movies and collections from the folder structure. Filters: in progress, watched, not started. You can mark an episode, a season, a series or a movie as watched.
- **Plays the next episode automatically,** also across seasons.
- **Switches between Chromecasts** with no loss of position.
- **Reliable Chromecast discovery.** The app keeps a registry of known devices and finds them also when the router drops multicast announcements.
- **Subtitles** (planned): external SRT, VTT, ASS and internal text tracks.

## How it works

The Chromecast cannot read SMB. The phone reads the video from the drive and serves it to the Chromecast through a local HTTP server:

```text
Network drive --SMB1--> Android phone --HTTP--> Chromecast
```

The phone must stay on and connected to the same Wi-Fi network as the Chromecast.

## Requirements

- A 64-bit phone with Android 8.0 (API 26) or later.
- Free space on the phone for converted videos: up to 20 GB. The app always leaves 2 GB free.
- A network drive with an SMB1 share.
- A Chromecast, Chromecast Ultra, Chromecast with Google TV or Google TV Streamer on the same network.

## Security notice

SMB1 does not encrypt traffic and is an obsolete protocol. Use TenaciousCast only on a private home network that you trust.

## Build

Use a JDK 17 or later and the Android SDK. The tests of `:media` also need the `ffmpeg` program. Set `sdk.dir` in `local.properties`. Then run:

```bash
./gradlew :app:assembleDebug
```

## Development

This project is developed with Claude Code.

- [`CLAUDE.md`](CLAUDE.md): rules for Claude Code.
- [`docs/DESIGN.md`](docs/DESIGN.md): design document and development plan.
- `docs/test-reports/`: device test results.

Device tests run in a home test lab: an Android phone connected with `adb` over Wi-Fi, with its rear camera on a TV with a Chromecast. All devices are on the same Wi-Fi network. Test videos come from a local Samba container, never from the real drive.

## Distribution

TenaciousCast is a personal project. It is not on Google Play. Install it directly from a build.

## License

Not decided yet.
