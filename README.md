# moonlightVRmod

[![CI](https://github.com/Luan-Daniel/moonlightVRmod/actions/workflows/ci.yml/badge.svg)](https://github.com/Luan-Daniel/moonlightVRmod/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/Luan-Daniel/moonlightVRmod?include_prereleases&filter=vr-v*)](https://github.com/Luan-Daniel/moonlightVRmod/releases)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE.txt)

**Turn an Android phone and a cheap VR viewer into a SteamVR headset, streamed from your own PC
with open source tools.** moonlightVRmod is a fork of
[Moonlight for Android](https://github.com/moonlight-stream/moonlight-android) with a VR mode:
it shows the stream through your viewer's lenses, sends your head movement to the PC, and
corrects each frame for your latest head movement (reprojection with prediction), so turning
your head feels smooth even over Wi-Fi.

It is the phone half of the project. The PC half is
**[SunshineVRBridge](https://github.com/Luan-Daniel/SunshineVRBridge)**, which makes the phone a
headset in SteamVR. Everything else is the normal Moonlight you know: pairing, streaming apps
and games, controllers.

> **Status: early test builds.** First tests with SteamVR and a real phone went well, but only
> a few phones and viewers have been tried, so expect rough edges. Reports are welcome in
> [Issues](https://github.com/Luan-Daniel/moonlightVRmod/issues).

**Quick links:** [Download](https://github.com/Luan-Daniel/moonlightVRmod/releases) ·
[PC setup guide](https://github.com/Luan-Daniel/SunshineVRBridge/blob/main/docs/setup.md) ·
[VR mode docs (pt-BR)](docs/VR.md) · [Changelog (pt-BR)](docs/VR-CHANGELOG.md) ·
[PC bridge](https://github.com/Luan-Daniel/SunshineVRBridge)

## How the pieces fit

| Project | Runs on | Role |
|---|---|---|
| [Sunshine](https://github.com/LizardByte/Sunshine), [Apollo](https://github.com/ClassicOldSong/Apollo), [Vibeshine / Vibepollo](https://github.com/Nonary/vibeshine) | PC | Streaming host: captures the monitor where SteamVR draws and streams it as video. Used as is. |
| [SunshineVRBridge](https://github.com/Luan-Daniel/SunshineVRBridge) | PC | Receives the head pose, feeds SteamVR through its own driver, starts the VR session as one app of the host. |
| **moonlightVRmod** (this repo) | Android | Plays the stream split for both lenses, sends the head pose to the bridge, reprojects each frame. |
| [SteamVR](https://store.steampowered.com/app/250820/SteamVR/) | PC | Runs the VR games and sees the phone as a headset. |

```
          head pose (UDP 6970)
  phone ─────────────────────────► SunshineVRBridge ──► SteamVR driver ──► virtual monitor
    ▲  ◄── which pose each frame used ──┘                                        │
    └──────────── video: Sunshine / Apollo / Vibeshine (unchanged) ◄── captures ─┘
```

## Get started

1. Set up the PC first: follow the
   [SunshineVRBridge quick start](https://github.com/Luan-Daniel/SunshineVRBridge#get-started)
   (streaming host + SteamVR + the bridge's `setup.cmd`).
2. Download `moonlightVRmod-<version>.apk` from
   [Releases](https://github.com/Luan-Daniel/moonlightVRmod/releases) and install it. It shows
   up as **Moonlight VR** and installs next to the official Moonlight, which it does not touch.
3. Add and pair your PC as in Moonlight. Then long-press the PC and turn on **VR mode** (it is
   remembered per PC).
4. In **Settings → VR mode**, import your viewer: scan its QR code with the camera and open the
   link with Moonlight VR, or pick a photo of the code.
5. Start the **VR (SteamVR)** app, put the phone in the viewer. Volume up recenters the view.

### Features

- Head tracking from the phone's sensors at up to 200 Hz (more with Android 12+ permission),
  with the system's fusion or our own (Madgwick, Mahony), with or without the magnetometer.
- Lens rendering for Cardboard-style viewers, with the exact lens profile from the viewer's
  QR code, or presets and custom values.
- Rotational reprojection (timewarp) and head prediction on the phone, both on by default; the
  PC tells the phone the exact pose of every frame through a small mark in the image.
- Field of view, resolution and refresh rate sent to the PC, so SteamVR renders exactly what
  the lenses show (symmetric, asymmetric or custom FOV, set on the bridge).
- Pose can also go to extra destinations such as a SlimeVR-Server.
- A `VR:` line in Moonlight's performance overlay: pose mark rate, pose-to-screen latency,
  timewarp angle.

### Which versions go together

| moonlightVRmod | SunshineVRBridge | Protocol |
|---|---|---|
| 0.1.0 and later | 0.2.1 and later | v2 (RENDER_INFO, FRAME_POSE, alternating pose mark) |

## Documentation

| For | Document |
|---|---|
| Users | [PC setup guide](https://github.com/Luan-Daniel/SunshineVRBridge/blob/main/docs/setup.md) (English): hosts, monitor, phone settings, troubleshooting |
| Users | [VR mode](docs/VR.md) (pt-BR): every setting, viewer QR import, the overlay numbers |
| Users | [VR changelog](docs/VR-CHANGELOG.md) (pt-BR): what changed in each build and what to test |
| Developers | [VR mode, "Código" section](docs/VR.md#código): the classes and the few places where Moonlight's own code changed |
| Developers | [Pose protocol](https://github.com/Luan-Daniel/SunshineVRBridge/blob/main/docs/protocol.md), shared with the bridge |
| Developers | [Building](#building) and [releases](#releases) below |

**Em português:** o moonlightVRmod é um fork do Moonlight para Android que transforma o
celular num headset do SteamVR, junto com o
[SunshineVRBridge](https://github.com/Luan-Daniel/SunshineVRBridge) no PC. Baixe o APK em
[Releases](https://github.com/Luan-Daniel/moonlightVRmod/releases); a documentação do modo VR
está em [docs/VR.md](docs/VR.md) e o histórico em [docs/VR-CHANGELOG.md](docs/VR-CHANGELOG.md).

## Building

* Install Android Studio and the Android NDK.
* Run `git submodule update --init --recursive` in the repository.
* Create `local.properties` with `ndk.dir=` set to your NDK directory.
* Build with Android Studio or Gradle (prebuilt native dependencies are downloaded by Gradle).
  `./gradlew assembleNonRootVrmodDebug` builds **Moonlight VR**;
  `./gradlew testNonRootVrmodDebugUnitTest` runs the VR unit tests.

The code builds in two brands: `vrmod` (**Moonlight VR**, app ID `com.limelight.vrmod`, the one
we release) and `original` (Moonlight's own name and app ID, for testing). Details in
[docs/VR.md](docs/VR.md#duas-builds-original-e-vrmod). CI builds both on every push and keeps
the APKs as artifacts.

## Releases

1. Bump `vrmodVersion` in `app/build.gradle` and add the entry to
   [docs/VR-CHANGELOG.md](docs/VR-CHANGELOG.md).
2. Merge to `master`. That is all: the [release workflow](.github/workflows/release.yml) sees
   that there is no release `vr-vX.Y.Z` yet, creates it with the changelog entry as notes,
   runs the VR unit tests, builds Moonlight VR, attaches `moonlightVRmod-X.Y.Z.apk` with its
   SHA-256 and publishes it. Pushes that do not change `vrmodVersion` do nothing.

With the signing secrets set (see the workflow file) the APK is signed with the project's
release key and updates in place; without them the debug APK is attached. Publishing a release
by hand with tag `vr-vX.Y.Z`, or running the workflow by hand, rebuilds an existing tag.

## Credits

- **[Moonlight](https://moonlight-stream.org)**, the client this fork is built on, by
  [Cameron Gutman](https://github.com/cgutman), [Diego Waxemberg](https://github.com/dwaxemberg),
  [Aaron Neyer](https://github.com/Aaronneyer), [Andrew Hennessy](https://github.com/yetanothername)
  and all Moonlight contributors. Moonlight is the work of students at
  [Case Western](http://case.edu) and was started as a project at [MHacks](http://mhacks.org).
  Moonlight also has a [PC client](https://github.com/moonlight-stream/moonlight-qt) and an
  [iOS/tvOS client](https://github.com/moonlight-stream/moonlight-ios).
  Please report VR mode problems here, not to Moonlight.
- [Sunshine](https://github.com/LizardByte/Sunshine) (LizardByte),
  [Apollo](https://github.com/ClassicOldSong/Apollo) (ClassicOldSong) and
  [Vibeshine / Vibepollo](https://github.com/Nonary/vibeshine) (Nonary): the streaming hosts.
- [Google Cardboard SDK](https://github.com/googlevr/cardboard): the lens distortion model and
  the viewer profile format (`DeviceParams`), reimplemented here in Java.
- [ZXing](https://github.com/zxing/zxing) for reading viewer QR codes from images.
- [SlimeVR](https://github.com/SlimeVR/SlimeVR-Server) and
  [OwoTrack](https://github.com/abb128/owoTrackVRSyncMobile): the tracker UDP protocol the pose
  is sent with.
- Orientation filters after S. Madgwick ("An efficient orientation filter for inertial and
  inertial/magnetic sensor arrays") and R. Mahony et al. ("Nonlinear Complementary Filters on
  the Special Orthogonal Group").

## License

GPL-3.0, like Moonlight: see [LICENSE.txt](LICENSE.txt). The libraries keep their own licenses
(for example ZXing, OkHttp and jmDNS under Apache-2.0, and the Moonlight core
`moonlight-common-c` under GPL-3.0).
SunshineVRBridge, on the PC, is a separate program under the MIT license.

Moonlight VR uses its own app ID and name, as Moonlight's maintainers ask of forks; please keep
it that way if you publish your own build.
