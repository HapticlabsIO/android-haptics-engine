# Haptics engine

`haptics-engine` plays haptic files on Android: haptics, together with the audio of linked media such as videos. Players of file formats build on it, such as [`xmlplayer`](https://github.com/HapticlabsIO/android-xmlplayer) for Android's vibration XML and [`ahapplayer`](https://github.com/HapticlabsIO/android-ahapplayer) for .ahap files. A player decodes its format, and the engine plays, mixes, renders and caches. An app's players share one engine, so their playbacks mix and their renders share the cache. The engine builds on [`hapticlabsplayer-core`](https://github.com/HapticlabsIO/android-hapticlabsplayer-core) for playback.

## Installation

Apps get the engine with a player, which depends on it. Add it yourself only to play a format of your own. It isn't on Maven Central yet. Once it is, add it to your app level `build.gradle.kts`' `dependencies`:

```kotlin
dependencies {
  implementation("io.hapticlabs:haptics-engine:0.1.3")
}
```

Your app needs to compile against API level 36 or later, with a `compileSdk` of 36 or more. The engine adds the `INTERNET` and `VIBRATE` permissions to your app, to stream media and to vibrate. Media from `http` URLs also needs [cleartext traffic](https://developer.android.com/privacy-and-security/security-config) allowed.

## Playing a format

Implement `HapticFormat` and create a `HapticPlayer` with it, one per app:

```kotlin
object MyFormat : HapticFormat {
    override val name = "my format"

    override fun decode(source: HapticSource): HapticContent = HapticContent(layersOf(source.bytes))
}

val player = HapticPlayer(context, MyFormat)
```

`decode` is called off the main thread. `source.readSibling` reads the files a haptic file refers to. It returns what a file plays, as a `HapticContent`, whose times are in milliseconds:

- `layers`: Vibrations, mixed together. A `Layer` is a sine following an amplitude and a frequency trajectory, each a sequence of `Segment`s that hold or fade, with amplitudes from 0 to 1 and frequencies from 0 to 1. A frequency of 0 is the lowest the device's actuator plays and 1 the highest, like the sharpness of Android's envelope effects, so the same haptics span the range of each device. After its last segment, a trajectory holds its last value.
- `pulses`: `HapticPulse`s, each one period of a sawtooth at an amplitude from 0 to 1: rising from 0 to the amplitude in the first half, jumping to minus the amplitude, and rising back to 0. Its frequency from 0 to 1 tells how long the period lasts, and which primitive plays it.
- `deviceEffects`: `DeviceEffect`s, vibration effects that only the device defines, such as Android's longer primitives.
- `media`: `MediaClip`s, each a [link](#media) with when it starts, how long it plays and its volume. The audio of clips that start later, are cut off or play together is mixed into one track.
- `loop`: A `HapticLoop`, layers, pulses and device effects that repeat after the others until the playback is aborted. Such a playback never completes by itself, and its duration is `Duration.INFINITE`.
- `nativeEffect`: Optionally, all of the haptics, `loop` included, as one `VibrationEffect` that the device plays as it defines it, such as `VibrationEffect.parseFromXml` reads from a file. Levels 1, 2 and 4 play it instead of the rest while a playback is unscaled, plays from the start and plays alone, unless they're below the device's level. The rest still sets how long the playback lasts, and plays otherwise, also from when another playback starts along.

## How haptics play

How the haptics play depends on the haptic support level: the device's `hapticsCapabilities.hapticSupportLevel`, unless you pass another one to [`preload`](#fun-preload) and [`play`](#fun-play):

| Level | Haptics | Media audio |
|---|---|---|
| 0 | None, as there is no vibrator | Played alone |
| 1 | Turned on while the mixed amplitude isn't 0 | Played alongside |
| 2 | Amplitude steps following the mixed amplitude | Played alongside |
| 3 | An OGG with the haptics and the media audio | In the OGG |
| 4 | Envelope effects following the mixed amplitude and frequency, or the haptics engine of the OS on the devices that have one | Played alongside |

Levels 1, 2 and 4 play the loudest layer's frequency, where the device controls frequency. Device effects play as the device plays them, while the layers pause. A pulse or device effect plays until one that starts during it interrupts it, whatever their amplitudes. Of those starting together, the one with the higher amplitude plays, else the one with the higher frequency.

How these levels play a pulse:

- **As a burst among the layers**, by default: for its period, they vibrate with its amplitude added, at its frequency if it's the loudest. That leaves the vibration around it whole, and a pulse feels the same whether or not something vibrates around it, but it's less crisp than a primitive.
- **As a primitive**, with `accuratePulses` of [`play`](#fun-play): up to a frequency of 0.22 as a low tick, up to 0.78 as a click, and above that as a tick, with the pulse's amplitude as its scale, or as a short amplitude step on devices without these primitives. An actuator takes time to stop, play a primitive and vibrate again, so the layers are silent around it: from 40 ms before the pulse on level 4, and from 60 ms on levels 1 and 2, until about 75 ms after a click and 50 ms after a tick, as measured on a Pixel 10 Pro. From Android 17 on, the layers and the primitive are one effect, of which Android drops nothing. Before, each is an effect of its own, where starting one stops the one playing, which the silence keeps from happening: there, at least 177 of 180 pulses in the middle of a vibration played, as on Android 17. Pulses closer together than the silence still stop each other before Android 17, on devices that don't let a primitive finish.
- **As a transient on top of the layers**, where level 4 plays through the haptics engine of the OS, with or without `accuratePulses`. The layers play on.

Level 3 renders the layers and pulses into the OGG's haptic channel as they are, pulses resolved the same way, and leaves out device effects, which only the device can play.

Level 4's envelope effects are Android's basic ones, which take the amplitude as an intensity and the frequency as a sharpness: Android maps them onto the strengths and frequencies that are felt on the device's actuator. They end silent, so haptics that end on an amplitude fade out in their last millisecond. Ramps get as short as that, so that jumps and bursts are as short as the haptics have them: shorter than the 20 ms that devices report as their shortest, which Android and the vibrator of a Pixel 10 Pro play all the same, and other vibrators weren't tried.

Some Android builds, such as Xiaomi's, ship a haptics engine in the OS that plays amplitude and frequency curves on vibrators without envelope effects. On devices that have it, level 4 plays through that engine, and is the device's level, whatever lower level the vibrator alone has. Only where the vibrator plays envelope effects and Android is 17 or later, which plays those and primitives in one effect too, level 4 plays envelope effects. Pass `3` to play OGGs there. The haptics play in the latest version of the engine's format that it says it plays. Its frequencies stand for the range of the device's actuator too, so those of the haptics map straight onto them.

## Media

A `MediaClip`'s link is one of:

- an http(s) URL, such as `https://example.com/video.mp4`
- a file URI, such as `file:///sdcard/Movies/video.mp4`
- an absolute path in the filesystem, such as `/sdcard/Movies/video.mp4`
- a path relative to the haptic file's directory, such as `video.mp4` or `../media/video.mp4`. For a haptic file in the assets, it's a path in the assets, otherwise in the filesystem.

Links with other schemes, such as `content://`, are ignored. The media's first audio track plays along with the haptics, from where [`play`](#fun-play) seeks to.

The media's audio plays at the volume in the `hl_volume` query parameter of an http(s) URL or a file URI, such as `https://example.com/video.mp4?hl_volume=0.5`, times the clip's `volume`. It's a number from 0 for silence to 1 for the media's own volume, which is the default. Greater numbers play at 1, and values that aren't numbers are ignored. The parameter isn't sent to servers of media, and isn't part of `mediaPath` in the [metadata](#fun-getmetadata). Paths can't set a volume, as their names may contain a "?".

Media in the assets is read in place. That works for assets stored uncompressed, which media formats such as mp4, mp3, ogg and wav are by default.

If the media can't be reached or read, levels 1, 2 and 4 play the haptics alone. Level 3 plays nothing, as its OGG can't be rendered.

## Caching

- **OGGs and extracted media audio:** Kept as files in the app's cache directory, so they're rendered once and reused across app restarts.
  - OGGs are named by a hash of the haptics, as scaled by `play`, and the location and volume of their media, so changed haptics are rendered again. Each combination of scales other than 1 and of a frequency offset other than 0 renders an OGG of its own.
  - Extracted audio is named by a hash of the media's location and volume. Files linking the same media at the same volume share it. If the media at a location changes, call `clearCache()`.
- **Media:** Streamed from URLs or read in place from files while rendering, never copied as a whole.
- **Vibration effects and preloaded audio:** Kept in memory only, by `preload` until `unload`.

## `HapticPlayer`

Call all functions from the main thread. Players of formats, such as `XmlPlayer`, inherit them.

### `fun play`

```kotlin
fun play(
    path: String,
    hapticSupportLevel: Int? = null,
    seekMillis: Long = 0,
    amplitudeScale: Double = 1.0,
    frequencyOffset: Double = 0.0,
    durationScale: Double = 1.0,
    accuratePulses: Boolean = false,
    audioVolume: Double = 1.0,
    startCallback: (PlaybackStart) -> Unit = {},
    completionCallback: () -> Unit
): () -> Unit
```

Plays a haptic file, such as `player.play(path, seekMillis = 2000, durationScale = 2.0) { … }`.

- **Parameters:**
  - `path`: The path to the haptic file. Can be an absolute filesystem path or an asset path.
  - `hapticSupportLevel`: The level from 0 to 4 to play with, such as `3` to always play OGGs. `null` for the device's `hapticsCapabilities.hapticSupportLevel`.
  - `seekMillis`: Where to start playing, in milliseconds after the start of the playback, whose haptics and media `durationScale` stretched. The haptics and media start part-way through there, except pulses and device effects, which only play if they start there or later.
  - `amplitudeScale`: What to multiply the amplitude of each layer of the haptics with, up to full scale. 0 or more.
  - `frequencyOffset`: What to add to the frequencies of the haptics, from -1 to 1. They stay from 0 to 1.
  - `durationScale`: What to multiply the durations of the haptics with, such as `2` to play them half as fast. More than 0. Pulses stay pulses, each played as one primitive or burst on levels 1, 2 and 4. Stretches the media's audio too, by 0.5 to 2.
  - `accuratePulses`: Whether pulses play as primitives on levels 1, 2 and 4. The layers are silent around each pulse then, for about a tenth of a second, instead of playing it as a burst, see [how haptics play](#how-haptics-play).
  - `audioVolume`: The volume of the media's audio, from 0 for silence to 1 for the [volume its link sets](#media).
  - `startCallback`: Called when the playback starts, once its media is heard, unless it's aborted before. Its `PlaybackStart` has the `SystemClock.uptimeMillis()` at which the start of the playback played, or would have had it not been sought past, and how fast the media plays (`mediaSpeed`, 1 unless `durationScale` stretched its audio). `mediaPositionMillis()` is where in the media the playback is now. Start what plays along with the playback here, such as the [video of its media](#video-views).
  - `completionCallback`: Called when the playback is complete or aborted.
- **Returns:** A callback that aborts the playback.
- **Throws:** `IllegalArgumentException` for levels other than 0 to 4, and for the other parameters outside of their ranges.
- **Behavior:**
  - The scales and the offset change the haptics. `durationScale` also stretches the media's audio, keeping its pitch, so that both play in sync. The audio stretches by 0.5 to 2 at most: with a `durationScale` beyond that, the haptics and media drift apart. Otherwise the media plays at its own pitch and volume.
  - Plays along with the playbacks playing already, of any of the app's players. Their haptics mix as if all their layers were layers of one file: on levels 1, 2 and 4, amplitudes add up, the loudest layer's frequency plays, and pulses play by the same rules. Whenever a playback starts, or is aborted before its haptics end, the vibrator plays the mix from then on, at the level of the latest playback. A pulse or device effect playing then as an effect of its own plays on. On level 4, the haptics briefly drop out then, as envelope effects start silent. On level 3, the device mixes the haptic channels of the OGGs like their audio.
  - Plays right away if the file is preloaded for that level. On level 3, scales other than 1 and an offset other than 0 play another OGG than the preloaded one, so it loads in the background then, rendering the OGG unless it's cached.
  - Otherwise loads it in the background first, like `preload`, without keeping it in memory.
  - Media audio and OGGs that are too long to preload, about 5 s of 48 kHz stereo audio, or play from `seekMillis`, take a moment to be heard. The haptics wait for them, so that both play in sync.
  - Completes after the [duration](#fun-getmetadata) `getMetadata` reports, taking the durations of the media's audio and of the haptics as `durationScale` stretches them, minus `seekMillis`. If a layer ends on an amplitude other than 0, it completes when the trajectories end instead of never.

### `fun getMetadata`

```kotlin
fun getMetadata(path: String, metadataCallback: (HapticMetadata?) -> Unit)
```

Gets what a haptic file plays.

- **Parameters:**
  - `path`: The path to the haptic file. Can be an absolute filesystem path or an asset path.
  - `metadataCallback`: Called with the metadata, or with `null` if the file can't be read.
- **Behavior:**
  - Reads the file and the metadata of its media in the background, streaming a little of media at URLs. Doesn't wait for files that are loading.
  - `HapticMetadata` has:
    - `mediaPath: String?`: The [linked media](#media), as an http(s) URL, an absolute filesystem path or an asset path. `null` if there is none. `mediaPaths` lists all of a file's media.
    - `duration: Duration`: How long the file plays, until both its haptics and its media end. The haptics end at the last amplitude point of their layers, or when their last pulse or device effect ends. The duration is `Duration.INFINITE` if they repeat, or if a layer ends on an amplitude other than 0, which it holds forever.
    - `referencesAudio: Boolean`, `referencesVideo: Boolean`: Whether the media has audio and video.
  - If the media can't be reached or read, the duration is the haptics', and the media has neither audio nor video.

### `fun preload`

```kotlin
fun preload(path: String, hapticSupportLevel: Int? = null, loadedCallback: () -> Unit = {})
```

Preloads a haptic file for low-latency playback.

- **Parameters:**
  - `path`: The path to the haptic file. Can be an absolute filesystem path or an asset path.
  - `hapticSupportLevel`: The level from 0 to 4 to load for, such as `3` to always play OGGs. `null` for the device's `hapticsCapabilities.hapticSupportLevel`.
  - `loadedCallback`: Called once the file is loaded, right away if it's preloaded already. From then on `play` starts right away.
- **Throws:** `IllegalArgumentException` for levels other than 0 to 4.
- **Behavior:**
  - Loads the file in the background. Renders its OGG or extracts its media audio unless it's cached.
  - Keeps what it loaded in memory until `unload` or `unloadAll`.

### `fun unload(path: String, hapticSupportLevel: Int? = null)`

Unloads a haptic file previously loaded with `preload` for `hapticSupportLevel`. Its cached files stay on disk.

### `fun unloadAll()`

Unloads all files of the player's format previously loaded with `preload`. Their cached files stay on disk. The files of the app's other players stay loaded.

### `fun clearCache()`

Deletes the cached OGGs and extracted media audio from disk, in the background: those of all the app's players, which share the cache. First unloads the files preloaded from them and cancels preloads in progress. These files are rendered again when they play or preload next.

### `val hapticsCapabilities: HapticCapabilities`

The haptic capabilities of the current device, as `hapticlabsplayer-core` determines them, including its `hapticSupportLevel`. That is 4 where the haptics engine of the OS plays level 4, whatever level the vibrator has. Its `supportsVendorHaptics` tells whether the OS has that engine.

### `val frequencyRange: FrequencyRange`

The frequencies in hertz, from `minHz` to `maxHz`, that the device's actuator plays frequencies of 0 and of 1 at. Its `frequencyOf(hertz)` converts from hertz, and `hertzOf(frequency)` back. As far as the device tells: otherwise 80 Hz to 230 Hz, which the actuators of phones typically play. Level 3's OGGs are rendered at these frequencies, while level 4 has Android map them, which may use less of the range. A pulse lasts a period of its frequency in 80 Hz to 230 Hz, `FrequencyRange.DEFAULT`, on every device, so that it lasts the same everywhere. A format that reads frequencies in hertz gets the range before it has a player from `FrequencyRange.of(capabilities)`, with the capabilities of hapticlabsplayer-core's `HapticDevice`.

## Video views

Players play the audio of linked media, not its video. The separate library `io.hapticlabs:haptics-engine-video`, released along with the engine, shows the video in sync with a playback of any player. It plays videos with [Media3 ExoPlayer](https://developer.android.com/media/media3/exoplayer), which apps without video don't get.

- `HapticVideoView` is a view that shows a video, muted and letterboxed to fit, still at its start. Set its `source` to an http(s) URL, a file URI or an absolute path, and its `loadListener` to learn when the video is loaded or failed to load. `durationMillis` is how long the loaded video lasts, null before and for live streams. `playAlong(start)` plays it from where the playback that started at `start` is, at its media's speed, `rewind()` stops it at its start, and `pause()` stops it where it is, until `playAlong` plays it along again, such as with a playback that resumes from there. It holds a player while it's attached to a window, so detaching it sends it back to the start.
- `PlayAlongGroup` plays its members, such as `HapticVideoView`s, along with the latest playback passed to `playAlong(start)`, which returns what rewinds them once that playback ended, unless a later one started meanwhile. Views added while a playback plays join it from where it is.
- `player.playLooping(path, along = videoView)` plays a file on repeat with a view playing along. It takes `play`'s options, and each round lasts until both its playback and the view's video ended, so the longer of the two sets the loop's length. The next round then plays both from the start; only the first starts from `seekMillis`. It plays until aborted, which leaves the view where it is, so stop it in the completion callback. Preload the file, or each round loads it before it starts. It plays along anything that implements `PlaysAlong`, which can tell its `durationMillis`; `HapticVideoView`'s is its video's, once loaded. From Java, it's `LoopingPlaybackKt.playLooping(player, path, videoView, ...)`.

```kotlin
val videoViews = PlayAlongGroup().apply { add(videoView) }
var stopVideo = {}
player.play(path, startCallback = { stopVideo = videoViews.playAlong(it) }) { stopVideo() }

val abortLoop = player.playLooping(path, along = videoView) { videoView.pause() }
```

The video starts when the playback does, from where it is, and then runs on its own clock. If a playback is sought or a view joins it, the video seeks there, which stalls it briefly. Videos at URLs stream, and may fall behind while they buffer. If the video fails once it's loaded, such as when the device's decoder does, the view prepares it again and resumes it where the playback is. If it fails again before it's ready, the view waits for the next `playAlong` or `rewind` to try again.

## Development

- `./gradlew testDebugUnitTest` runs the unit tests. They cover playing along with playbacks and looping them, mixing, repeating, pulses, scaling, synthesizing and framing OGGs' haptic channel, seeking in envelopes, amplitude steps, envelope effects, effects of the OS's haptics engine, the cache, WAV writing, and mixing media and haptics durations.
- `./gradlew connectedDebugAndroidTest` runs the instrumentation tests on a device or emulator. They cover OGG writing and rendering, loading, streaming, metadata and playback, that pulses among vibration play as primitives, which they tell from the accelerometer of a device lying still, and on devices that play level 4 through the haptics engine of the OS, that they vibrate.
- The native build fetches [libogg](https://github.com/xiph/ogg) and [libvorbis](https://github.com/xiph/vorbis), which encode OGGs, and [Sonic](https://github.com/waywardgeek/sonic), which stretches their audio in time, from GitHub.
- To build against a local `hapticlabsplayer-core` instead of the published one, check out [HapticlabsAndroidPackage](https://github.com/HapticlabsIO/android-example) with its submodules. Then pass its path, as in `./gradlew -PhapticlabsAndroidPackageDir=../HapticlabsAndroidPackage assembleRelease`, or set the property in `~/.gradle/gradle.properties`.
- The players can build against a checkout of this repository through their `hapticsEngineDir` Gradle property, and Gradle doesn't allow different plugin versions in one build. So change the Android Gradle plugin and Kotlin versions in their `gradle/libs.versions.toml` files together with this one's.
- [The CI workflow](.github/workflows/ci.yml) builds, lints, runs the unit tests and stages the publication for each pull request to `main`. It doesn't run the instrumentation tests, which need a device.

## Releasing

A new `version` in [gradle.properties](gradle.properties) on `main` gets released by [the release workflow](.github/workflows/release.yml): it deploys both libraries to Maven Central with JReleaser, then tags the commit and creates a GitHub release. A deploy that fails leaves no tag, so running the workflow manually on `main` retries it. That's also how to release a version that is already in `gradle.properties`, such as the first one. The deploy needs these repository secrets, the same as hapticlabsplayer-core's:

| Secret | Content |
|---|---|
| `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` | Maven Central Portal user token for the `io.hapticlabs` namespace |
| `GPG_PUBLIC_KEY`, `GPG_SECRET_KEY`, `GPG_PASSPHRASE` | Armored key pair and passphrase to sign the artifacts with |
