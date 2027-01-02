# TenaciousCast: design document

Owner: Marco Mandia · Last update: 2027-01-02

This document uses Simplified Technical English. Keep it in this style when you change it.

## Summary

TenaciousCast is a native Android app in Kotlin. It reads videos from an SMB1 network drive and casts them to a Chromecast. The primary goal is stability: after the user starts a video, it must play to the end with no action on the phone.

The Chromecast cannot read SMB. Thus every byte goes through the phone: network drive → phone → Chromecast. The phone can stay locked in a pocket. It must stay on and connected to the home Wi-Fi.

Three decisions support the design:

- **The app keeps the user intent.** The intent is the video, the position and the Chromecast. To recover from a failure, the app always goes back to this intent.
- **One foreground service owns playback, the HTTP server and the state.** The UI only observes the service.
- **The app does not transcode during streaming.** The file is ready before playback starts, or playback waits.

### How to use this document with Claude Code

1. Keep this document in the repository as `docs/DESIGN.md`. `CLAUDE.md` refers to it.
2. Start one conversation for each phase of the development plan. Start with phase 0.
3. Do not start the next phase before the exit criteria pass in the test lab.
4. If a test shows that this document is wrong, update the document in the same commit.

## Requirements

Each requirement has an acceptance test. The numeric limits are initial proposals. Adjust them after phase 0.

| ID | Requirement | Acceptance test |
| --- | --- | --- |
| R1 | Browse and read videos from an SMB1 share | List a folder with 500 files. Read a file larger than 4 GB to the end. |
| R2 | Transcode only when necessary, and only before playback | A compatible file plays with no transcode. No FFmpeg process works on the video that plays. |
| R3 | Keep watched status and position in text files next to the videos | After the app is reinstalled, the video resumes within 15 s of the correct position. |
| R4 | Work with the phone locked and the app not visible | A 2-hour movie plays with the screen off and no charger. No interruption. |
| R5 | Recover automatically after an interruption | Wi-Fi is off for 60 s, or the Chromecast restarts. Playback continues with no user action. |
| R6 | Play the next video | A folder with 10 episodes plays in order with no user action. |
| R7 | Move playback to a different Chromecast and keep the position | 20 consecutive switches pass. Maximum position error is 5 s. |
| R8 | Identify series, seasons, movies and collections below the selected root folders | The example tree in the "Library" section gets the expected classification with no manual correction. |
| R9 | Filter series and movies by "in progress", "watched" and "not started" | A series with 3 of 10 episodes watched shows only in "in progress". |
| R10 | Mark an episode, a season, a series or a movie as watched | A series with 40 episodes is marked as watched in less than 30 s. A second phone shows the same status. |

Subtitles come in phase 7. Other network drive types come later, through the same interface.

Out of scope: playback on the phone, search by title, download of posters and plots, streaming outside the home network, more than one Chromecast at the same time, iOS.

## Architecture

The playback controller is the only component that makes decisions. The UI, the HTTP server and the transcoder execute commands or send events.

```mermaid
flowchart LR
  NAS["Network drive<br/>videos + progress files"]
  CC[Chromecast]
  subgraph PHONE["Android phone"]
    UI["UI<br/>can close, playback continues"] <--> CTRL["Playback controller<br/>foreground service: state, queue, recovery"]
    CTRL --> SMB["SMB1 reader<br/>read-ahead, auto reconnect"]
    CTRL --> HTTP["Local HTTP server<br/>byte ranges, token URLs"]
    SMB --> HTTP
    SMB --> CONV["FFmpeg transcoder<br/>only when necessary, before playback"]
    CONV --> CACHE["MP4 cache<br/>size limit"]
    CACHE --> HTTP
  end
  NAS -- SMB1 --> SMB
  CTRL <-- progress --> NAS
  HTTP -- HTTP --> CC
  CTRL <-- Cast commands --> CC
```

A compatible file goes from the SMB reader to the HTTP server. A file that needs a transcode goes through FFmpeg and the cache first.

### Stack

