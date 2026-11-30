# Cura Mobile (Android)

> Three desktop-Cura-style stages: **Prepare** (STL model on the build plate,
> profiles), **Preview** (slicing settings, sliced wireframe, layer slider, send
> to printer) and **Monitor** (printer connection and status). Switch with the tabs
> or a horizontal swipe.

A native Android slicer powered by the real **CuraEngine** through JNI.
This is not a port of the Cura desktop GUI — it is a mobile frontend around the
same slicing engine.

## Features

* Pick an STL or **3MF** file with the system file picker. 3MF meshes (all objects
  in `3D/3dmodel.model`, including support objects) are converted to STL for CuraEngine
  and shown in the preview.
* 3D model preview with orbit rotation, pinch zoom and an XYZ move gizmo; up to
  150 000 STL triangles are kept so detailed models do not lose geometry.
* Basic print settings: layer height, infill, walls, temperatures, speed.
* Slicing in a background thread using CuraEngine.
* G-code statistics (size, layer count, estimated time from `;TIME:`).
* 2D layer preview with a slider.
* Full-model preview opened from the bottom button: a desktop-Cura-like wireframe
  of the sliced toolpaths (green walls, red supports) on a bed grid with a layer
  slider. Rotation buttons, pinch zoom and a reset-view button are provided.
* Save G-code to Downloads via MediaStore.
* Import Cura profiles from a PC: plain JSON and real `.curaprofile` files
  (ZIP archives with INI sections, including multi-entry global + extruder stacks).
* Save current settings as a new profile and delete imported profiles.
* Remember the last used profile, all basic/expert fields, printer settings and
  language choice across restarts. Changes are saved immediately.
* Slicing progress (stage name + percent) reported by CuraEngine itself through JNI hooks.
* Expert mode with about 20 additional slicing parameters.
* Styled UI with color-coded buttons and a soft gradient background; model rotation
  is always on (no extra button).
* UI in Russian and English — language follows the system locale
  (`values/strings.xml` and `values-en/strings.xml`); there is no in-app switch.
* Connect to **OctoPrint** and **Klipper (Moonraker)**: check connection, upload
  G-code, start a print and query status. The printer URL is pre-filled with `http://`.

## Why CuraEngine 4.13.2 instead of the latest version

Current CuraEngine (5.9 / 2026) is built with Conan and pulls in protobuf, gRPC,
Arcus, TBB, scripta, cura-formulae-engine and others. Cross-compiling all of that
for Android NDK is a separate large project. Version **4.13.2** has a minimal set of
dependencies (RapidJSON, stb, bundled Clipper) while being the same slicing engine
and using the same Cura 4.13.2 definition files
(`fdmprinter.def.json`, `fdmextruder.def.json`).

Migrating to a modern branch is a possible next step.

## Structure

```
app/src/main/cpp/         JNI bridge + CMake that builds CuraEngine into .so
app/src/main/java/...     Kotlin UI, ProfileManager, PrinterClient, STL/layer/G-code previews
app/src/main/assets/definitions/  Cura 4.13.2 definition files
app/src/main/res/values*/strings.xml  RU/EN localization
vendor/curaengine-4.13.2/ engine sources (AGPLv3, with JNI progress hooks in
                          CommandLine.cpp and Progress.cpp)
vendor/deps/rapidjson/    RapidJSON headers (MIT)
vendor/deps/stb/          stb headers (public domain)
tools/                    source list generator, test STL, mock printer server
```

## Building

Android Studio, SDK Platform 36, CMake 3.22.1 and NDK 28 are required (SDK Manager
can install them automatically).

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Installing over Wi-Fi

```powershell
adb connect 192.168.1.63:42117
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

For a GUI-free smoke test you can pass an STL path:

```powershell
adb shell run-as com.example.curaandroid mkdir -p files
adb push cube.stl /data/local/tmp/cube.stl
adb shell run-as com.example.curaandroid cp /data/local/tmp/cube.stl files/cube.stl
adb shell am start -n com.example.curaandroid/.MainActivity `
  --es stl_path /data/user/0/com.example.curaandroid/files/cube.stl
```

Generate the test cube with `python tools\make_test_stl.py cube.stl`.

### Debug intent extras

```powershell
adb shell am start -n com.example.curaandroid/.MainActivity `
  --es stl_path /data/user/0/com.example.curaandroid/files/cube.stl `
  --es profile_path /data/user/0/com.example.curaandroid/files/myprofile.json `
  --es printer_url http://192.168.1.54:18080 `
  --es api_key TESTKEY --ez auto_print true
```

## Profiles

Any Cura-style JSON is accepted: a root object `{"name": "...", "settings": {...}}`
(or `overrides`), or a flat object of setting values. Values may be strings, numbers,
booleans or `{"value": ...}` objects. Keys such as `layer_height` or
`infill_sparse_density` are applied to the UI fields; all other settings are passed
to CuraEngine as `-s key=value`. Values currently visible in the UI override the
stored profile values when slicing, so editing a field always takes effect.

Real `.curaprofile` files are also supported: a ZIP archive with INI-style
containers. All ZIP entries are merged; profiles with an empty `[values]` section
are still listed (they simply contain no explicit overrides).

"Export current profile" writes `cura-mobile-profile.json` to Downloads so it can
be moved to a PC or sent to another user. "Save as new profile" keeps the current
values inside the app, and "Delete profile" removes the selected imported profile.

## Printers

| Mode | Check | Upload | Start | Status |
|---|---|---|---|---|
| OctoPrint | `GET /api/version` | `POST /api/files/local` (multipart, `select=true`) | `POST /api/printer/command` `{"command":"start"}` | `GET /api/job` |
| Klipper / Moonraker | `GET /server/info` | `POST /server/files/upload` (`root=gcodes`) | `POST /printer/print/start` `{"filename":...}` | `GET /printer/objects/query?print_stats&virtual_sdcard` |

`X-Api-Key` is sent when the key field is filled. `usesCleartextTraffic` is enabled
in the manifest, so plain `http://` URLs work on a local network. A URL without a
scheme gets `http://` prepended automatically. For testing without a real printer
use `python tools\mock_printer.py` (port 18080).

## Current limitations

* Invalid numeric values (for example nozzle temperature `0`) are rejected before
  calling the engine — otherwise an `assert()` inside CuraEngine killed the process.
* `Application::run()` in CuraEngine uses singletons and `exit(1)` on errors; a
  second slice in the same process may keep stale state. A separate process or a
  direct `FffProcessor` entry point would be a cleaner solution.
* OpenMP is disabled: slicing is single-threaded (about 1.3 s for a 20×20×10 mm cube).
* No 3MF and no multi-extruder support; profiles are simplified (flat settings,
  no `inherits_from` resolution).
* No user/password auth and no HTTPS with self-signed certificates — only an API
  key and plain HTTP.
* No USB-OTG sending — network OctoPrint / Moonraker only.
* Network requests run on background threads but are not cancelled on rotation.
* The full G-code preview is a toolpath visualization, not a physically accurate
  mesh render; very large files are downsampled to 80 000 segments.

## Roadmap

1. Move to CuraEngine 5.9+ (Conan Android arm64 profile) or backport the needed features.
2. Run the slicer in a separate process/service for isolation.
3. Add 3MF and full Cura profile inheritance.
4. Add HTTPS/basic auth and USB-OTG sending.

## Licenses

* CuraEngine — **AGPLv3** (`vendor/curaengine-4.13.2/LICENSE`). If you distribute
  this application, its source must be available under AGPLv3 as well.
* RapidJSON — MIT, stb — public domain, Clipper — Boost Software License.
