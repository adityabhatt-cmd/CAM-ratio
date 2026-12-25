# Cam Ratio

A manual camera for Android with precise composition overlays.

## Install

1. On your phone, download [CamRatio.apk](https://github.com/adityabhatt-cmd/CAM-ratio/raw/main/download/CamRatio.apk) (2 MB).
2. Open the file and allow installs from your browser when Android asks.
3. On Samsung phones, if the install is blocked, turn off **Settings > Security and privacy > Auto Blocker**, install, then turn it back on.

New versions install over the old one. The app needs Android 11 or newer and asks only for the camera permission. It has no internet access.

## What it does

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
| `gl` | Live preview, zebra, peaking and histogram on the GPU |
| `ui` | Compose screen, dials and panels |

## Build

`./gradlew testDebugUnitTest assembleDebug` needs JDK 17+ and the Android SDK.

Release builds are signed with a private key that is not in this repository. Point `CAMRATIO_SIGNING` at its properties file and run `./gradlew assembleRelease`.