| Area | Choice | Reason or constraint |
| --- | --- | --- |
| Language and UI | Kotlin, coroutines, Jetpack Compose | Current standard. Claude Code works well with it. |
| SDK | `minSdk 26`, `targetSdk 36` | Target 37 needs the [`ACCESS_LOCAL_NETWORK`](https://developer.android.com/privacy-and-security/local-network-permission) permission, also for incoming connections. |
| SMB1 | [`org.codelibs:jcifs`](https://github.com/codelibs/jcifs), branch 2.1.x | It still supports SMB1. Version 3.x needs Java 17. Test 3.x on Android before you use it. |
| HTTP server | Ktor server, CIO engine | Native coroutines. We write and test the `Range` handling. |
| Cast | `play-services-cast-framework`, Default Media Receiver | No receiver registration. No receiver to host. |
| Transcoding | [`dev.ffmpegkit-maintained:ffmpeg-kit-full`](https://github.com/ffmpegkit-maintained/ffmpeg), 8.1.x | The original FFmpegKit is retired. This fork is on Maven Central with an LGPL license. |
| Local data | DataStore, and Room 3 (`androidx.room3`) from phase 2 | Room 2 is in maintenance mode. DataStore: drives and settings. Room: pending progress, library, FFprobe results, Chromecast registry. |
| Notification | `MediaSession` and `Notification.MediaStyle` of Android | No Media3: the app has no local player |
| Navigation | Navigation 3 | The app owns the back stack as a list |

Do not use `smbj`. It does not support SMB1. Set the exact versions in `libs.versions.toml` during phase 0.

### Modules

| Module | Responsibility | Android dependency |
| --- | --- | --- |
| `:core` | Models, `NetworkSource` and `CastGateway` interfaces, state machine, compatibility rules, library classification, episode order | No |
| `:smb` | First `NetworkSource` implementation: folder list, block reads, small file writes | No |
| `:server` | HTTP server, `Range`, tokens | No |
| `:media` | FFprobe analysis, FFmpeg transcode, cache. Only for 64-bit phones. | Yes |
| `:cast` | Device registry and discovery. Cast SDK and direct Cast v2 adapters for `CastGateway`. | Yes |
| `:app` | Service, notification, UI, permissions | Yes |
| `:testlab` | Debug-only helper app for the test lab (camera capture) | Yes |

The first three modules are pure Kotlin. Claude Code can test them on the PC with no phone.

`app/src/debug` contains only `AdbActivity` and its tools. It has no screen. It lets the test lab control the app with `adb`, through the same functions as the UI. Release builds do not contain it.

## SMB1 access and HTTP server

On Wi-Fi, latency limits SMB1 more than bandwidth. With sequential reads of approximately 60 KB and a 5 ms round trip, the speed is approximately 12 MB/s. With a 20 ms round trip, the speed drops to approximately 3 MB/s (24 Mbit/s).

### Network sources

The first version supports only SMB1. The rest of the app does not know this, because it uses a common interface. You can add SMB 2/3, NFS, WebDAV or DLNA with a new module. The server, the queue and the recovery logic do not change.

```kotlin
interface NetworkSource {
    val id: String                      // stable: part of cache and progress keys
    val capabilities: Capabilities      // for example canWrite, canReplaceOnRename
    suspend fun check(): SourceHealth   // used by recovery
    suspend fun list(path: String): List<RemoteEntry>
    suspend fun stat(path: String): RemoteEntry
    suspend fun open(path: String): RandomAccessReader   // readAt(offset, buffer), close()
    suspend fun readSmallFile(path: String): ByteArray
    suspend fun writeSmallFile(path: String, bytes: ByteArray)
    fun close()
}
```

- Errors use common types: unreachable, access denied, file not found, read-only, and other source error (for example a full disk). jcifs exceptions do not go out of the `:smb` module.
- An SMB error without an exact cause (status `0xC0000001`) is "unreachable". A drive that goes off can give this error.
- Only "unreachable" is a temporary error. Retries apply only to temporary errors. A wrong password or a missing file gives an error immediately.
- Paths are relative to the share and use `/`. An empty path is the root of the share. A path with a `.` or `..` part is not valid.
- Each `open` uses its own connection. Thus two readers of the same file can read in parallel.
- Read-ahead and retries are above the interface. Thus they apply to all sources.
- `writeSmallFile` hides how each protocol replaces a file. It refuses each name that is not `.<video>.progress.json` or `.tenaciouscast-library.json`. Thus an error in the app cannot replace a video.
- `readSmallFile` accepts the same names. If the main file is missing, it reads the `.tmp` file of an interrupted write.
- Lists and small files use up to 4 connections of their own. Thus a slow write does not delay the recovery checks.
- One test suite checks all implementations. In the first version, do not write code for other protocols.
- If a source is read-only (for example DLNA), keep progress only in the phone database.

### SMB reader

- **Protocol:** with jcifs 2.1.x, set `jcifs.smb.client.minVersion` and `maxVersion` to `SMB1`. The same library also supports SMB 2. SMB 2 is the first natural extension.
- **Open for reads:** jcifs makes an empty file when `openRandomAccess("r")` opens a file that does not exist. First open an input stream without the permission to delete. Then open the file for random access.
- **Address:** use the IP address or the DNS name to connect. Do not use NetBIOS names to connect. They are slow and unreliable on Android.
- **Read-ahead:** use a 32 MB buffer for each HTTP response. Fill it with 4 parallel reads on separate connections. In the phase 2 playback test from the real drive, 4 connections were approximately 20% faster than 2. Two connections were too slow for a 16 Mbit/s video.
- **Seek:** a seek clears the buffer and cancels pending reads. jcifs cannot stop a read that is in progress. Thus the app lets the current block (512 KB) finish and discards it.
- **Errors:** use a 10 s timeout for each read. At the first error, close the connection, open a new one and read the same block again. The HTTP server gets the error only after 30 s of retries.
- **Credentials:** encrypt the user name and password with an Android Keystore key (AES-GCM). Never write them to logs. Also support guest access.

SMB1 does not encrypt traffic and is an obsolete protocol. The app accepts only private network addresses. It shows a warning at the first connection.

### Drive discovery

The user does not have to know the address, the port or the share name. The Add drive form searches the network and shows the shares that it finds. One tap fills in the form.

1. Get the IPv4 address of the phone on Wi-Fi or Ethernet. Never scan a mobile network or a VPN.
2. Try a TCP connection to port 445 of each address in the same /24 network. Use 64 parallel connections and a timeout of 1 s.
3. For each address that replies, ask for the server name with a direct NetBIOS status query (UDP port 137). The name is only a label.
4. List the shares with guest access. Do not show hidden shares (`$` at the end) and printers.
5. If the drive refuses guest access, show the drive. The user types the user name and password, then taps "Show shares".

- jcifs needs `ipcSigningEnforced=false` to list shares for a guest. One share that refuses access must not remove the others from the list.
- Do not show a device that does not accept SMB1. Write the cause to the log.
- The search starts when the user opens the form for a new drive. The user can also start it again, or type all values.
- Direct connections do not need multicast. Thus a router that filters multicast does not stop this search.
- A drive on a different port or in a different network needs manual entry.
- The search uses the `DriveDiscovery` interface in `:core`. The UI does not know the protocol.

### HTTP server

Use one URL format: `http://<phone-ip>:<port>/v/<token>/<videoId>.<extension>`.

- Support `GET` and `HEAD`. Return correct `200`, `206` and `416` responses. Use 64-bit sizes.
- Send `Accept-Ranges: bytes`, `Content-Range`, `Content-Length`, the exact `Content-Type` and CORS headers.
- When the Chromecast closes a connection, treat it as a normal event. This occurs at each seek.
- Serve a maximum of two responses at the same time for each video. A third request closes the oldest response. This limits the memory.
- Use a fixed port, for example 8899. Use fallback ports if it is busy.
- Generate a random token for each video. Keep the token and the port during recovery and after a process kill. Without the token, return `404`. Thus other devices on the network cannot browse the drive.
- Record the time of the last byte served. The stall check (see "Recovery") uses it.
- If the phone IP address changes, send an event to the controller. The controller loads the video again with the new URL.

FFmpeg reads files from the same server on `127.0.0.1`. Thus there is only one read path to make robust.

## Formats and transcoding before playback

Compatibility depends on the Chromecast model. For example, HEVC plays on Chromecast Ultra but not on 3rd generation. Thus the app makes the decision for each video and device pair.

### Device profiles

| Device | H.264 High | HEVC Main/Main10 | Other |
| --- | --- | --- | --- |
| Chromecast 1st and 2nd gen. | up to 4.1: 1080p30 or 720p60 | No | VP8 |
| Chromecast 3rd gen. | up to 4.2: 1080p60 | No | VP8 |
| Chromecast Ultra | up to 4.2: 1080p60 | up to 5.1: 4K60 | VP8, VP9, HDR10, Dolby Vision |
| Chromecast with Google TV | up to 5.1: 4K30 | up to 5.1: 4K60 | VP9 |
| Google TV Streamer | up to 5.2: 4K60 | up to 5.1: 4K60 | VP9, AV1 |
| Nest Hub | up to 4.1: 720p60 | No | VP9 720p60 |
| Nest Hub Max | up to 4.1: 720p30 | No | VP9 720p30 |

Source: [Google Cast supported media](https://developers.google.com/cast/docs/media). The listed video containers are MP4, WebM and MPEG-TS. **MKV and AVI are not listed.** HEVC is not supported in MPEG-TS.

Read the model from `CastDevice.getModelName()`. An unknown model, or the HD version of Chromecast with Google TV, gets the safe profile: H.264 at 1080p30 or 720p60, and stereo AAC audio.

- **Generations 1, 2 and 3 have the same model name,** `Chromecast`. The app cannot tell them apart. Thus they all get the safe profile. The result: a 1080p60 video gets a transcode also for generation 3.
- **Size and frame rate decide, not the level in the file.** Encoders often write a level that is too high. In phase 5, a 1080p30 file with level 5.1 played on generation 1.

### Action for each file

Always select the lowest-cost action that makes the file compatible.

| Condition | Action | Cost |
| --- | --- | --- |
| Container, video and audio are compatible | **Direct** | None |
| Only the container is not compatible (for example MOV with H.264 and AAC) | **Remux** to MP4, no re-encode | One full read: 4 GB at 10 MB/s takes approximately 7 minutes |
| Audio is DTS, TrueHD, AC-3, or has more than two channels | **Audio only** to AAC, copy the video | A little more than a remux |
| The preferred language is not the first audio track | **Remux** with the selected track | Same as remux |
| Video is not compatible (HEVC on 3rd gen., 10-bit H.264, XviD, interlaced, resolution too high) | **Full** transcode to H.264 with the hardware encoder | High. In phase 0: 1.0x to 1.4x of real time for 1080p HEVC. |

- **AC-3 and E-AC-3** also depend on the TV and the audio system. By default, convert them to AAC. A switch for each device enables passthrough. It is in the Chromecast picker.
- **Audio language:** the language of the phone. If no track has it, use the first track. The Settings screen of phase 8 adds a selection.
- **Status is not proof of a picture.** In phase 0, HEVC and XviD gave a black screen, but the Cast status was `PLAYING` with no error. Thus the profile must select the action before the load. The recovery logic cannot detect this problem.
- **Direct MKV** is not documented by Google, but it plays on generations 1 and 3 (tests of phase 0 and 5). Thus all profiles permit it. Without it, each MKV needs some minutes of preparation. If a model refuses an MKV, the app uses the next action by cost.
- **HDR to SDR devices** needs color conversion. The first version shows it as not supported, and the queue stops with a message.
- **Small `.ts` files:** TypeScript source code has the same extension as MPEG-TS. The app ignores `.ts` files below 1 MB.

### Bitrate peaks

The average bitrate is not sufficient to decide. In phase 3, a 1080p video with an average of 8.6 Mbit/s stopped at its peaks (31 Mbit/s for 10 s). The data crosses the same Wi-Fi channel three times: drive to phone, phone to router, router to Chromecast.

| Path, same video section | Speed |
| --- | --- |
| Drive to phone to Chromecast, two different places | 1.15 and 2.0 MB/s |
| Copy on the phone to Chromecast | 2.6 MB/s |
| PC with a cable to Chromecast | 3.4 MB/s |

- **Condition:** a direct video with an average above 8 Mbit/s. The peaks are not in the file header. A search for them would read the full file before playback.
- **Copy during playback:** playback starts immediately, and the app copies the video to the cache. SMB alone is faster (5.6 MB/s in the same test), thus the copy stays ahead. The Chromecast reads only from the copy. Thus each byte is read from the drive one time.
- **The Chromecast has priority.** The copy and the Chromecast use the same Wi-Fi channel. The copy stays only 4 MB ahead until the Chromecast has 10 s of video. Then it stays at most 128 MB ahead. During a pause it has no limit. Its read-ahead in memory is only 2 MB. In the phase 5 tests, a copy with no limit caused more stalls than playback without a copy.
- **Seek:** the copy continues from the new position. Then it fills the gaps.
- **Complete copy:** it stays in the cache. The next playback does not need the drive. An incomplete copy is deleted when playback ends.
- **No space on the phone:** the video plays without a copy.
- If the copy is not sufficient, the user can only see the recovery. A transcode to a lower bitrate is not in phase 5.

### Transcoding rules

1. Analyze the file with FFprobe and save the result. The key is path, size and modification time. The app does this when a video starts, and for the next video of the queue. It does not do this during a scan, because a scan of a large library would take hours.
2. Check the free space. You need the expected output size plus 2 GB.
3. Write to a `.part` file in phone storage. Rename it only when the transcode is successful.
4. Use `-movflags +faststart` for MP4 and `-tag:v hvc1` for HEVC.
5. Check the result: all expected tracks are present, and the duration is within 1 s or 0.5% of the source. If there was no read error, a difference of 5% is permitted, because the duration in an AVI file is often not exact.
6. Show the progress and the estimated time. Then start playback automatically.

Base remux command:

```bash
ffmpeg -i "http://127.0.0.1:8899/v/TOKEN/ID.mkv" \
  -map 0:v:0 -map 0:a:N -sn -dn -c copy \
  -movflags +faststart -f mp4 ID.part
```

For audio only, use `-c:a aac -ac 2 -b:a 192k`. For a full transcode, use the filter `format=nv12` and `-c:v h264_mediacodec`. The phase 0 phone needs `nv12`. Always stay within 1080p30 with stereo AAC audio. Thus one transcoded file plays on all models. Only a Nest Hub needs its own file with 720p.

- A source with 50 or 60 frames each second gets half of its frames. Thus the motion stays regular.
- Interlaced videos go through `yadif`. Videos with pixels that are not square (DVD, DV) get square pixels.
- Bitrate: 6 Mbit/s for 1080p, 3.5 Mbit/s for 720p and 1.8 Mbit/s for SD.
- Large videos use the hardware decoder. If it fails, the app tries again one time with the software decoder.

**Process:** FFmpeg runs in its own process, `:media`. The playback service holds a connection to it, thus it has the same priority. A crash of FFmpeg, or a lack of memory, does not stop playback. If FFmpeg does not react to a stop in 5 s, the app closes this process. If Android stops the process, the app starts the same command again, two times at most.

**Read errors:** FFmpeg does not report the cause of a read error, and it can report success for an input that ended too early. Thus the local HTTP server remembers the error of the drive. During a conversion, a read tries again for 10 minutes, because a new start costs more.

**Cache:** the limit is 20 GB, and 2 GB always stay free. Phase 8 adds a setting for the limit. The cache deletes the least recently used files first. It never deletes the current video or the next video. The file name is a hash of the source file (drive, path, size, time) and the action. Thus a changed source file never uses an old result.

### Prepare the next episode

When an episode plays, the app analyzes the next episode. If necessary, it transcodes it in the background. This is not live transcoding, because the current file is already ready.

- **The current video has priority.** The work starts 10 s after the start of playback. The background transcode uses fewer connections to the drive. It pauses if the buffer of the current video goes below 50%.
- **Battery and temperature:** a full transcode runs only if the phone is charging, or if the battery is above 30%. It pauses above 42 °C, or if Android reports a severe temperature. A remux and an audio conversion have no such limit, because they use little power.
- **End of the current video:** the transcode becomes urgent. It does not wait for the buffer, the battery or the temperature, and it does not start again from zero.
- **Errors:** after a temporary error, the app tries again each minute. The Control screen shows the error. When the current video ends, the app always tries again.

## Subtitles

Subtitles come in phase 7. The structure supports them from phase 2. Preparation returns a `PreparedMedia` object with the video and a list of text tracks. The list is empty at first.

| Source | Processing |
| --- | --- |
| `.srt` or `.vtt` file next to the video | Convert to WebVTT before playback |
| `.ass` or `.ssa` file | Convert to WebVTT. Styles are lost. |
| Text tracks in MKV or MP4 | Extract with FFmpeg during preparation |
| Image tracks (PGS, VobSub) | Not supported: they need a video re-encode |

- **Match:** same name as the video, with an optional language. Example: `Movie.it.srt`.
- **Encoding:** detect UTF-8 and Windows-1252 (frequent in Italian files). Always serve UTF-8.
- **Delivery:** the HTTP server serves WebVTT with CORS headers. [Cast requires CORS for subtitles](https://developers.google.com/cast/docs/media). Declare the tracks when you load the video.
- **Selection:** preferred language in settings. The user can change or disable the track from the Control screen with no reload.
- **Recovery and device switch:** the active track is part of the user intent. The app applies it again.
- **Errors:** a bad subtitle does not stop the video. The app shows a message and continues.

## Background operation

This is the largest risk of the project. If Android suspends the network or the CPU, the video stops when the Chromecast buffer is empty.

| Mechanism | Choice | Reason |
| --- | --- | --- |
| Playback service | Foreground, types `mediaPlayback` and `connectedDevice` | The [documentation](https://developer.android.com/develop/background-work/services/fgs/service-types) gives no time limit for these types. |
| Transcode | A separate process, connected to the playback service. No foreground service of its own. | The type `mediaProcessing` has a [limit of 6 hours in 24 hours](https://developer.android.com/develop/background-work/services/fgs/timeout) and needs Android 15. |
| Battery optimization | Ask for the exemption at first start | With the screen off, [Doze](https://developer.android.com/training/monitoring-device-state/doze-standby) suspends network access and ignores wake locks. The exemption allows them. |
| CPU | `PARTIAL_WAKE_LOCK` only during playback, recovery and transcode | Prevents a stop with the screen off. No battery use when idle. |
| Wi-Fi | `WifiLock` together with the wake lock | The mode that works with the screen off depends on the Android version and the manufacturer. On Android 15, the system changes `WIFI_MODE_FULL_HIGH_PERF` to low latency mode. That mode is not active with the screen off. See `docs/FASE0.md`. |
| Restart after a kill | `START_STICKY` and intent saved to storage | The battery exemption [allows a foreground service start from the background](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start). |

- The service starts when the user taps play, while the app is visible.
- Use one notification only. Create it with `MediaSession`: play/pause, ±10 s, next, stop. Disable the Cast SDK notification and media session, so there are not two.
- In pause, and in the state "Waiting", the service stays active for 30 minutes. Then it saves the position and releases all resources.
- Samsung, Xiaomi and other manufacturers add their own limits. The app has a screen that checks the exemption and the permissions, and opens the correct settings.

The app is for personal use and is installed directly. Thus it can ask for the battery exemption. Google Play limits this request.

## Chromecast discovery

The app does not depend on one discovery method. When the app sees a Chromecast one time, it adds the device to a registry. If the network announcement is missing, the app finds the device in other ways.

Standard discovery uses mDNS: multicast announcements on port 5353. Routers, mesh repeaters, IGMP snooping, band steering and client isolation can drop or filter them, also when all devices are on. This is why some apps see one device and not another, or only the Nest devices.

### Five channels, one registry

| Channel | How it works | When it helps |
| --- | --- | --- |
| Cast SDK | `MediaRouter` with active scan. It starts when the app opens. The service keeps it on during playback. | Always: it is the official way to open a session |
| Own mDNS | Parallel browse of `_googlecast._tcp`, with `MulticastLock`. Queries repeat every 10 s for 1 minute. | When the SDK is slow or misses an announcement |
| Direct mDNS query | Unicast mDNS query to the known IP address. The reply comes back directly. | When the router drops multicast. Test it in phase 0. |
| IP probe | TCP connection to port 8009 of the known IP address | Shows if the device is on and reachable, also when it does not announce itself |
| Network scan | TCP connection to port 8009 of each address in the same /24 network, as in "Drive discovery" | Finds devices that the app never saw, when the router drops multicast |

The network scan starts when the picker opens, and when the user taps "Search again". It never runs during playback. For each address that replies, the app gets the identity: Cast ID, name, model and capabilities. It uses a direct mDNS query first. If there is no reply, it sends `GET_DEVICE_INFO` on port 8009. The capabilities show if the device has video.

The registry is in Room. For each device it keeps: Cast ID, name, model, last IP address, last seen time and the channel that saw it. The Cast ID is the key, not the name or the IP address. Thus a renamed device, or a device with a new IP address, stays the same device.

### Device picker

The app uses its own picker, not the standard Cast button dialog. It shows all registry devices with a clear status:

- **Ready:** the Cast SDK sees it. The user can select it now.
- **Searching:** reachable by IP, but not announced yet. The app sends direct queries again, usually for a few seconds. The user can select it: if the Cast SDK does not find it in time, the app uses `DirectCastGateway`.
- **Unreachable:** no reply. Probably off or on a different network.

The picker shows only devices with video. It hides Nest speakers. It shows Nest Hub devices, because they have a screen. The user can also add a device manually by IP address.

### If the Cast SDK does not see the device

The Cast SDK opens sessions only with devices that it found. It does not accept an IP address. For cases where the network blocks discovery, there is a second `CastGateway`: `DirectCastGateway`.

- It uses the Cast v2 protocol directly: TLS on port 8009, protobuf messages, launch of the Default Media Receiver (`CC1AD845`).
- Libraries such as pychromecast use the same method. They accept a list of known IP addresses when mDNS does not work.
- Use it only if the device replies on port 8009 and the SDK does not find it within 15 s. This time starts when the SDK scan starts, not at the tap.
- The app writes the protobuf message with its own small codec. There is only one message, thus a library is not necessary.
- Google does not document this protocol. The rest of the app must not know which gateway is active. The state machine gets the same events.

Recovery uses the registry. If the Chromecast does not announce itself again, the app immediately tries its last IP address. It does not wait for discovery.

### Network diagnostics

For each device, the Diagnostics screen shows which channels see it and since when. The comparison shows the probable cause:

| What the app sees | Probable cause | Suggestion |
| --- | --- | --- |
| Replies on port 8009 but does not announce | Router filters multicast | Disable band steering and client isolation. Try IGMP snooping on, then off. |
| Announcements come and go | Phone or Chromecast moves between mesh nodes or bands | Lock the Chromecast to one band or one node |
| The IP address changes frequently | DHCP gives new addresses at each restart | Reserve a fixed IP address for each Chromecast in the router |
| No reply | Device is off or on a different network | Check power and Wi-Fi |

With `targetSdk 36`, the app does not need `ACCESS_LOCAL_NETWORK`. `MulticastLock` needs `CHANGE_WIFI_MULTICAST_STATE`. This permission also meets the prerequisite of the `connectedDevice` service type.

## Recovery and Chromecast switch

The controller saves the user intent to storage: video, position, Chromecast, play or pause. When the real state is different because of a failure, the controller acts until the two states are the same.

```mermaid
stateDiagram-v2
  state "Playing" as Play
  state "Waiting" as Wait
  state "Switching device" as Switch
  [*] --> Idle
  Idle --> Preparing: play
  Preparing --> Loading
  Loading --> Play
  Play --> Preparing: end of video, next episode
  Play --> Recovering: interruption
  Loading --> Recovering: error
  Recovering --> Loading
  Recovering --> Wait: 10 minutes with no success, or a failure that is not temporary
  Wait --> Recovering: user tap, or network comes back
  Play --> Switch
  Switch --> Play
  note right of Idle: a user stop goes to Idle from any state
```

From Waiting, the app goes back to Recovering when the user taps "Try again". After a temporary failure, it also does this when Wi-Fi comes back, and one time each minute. Waiting ends after 30 minutes. Thus a TV does not start again by itself some hours later. If the TV closed a paused video, "Try again" also starts playback, because the user wants to continue.

### Failure or user decision

The app must tell the two cases apart. An app that restarts a video that the user stopped is worse than an app that stops.

| Signal | Meaning | Action |
| --- | --- | --- |
| Pause that the app did not send | User decision, or the TV went off | Set the intent to "pause". See "External pause". |
| `IDLE` with reason `FINISHED` | End of video | Mark as watched. Play the next video. |
| `FINISHED` more than 30 s before the end, and before 95% | Failure: the stream is not complete | Recover. Do not mark as watched. |
| `IDLE` with reason `CANCELED` | User decision | Save the position. Go to Idle. |
| `IDLE` with reason `INTERRUPTED` | New load | Ignore it if the app sent the load. Otherwise go to Idle. |
| A different app starts on the Chromecast | User decision | Save the position. Do not take control back. |
| `IDLE` with reason `ERROR` | Failure | Recover |
| Session suspended, or ended with an error | Failure | Recover |
| Position does not change for 20 s while it must advance | Failure | Recover |
| The Cast SDK reports "casting stopped" | Not clear. The SDK also reports this when the phone loses Wi-Fi. | Ask the Chromecast. If it has our video, attach. If it replies and has no player, go to Idle. If it does not reply, recover. |
| The phone IP address changes | Failure | Load again with the new URL |

Each load has an incremental ID in `customData`. The controller discards events with an old ID. Thus a late message does not cancel a recovery in progress.

### External pause

A TV that goes to standby can look the same as a pause by the user. The standby value of the Chromecast is not sufficient: in phase 0, it was `True` also during normal playback. Thus the app uses only changes, and a time limit.

A pause can also come from a different Android phone on the same network, because Android shows controls for each active Cast session. `tools/testlab/cast-record.py` helps to find the source. In the phase 3 tests, the TV remote control gave the `requestId` 1. The Cast SDK of the app gave a large number. A small number is not proof of the remote control, because other senders can also use it.

- Each pause that the app did not send is an "external pause".
- It becomes "TV off" if one of these events occurs in the next 2 minutes: the standby or active input state changes, or the connection to the Chromecast ends.
- In the two cases, the intent stays "pause". The app never starts playback again by itself, also during recovery. It shows the cause, and the user continues with one tap.
- Thus an incorrect classification changes only the message.

### Recovery sequence

The app controls the recovery. It does not change the address of the video: the port and the token stay the same. Thus the Chromecast can continue to read after an interruption, and a reload is not always necessary.

1. If the Cast SDK suspends the session, give it 15 s to resume. In phase 0, it did not resume the session after a 30 s network stall.
2. Check, in this order: phone address, SMB drive, HTTP server. Repair the first one that does not respond.
3. Connect with `DirectCastGateway` to the last IP address in the registry. It can join a player that is already open. The Cast SDK cannot do this without a launch.
4. Look at the Chromecast, then act:

| What is on the Chromecast | The user wanted playback | The user or the TV paused |
| --- | --- | --- |
| Our video, with the current load ID | Attach with no reload | Attach. Do not start playback. |
| Nothing, or the idle screen | Load the video again | Go to Waiting. Do not open the player. |
| A different app, or a video of a different sender | Stop. Do not take control back. | Stop |

- **Position:** a reload starts 5 s before the last valid position. If the video did not advance after that load, the next reload uses the same start position.
- **Reload is always necessary** after an error of the player, a stall, or a new phone address.
- **Delays:** try again after 1, 2 and 5 s, then every 10 s, for a maximum of 10 minutes. Then go to Waiting. A longer delay does not permit recovery in 30 s.
- **First start:** the same sequence applies to a failure before playback starts. In this case, the app can replace a different app on the TV.
- **Permanent errors:** a missing file or a refused password goes to Waiting immediately, with no automatic attempt.
- **Same position:** if the player reports three errors at the same position while the drive responds, the file is the problem. A stall during buffering does not count, because a slow network looks the same. The app uses the next action by cost, for example remux after direct. It remembers the result for this file and this device profile. After a full transcode there is no next action: go to Waiting with no automatic attempt.
- **Transcode:** the time limit of the recovery starts after the transcode. If the Chromecast closes the idle player during the transcode, this is not a user stop. The app opens the player again when the video is ready, but it never replaces a different app on the TV.
- **End during an interruption:** if the video must be complete by now and the player has no video, it ended. Do not load it again.

### Stall

The position must advance. If it does not change for 20 s during playback, the app acts:

- **No reply from the Chromecast:** the connection is lost. Connect again and attach.
- **The Chromecast buffers, and the HTTP server sent data in the last 10 s:** the network is slow. Wait for a maximum of 60 s. A reload discards the buffer and makes the problem worse.
- **All other cases:** load the video again.

### Process kill

- During playback, the app saves the intent, the load ID, the pause cause, the queue, the port and the token. It saves the position every 10 s. The token is encrypted in the same way as the drive passwords.
- After a kill, Android starts the service again (`START_STICKY`). The service restores this data and starts the recovery sequence. If the data is older than 30 minutes, it deletes the data and stops.
- Android usually starts the service again in less than 1 minute. After two crashes in a short time, it waits for approximately 30 minutes. Then the user must open the app.
- A user stop, or the end of the video, deletes the data.

### Chromecast switch

The switch starts in the app. Playback continues on the old device until the new device can receive it.

1. Evaluate the video with the profile of the new device. If it needs a transcode, do it while the old device continues.
2. Save the position, the tracks and the pause state.
3. Close the session on the old device. Open a session on the new device. Ignore the expected close events.
4. Load the video from the saved position. The maximum time is 30 s.
5. If this fails, go back to the old device at the same position and show a message.

If the user starts a second switch during the first one, the new target replaces the old target. The sequences do not overlap. By default, the app also prepares the next episode for the new device.

If the move starts from Google Home, the controller sees it through `onDeviceNameChanged` and reads the current device again. If the new model cannot play the file, the app prepares the file and loads it again.

## Progress files next to the videos

For `Episode 03.mkv`, the app writes `.Episode 03.mkv.progress.json` in the same folder. The leading dot hides the file by default. All files that the app writes to the drive start with a dot. The file is plain text. All phones that use the app share the progress.

```json
{
  "version": 1,
  "file": "Episode 03.mkv",
  "sizeBytes": 1468006400,
  "positionMs": 1325000,
  "durationMs": 2712000,
  "watched": false,
  "updatedAt": "2026-12-16T21:14:05Z",
  "device": "Marco's Pixel"
}
```

- **Permission:** the app asks one time for each drive before it writes the first file. Without this permission, it writes nothing on the drive, and the positions stay only on the phone. The user can change the decision in Drives. A different address or share needs a new decision.
- **When to write:** every 30 s during playback. Also immediately at each pause, seek, stop, interruption, device switch and end of video.
- **Short playback:** the app does not write a position below 30 s if it did not write a position before in this playback. Thus a wrong tap does not change a watched video.
- **Local first:** each update goes to the phone database first, then to the drive. If the drive does not respond or is read-only, playback continues and the app tries the write again later.
- **Watched:** the video ended, or the position is more than 95%. A watched video starts again from the beginning.
- **Resume:** 5 s before the saved position. Below 30 s, start from the beginning. The app waits for the file on the drive for a maximum of 5 s. Then it uses the value of the phone.
- **Conflicts:** the most recent `updatedAt` wins.
- **Changed file:** the app uses the position only if it is within the new duration. If not, the video starts from the beginning.
- **Unreadable file:** ignore it, write a log entry and replace it at the next write. It must never block playback.

On SMB1, a rename does not reliably replace an existing file. If only the `.tmp` file exists, first rename it to the main file. Then use this sequence: write `.Episode 03.mkv.progress.json.tmp`, delete the old file, rename the new file. When you read, if the main file is missing, try the `.tmp` file. Use the same sequence for the library index.

Positions always refer to the source video, also when a transcoded version plays.

## Queue and next episode

The queue is in the app, not on the Chromecast. The device gets one video at a time. Thus after a restart there is no second queue to synchronize.

- **Content:** in a library series, the episodes in season and episode order from the selected file. In a collection, the movies in order. Elsewhere, the videos of the folder from the selected file.
- **Order:** natural order, thus `Episode 2` comes before `Episode 10`. If all names contain `S01E02` or `1x02`, sort by season and episode.
- **Exclusions:** hidden files, `.part` files, and videos with the word `sample` or `trailer` in the name. A name with an episode number stays in the queue.
- **Next:** the user can start the next video at any time. The app saves the position of the current video.
- **Process kill:** the queue is part of the saved playback state.
- **Transition:** at the end of an episode, the next one starts on the same connection. It starts from its saved position, or from the beginning if it is watched.
- **Not ready yet:** the notification and the Control screen show the transcode progress and the time left. Playback starts when the transcode ends.
- **Ready too late:** if the next video is ready more than 30 minutes after the end of the previous one, the app does not start it. It goes to Waiting and shows a message. The user taps Play. A video that the user selected always starts.
- **Error:** after a failed recovery, the queue stops and shows a message. It never skips episodes silently.
- **End of season:** in a series, go to the next season. Skip season 0. After the last episode, or outside the library, stop.

The user can disable autoplay on the Control screen.

## Library of movies and series

The user selects one or more root folders for movies and one or more for series. The app scans the subfolders. It identifies series, seasons, movies and collections from names and folder structure. It calculates the watch status from the progress files. There are no posters, no plots and no search by title. Only the content of the drive is used.

### Example tree

```text
Series/                         ← series root
  Animation/                    ← category
    Series Name A/              ← series with episodes directly inside (season 1)
      Series Name A 01.mkv
      Series Name A 02.mkv
  Live action/                  ← category
    Series Name B/              ← series with seasons
      Season 1/
        S01E01.mkv
      Season 2/
        S02E01.mkv
      Specials/                 ← season 0
Movies/                         ← movies root
  Single movie (1999).mkv       ← movie
  Other movie (2004)/           ← folder with one movie
    Other movie.mp4
  Collection X/                 ← collection
    Collection X 1 (2001).mkv
    Collection X 2 (2003).mkv
```

Real folder names can be in Italian. The rules accept Italian and English names.

### Identify series

Below a series root, the app goes down folder by folder. It applies these rules in this order:

1. **Season:** a folder with a season name: `Season 02`, `Stagione 2`, `Serie 2`, `S02`, `Stag. 2`. `Specials`, `Speciali` and `Extra` become season 0.
2. **Series:** the first folder, going down, that contains season folders or videos. If it contains videos and folders that are not seasons, at least one video must have an episode number. All content below it belongs to the series.
3. **Category:** all other folders above the series, for example `Animation` or `Live action`. It becomes a filter, not a series. A video directly in a category is a series with one episode.

- Videos directly in the series folder: the season in the name (for example `S03E05`). Without a season in the name: season 0 if there are season folders, or else season 1.
- In a season folder, the folder is stronger than the season in the name. Sort by the season in the name first. Thus a pilot `S00E01` plays before `S01E01`.
- A subfolder in a series with no season name: next season in natural order. The app marks it as an uncertain match.
- Episode number, in order of preference: `S01E02`, `1x02`, `Episode 2` / `Episodio 2` / `Ep 02`, `E02`, first separate number in the name, natural order.
- Years, resolutions, codecs and numbers in the series name are not episode numbers.
- An episode with no number gets the first free number of its season. The app marks it as an uncertain match.
- Two files with the same season and episode number are two versions of one episode. The queue plays one version, if possible not HEVC. All versions have the same status.
- A file `S01E01-E02` counts as one episode.
- Ignore folders and files named `sample`, `trailer`, `featurettes`, `extras`, `contenuti speciali`.
- The series name is its folder name. Remove dots, underscores and tags such as `1080p`, `x264`, `BluRay`.

### Identify movies

- **Movie:** each video below the movies root.
- **Category:** a folder with a known name (`Animation`, `Documentaries`, `Live action` and similar, also in Italian), or a folder that contains a collection. It must be directly below the root or below a different category. It becomes a filter.
- **Movie folder:** a folder with one video (subtitles not counted). The title is the folder name.
- **Collection:** a folder with more than one movie, or with movie folders. Sort by year if all movies have a year. If not, use the natural order. Collections can contain collections, but not categories.
- **Multi-part movie:** `CD1`/`CD2` in the same folder are one movie. `Part 1`/`Part 2` (`Parte 1`/`Parte 2`) are one movie only if the folder has no other video. They play in sequence.
- A year shows next to the title. It is not part of the title. Accepted forms: `(1999)`, `[1999]`, and `.1999.` before a tag such as `720p`.

### Manual corrections

Real names are not consistent. Thus each identified item has a "Correct" menu: this is a series, this is season N, this is a movie, this is a collection, this is a category, ignore this folder. The Folders screen has the same menu for each folder in a root, also for folders that the app ignores. A correction applies to the folder and its content. The app saves it in the library index on the drive. Thus it applies to all phones.

### Watch status

| Item | Not started | In progress | Watched |
| --- | --- | --- | --- |
| Episode or movie | No saved position, or a position below 30 s | Saved position, not watched | `watched: true` |
| Season | No episode started | At least one episode started or watched, not all watched | All episodes watched |
| Series | No episode started | At least one episode started or watched, not all watched | All episodes watched |
| Collection | No movie started | At least one movie started or watched, not all watched | All movies watched |

- Season 0 does not count for the series status.
- If new episodes appear, a watched series becomes "in progress" again. The app always calculates the status. It does not save it.
- "In progress" series and movies are sorted by last watch time. For a series, the detail screen shows the next episode to watch.

### Mark as watched

- **Targets:** an episode, a season, a full series, a movie, a collection. Each command has an inverse: "mark as not watched".
- **What it writes:** one progress file for each affected video, with `watched: true` and position 0. "Not watched" sets `watched: false` and position 0. There are no special files for seasons or series. Thus the status stays consistent with the status of each episode.
- **How it writes:** first to the phone database, then to the drive through a queue. Maximum 4 parallel writes. The UI updates immediately.
- **Confirmation:** only for a full season, series or collection. The dialog shows the number of videos. After the action, a message shows "Undo" for 10 s.

### Index and refresh

A scan on SMB1 is slow. Thus the app saves the scan result in an index. It does not scan again until the user taps **Refresh**. There is no automatic refresh: not when the app opens, and not in the background.

- **Index on the drive:** each root folder contains a hidden file `.tenaciouscast-library.json`. It contains the file list, the manual corrections and the FFprobe results. New results go to the drive after playback. Results for videos outside the library stay in the phone database. The app calculates the tree from the file list. Thus better rules apply without a new scan. A new phone, or a reinstalled app, shows the library from this file immediately.
- **Permission:** the app writes the index only if the user permits writes on the drive.
- **Local copy:** the same index is in the phone database, compressed. Thus the library opens also when the drive is off.
- **First scan:** starts when the user adds a root folder. It is a full scan, with visible progress and a maximum of 4 parallel folder reads. The library fills progressively. If Android stops the app during the first scan, the scan starts again with the app. If an index is on the drive, the app shows it first. The scan then brings the progress of the other phones.
- **Refresh:** a button on the Series, Movies and Series detail screens, for the root or for one folder. It reads the file list again and compares size and modification time with the index. It analyzes only new or changed files. It reads a progress file again only if its modification time changed.
- **During playback:** a refresh reads one folder at a time, with a pause of 250 ms, so it does not take bandwidth from the video.
- **Progress from other phones:** shows in the library after a refresh. Before playback starts, the app always reads the progress file of that video. Thus the resume position is correct.
- **Maximum depth:** 8 levels below the root, to prevent link loops.

```json
{
  "version": 1,
  "root": "Series",
  "updatedAt": "2026-12-24T15:10:00Z",
  "device": "Marco's Pixel",
  "folders": {
    "Live action/Series Name B/Season 2": {
      "kind": "season", "season": 2, "source": "manual", "updatedAt": "2026-12-24T15:08:00Z"
    }
  },
  "files": {
    "Live action/Series Name B/Season 2/S02E01.mkv": {
      "size": 1468006400, "mtime": "2026-11-30T20:01:00Z",
      "probe": {
        "container": "matroska", "durationMs": 2712000,
        "video": { "index": 0, "codec": "h264", "width": 1280, "height": 720, "frameRate": 25.0 },
        "audio": [{ "index": 1, "codec": "ac3", "channels": 6, "language": "ita" }]
      }
    }
  }
}
```

If two phones write the index, the app merges the corrections and the FFprobe results. For each folder, the most recent correction wins. The next refresh rebuilds the rest. An unreadable index does not block anything. The app ignores it and offers a full scan.

The classification rules are in `:core`. Test them with a table of cases: input paths and expected classification.

## Screens

A bar at the bottom opens Home, Series, Movies and Folders. Folders starts with the list of drives.

Daily use goes through Home, Series, Movies and Control. Folders is for content that is not in the library.

| Screen | Content |
| --- | --- |
| Home | "Continue watching" with series and movies in progress. Each line starts the next video. |
| Series | Filters: In progress, Watched, Not started, All. Category filter. For each series: watched episodes of total. |
| Series detail | Seasons with progress, episodes with status, next episode, "mark as watched" commands |
| Movies | Filters: In progress, Watched, Not started, All. Collections as expandable groups. |
| Folders | Free browsing of the drives, also outside the roots. Adds a folder to the library. "Correct" menu. |
| Drives | Saved drives. Search the network for drives. Add, change or remove a drive, with a connection test. Permission for writes. Movie and series roots. |
| Control | Title, position, play/pause, ±10 s, next video with the status of its preparation, autoplay, Chromecast picker with a Dolby switch, recovery status and transcode progress in plain words |
| Settings | Audio and subtitle language, cache size |
| Diagnostics | Permissions and battery optimization, drive speed, Chromecast discovery, uncertain matches, logs |

During recovery, the Control screen tells what occurs, for example "Living room Chromecast does not respond. Next try in 10 s." It does not show dialogs that the user must close.

UI strings are in English in `values/strings.xml`. The Italian translation is in `values-it/strings.xml`.

## Tests and diagnostics

Stability is proven by causing failures. Unit tests cover the logic. The test lab covers Wi-Fi, screen off and the Chromecast.

### Unit and integration tests (PC)

- **State machine:** a `FakeCastGateway` and a fake clock replay each row of the table "Failure or user decision". Include duplicate, late and out-of-order events.
- **SMB1:** Samba limited to SMB1 (`server min protocol = NT1`, `server max protocol = NT1`). `tools/testlab/samba.sh` runs it as a normal user on port 1445. The share `videos` is read-only for guests. The share `private` needs a test user and a password, and permits writes. The share `library` has the same user and contains the test library. Docker is not necessary. Toxiproxy adds latency and drops.
- **HTTP server:** byte-by-byte comparison between the source file and random `Range` reads, also above 4 GB.
- **Compatibility:** a table of cases with saved FFprobe output and the expected action for each profile.
- **Progress files:** write interrupted at each step, corrupted file, read-only drive.
- **Library:** classification table with Italian and English folder names.

### Test lab

Claude Code runs device tests itself in a test lab at home.

**Hardware:**

- An Android test phone, connected to the PC with `adb` over Wi-Fi (`adb pair`, then `adb connect`).
- The phone is on a fixed stand. Its rear camera points at a TV.
- A Chromecast is connected to the TV.
- The PC with Claude Code.
- The phone, the PC and the Chromecast are on the same home Wi-Fi network.

**Test content:** test videos are on the Samba SMB1 test share on the PC. Never use the real network drive in tests. A script `tools/testlab/make-videos.sh` makes the videos with FFmpeg. Each video shows a large burned-in timecode and frame counter. The set covers each row of the table "Action for each file": MP4 H.264/AAC, MKV H.264/AAC, MKV H.264/AC-3, MKV HEVC, AVI XviD, 10-bit H.264, and an SRT file in Windows-1252.

**Oracles,** in order of priority:

1. **Cast status from the PC.** A script `tools/testlab/cast-status.py` (pychromecast) reads the player state, the position and the media URL directly from the Chromecast. It does not use the app. It works when the phone screen is off.
2. **App logs.** `adb logcat` with the app log tag, and the exported log file.
3. **Camera frames.** The debug-only `:testlab` app captures a photo of the TV with the rear camera. Command: `adb shell am start -n <testlab-package>/.CaptureActivity --es name <frame-name>`. Then `adb pull` the JPEG. Lock focus and exposure. Compare two frames to check that the picture changes. Read the timecode to check the position.

The camera needs the screen on. During tests with the screen off, use oracles 1 and 2. Use the camera before and after the screen-off period.

**Fault injection:**

| Fault | Command or method |
| --- | --- |
| Screen off | `adb shell input keyevent KEYCODE_SLEEP` |
| Doze | `adb shell dumpsys deviceidle force-idle` |
| No charger (simulated) | `adb shell dumpsys battery unplug`. Reset with `dumpsys battery reset`. |
| Phone Wi-Fi off for 60 s | Run on the phone: `nohup sh -c 'sleep 5; svc wifi disable; sleep 60; svc wifi enable' &`. Then wait and run `adb connect` again. **Do not use this on the current phone:** the script stops when `adb` over Wi-Fi restarts. The user must turn Wi-Fi off and on. |
| Process killed | `adb shell am crash <package>` or `adb shell am kill <package>` |
| Drive restart | `tools/testlab/samba.sh restart` |
| Drive slow or unstable | Toxiproxy latency and connection drops |
| Different app on the Chromecast | Launch a different receiver app from the PC with pychromecast |

**Manual tests.** Some tests need the user. Claude Code prepares the test, starts it, tells the user the exact physical step, waits, and then checks the result with the oracles:

- Unplug the Chromecast power and plug it in again.
- Swipe the app away from recent apps.
- Change router settings that block multicast.
- Real battery tests with the charger disconnected.
- Switch between two Chromecasts (the camera sees only one TV; use oracle 1 for the second device).

**Reports:** write each test run to `docs/test-reports/<date>-<test-id>.md`. Include the commands, the oracle results and the camera frames.

**Safety rules:**

- Use only the test share on the PC. Do not use the credentials of the real network drive.
- Do not factory reset or reboot the Chromecast with software commands.
- Do not change router or network settings.
- Do not install or remove apps on the phone, except TenaciousCast and its test lab app.
- At the end of each test, restore Wi-Fi, battery state and screen settings.

### Device tests

| Test | Expected result | Mode |
| --- | --- | --- |
| 2-hour movie, screen off, Doze, battery unplug simulated | No visible interruption | Automatic |
| Phone Wi-Fi off for 60 s | Playback continues within 30 s after the network comes back | Automatic |
| Chromecast unplugged and plugged in | Playback continues within 30 s after the device is visible again | Manual step |
| Network drive restart | Playback continues within 30 s after the drive is available again | Automatic |
| App swiped from recent apps | Playback continues | Manual step |
| Process killed with `am crash` | Service restarts, playback continues | Automatic |
| Different app started on the Chromecast | TenaciousCast stops and does not take control back | Automatic |
| 20 switches between two Chromecasts | All pass, maximum position error 5 s | Manual setup |
| Folder with 10 episodes of mixed formats | Plays in order with no user action | Automatic |
| Multicast blocked on the router | All known Chromecasts stay selectable. Playback starts within 20 s. | Manual step |

### Logs

Each log entry has the time, the state, the load ID, the position and the cause. Logs stay on the phone for 7 days. The user can export them to a file for Claude Code. Logs never contain passwords or tokens.

## Development plan

Phase 0 decides if the project is possible. It is throwaway code with a minimal UI. It tests the riskiest assumptions on real devices.

| Phase | Content | Exit criteria |
| --- | --- | --- |
| 0. Technical spikes | jcifs on SMB1, minimal HTTP server, playback on the Chromecast, screen off, FFmpeg speed, discovery and connection by IP, test lab scripts | An MP4 larger than 4 GB plays for 2 hours with the phone locked. Results are in `docs/FASE0.md`. |
| 1. Foundation | Modules, `NetworkSource`, `:smb`, `:server`, Drives and Folders screens, drive discovery | Tests pass on Samba SMB1 and on `Range` reads. Results are in `docs/FASE1.md`. |
| 2. Playback | Service, `:cast`, state machine, `PreparedMedia`, notification, Control screen, Chromecast registry and picker, all discovery channels, `DirectCastGateway` | A compatible file plays to the end with the app closed. Results are in `docs/FASE2.md`. |
| 3. Recovery | Failure table, stall check, recovery after process kill | All failure tests pass in the test lab, and a 2-hour video plays to the end with the app closed. Results are in `docs/FASE3.md`. |
| 4. Progress, queue and library | Progress files, movie and series library with filters and "mark as watched", "Continue watching", next episode | Test library gets the expected classification. Filters and "mark as watched" are correct. A series with 2 seasons plays in order. The position stays after reinstall. Results are in `docs/FASE4.md`. |
| 5. Transcoding | Analysis, profiles of all models, FFmpeg, cache, preparation of the next video | A folder with mixed formats plays with no user action, on an H.264-only model and on a 4K model. Results are in `docs/FASE5.md`. The 4K model is not verified yet. |
| 6. Chromecast switch | Switch sequence, fallback on error, move from Google Home | 20 consecutive switches pass, also between models with different formats |
| 7. Subtitles | External files, internal text tracks, language selection | A Windows-1252 SRT and an MKV text track show correctly, also after a recovery |
| 8. Finishing | Settings, Diagnostics, battery, one week of real use | Seven days with no manual action |

### First message for phase 0

```markdown
Read CLAUDE.md and docs/DESIGN.md. Work only on phase 0.
Make a minimal Android app that reads an MP4 from an SMB1 share with jcifs 2.1.x,
serves it over HTTP with Range support and plays it on the Default Media Receiver.
Use a foreground service with a wake lock and a Wi-Fi lock.
Show the SMB read speed, the bytes served and the Chromecast state.
Also make the test lab scripts: make-videos.sh, cast-status.py, the Samba SMB1 share and the :testlab capture app.
Before you write code, list the library versions that you will use and check them online.
Then run the phase 0 tests in the test lab and write the results to docs/FASE0.md.
```

## Risks and decisions

### Risks to close in phase 0

| Risk | How to check | Fallback |
| --- | --- | --- |
| Wi-Fi slows down with the screen off | 2 hours with the phone locked. Record the speed every minute. | Copy the full video to the cache before playback |
| SMB1 is too slow for high-bitrate files | Measure reads with 1, 2 and 4 parallel requests | Copy the video to the cache before playback |
| The app cannot find the Chromecast again while in the background | Restart the Chromecast with the screen off | `DirectCastGateway` to the last known IP address |
| FFmpeg has no decoder for an audio format, or no `h264_mediacodec` | List the package codecs. Test AC-3, DTS and HEVC samples. | Build FFmpeg, or use Media3 Transformer for video |
| jcifs uses Java classes that are not on Android | Real connection, list, read and write | `jcifs-ng` (its origin), or an old SMB1-only `jcifs` |
| Phone camera cannot read the TV timecode reliably | Capture 20 frames at different TV brightness levels | Use only the Cast status oracle for positions |

### Decisions made

| Topic | Decision | Consequence |
| --- | --- | --- |
| Name | TenaciousCast | Repository, package and app name |
| Chromecast | Support all models | Full transcode stays necessary for 1st, 2nd and 3rd generation |
| Network drive | Only SMB1 for now | Other protocols through `NetworkSource` |
| Subtitles | Not necessary at first, but planned | Phase 7, structure ready from phase 2 |
| Distribution | Personal use, direct install | No Google Play constraints. `targetSdk` can stay at 36. |
| Refresh | Manual only | No automatic scan |
| Repository language | Simplified Technical English | Code, comments, docs, commits and logs in English |

### Open decisions

Each item has a working assumption. It stays valid until somebody changes it.

| Question | Current assumption | Effect |
| --- | --- | --- |
| Which phone and which Android version? | Android 8 or later, tests on Android 15 and 16 | Battery rules and manufacturer limits |
| Do transcoded files stay only on the phone? | Yes, in the cache | Saving them on the drive prevents repeated transcodes, but uses space and changes the folders |
| Package name? | `com.tenaciouscast.app` | Change it before the first install if necessary |
