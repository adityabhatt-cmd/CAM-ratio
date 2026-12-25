# Cam Ratio

A camera for Android with full manual controls, automatic modes that merge several frames into one better photo, and precise composition overlays. Everything runs on the phone, without internet.

## Install

1. On your phone, download [CamRatio.apk](https://github.com/adityabhatt-cmd/CAM-ratio/raw/main/download/CamRatio.apk) (50 MB).
2. Open the file and allow installs from your browser when Android asks.
3. On Samsung phones, if the install is blocked, turn off **Settings > Security and privacy > Auto Blocker**, install, then turn it back on.

New versions install over the old one. The app needs Android 11 or newer and asks only for the camera permission. It has no internet access.

## Modes

| Mode | What the shutter does |
|---|---|
| **Night** | Merges up to 12 longer frames. Hold still, or rest the phone and it exposes longer |
| **Portrait** | Blurs the background from a depth map of the photo. Saves the original too |
| **Auto** | Merges several frames to remove noise and bring back bright areas |
| **Pro** | One photo with your own settings, in JPEG, RAW or both |
| **Pano** | Joins frames as you turn, up to about 200 degrees |
| **3D** | A photo that moves as you tilt the phone, plus a clip to share |

These modes work with any lens and need no second camera or depth sensor. Phones that offer less get simpler versions: shorter bursts, smaller frames, or JPEG frames when plain ones are not offered.

## Pro controls and aids

- **Manual controls:** ISO, shutter, EV (-3 to +3), white balance presets and Kelvin, focus, zoom. Any one can stay on Auto.
- **Capture:** JPEG, RAW (DNG) or both, self-timer, time-lapse. Volume keys also take photos.
- **Aids:** RGB and brightness histogram, zebra stripes, focus peaking, two-axis level, light meter.
- **Frames:** 4:3, 3:2, 16:9, 1:1, 4:5, 9:16, 2.39:1. Overlays, histogram and metering always follow the active frame.
- **Overlays:** thirds, phi grid, golden spiral, golden triangles, diagonals, centre, dynamic symmetry, fifths.

Overlays are never saved into photos. JPEGs are cropped to the chosen frame; RAW files always keep the whole sensor, without digital zoom.

What works depends on what your phone opens to other apps. **Tools > This phone** lists it.

## How the code is laid out

| Folder | Contents |
|---|---|
| `core` | Pure maths with unit tests: overlays, frames, exposure, metering, white balance, lenses, level |
| `camera` | Camera2: finding lenses, sending settings, taking and saving photos |
| `gl` | Live preview, zebra, peaking and histogram on the GPU, 3D photo viewer and clip |
| `photo` | Burst merging, tone, portrait blur, panorama joining and depth, mostly pure Kotlin with unit tests |
| `ui` | Compose screen, dials and panels |

## Build

`./gradlew testDebugUnitTest assembleDebug` needs JDK 17+ and the Android SDK. Add `-Psimulator` for a build that runs on the Android emulator.

Release builds are signed with a private key that is not in this repository. Point `CAMRATIO_SIGNING` at its properties file and run `./gradlew assembleRelease`.

## Third-party parts

- [Depth Anything V2 Small](https://huggingface.co/depth-anything/Depth-Anything-V2-Small), Apache License 2.0, in the [ONNX version](https://huggingface.co/onnx-community/depth-anything-v2-small) with 8-bit weights (`app/src/main/assets/depth.onnx`). Its larger versions have a non-commercial licence, so do not swap them in.
- [ONNX Runtime](https://github.com/microsoft/onnxruntime), MIT License.
