# BathyApp

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![CI](https://github.com/St0n89/BathyApp/actions/workflows/android.yml/badge.svg)](https://github.com/St0n89/BathyApp/actions/workflows/android.yml)
[![GitHub release](https://img.shields.io/github/v/release/St0n89/BathyApp.svg)](https://github.com/St0n89/BathyApp/releases)

Android app for **bathymetry and marine seismic survey planning**: pick an area
on a shaded satellite globe, load a depth grid, cut depth profiles, export
GeoTIFF/CSV, and turn a survey line into `env.jl` / `source.jl` model files for
the [Fdtd2DElastic](https://github.com/St0n89/Fdtd2DElastic) Julia suite.

Pure Kotlin + Jetpack Compose, no binary blobs in the repository. The NetCDF-3
reader, GeoTIFF reader/writer, WCS client, GEBCO crop client, Web-Mercator tile
math, globe renderer, profiler and the FDTD exporters are hand-written
(`:core` is plain Kotlin/JVM and unit-tested; `:app` is the Compose UI).

## Features

- **Globe home view**: hand-written orthographic renderer in a Compose `Canvas`.
  The base texture is a NASA Blue Marble Next Generation composite (July 2004,
  global bathymetry shading included), downsampled to 16384 x 8192 and shipped as
  palette-indexed RLE text assets (`ne1_50m*.txt`, 50 shards) that are decoded and
  mip-mapped at load time. Vector coastlines (Natural Earth 50 m) and the
  graticule stay on top; the area box can be dragged, resized and zoomed down to
  a few hundred metres of span.
- **Optional online satellite layer** (off by default): Esri World Imagery XYZ
  tiles for the visible window, geo-referenced so they stay aligned with the
  coastlines, with an on-device LRU disk cache and instant fallback to the baked
  texture when offline.
- **Bathymetry sources**
  - **GEBCO 2026** (online, worldwide, 15 arc-second): server-side crop via
    `download.gebco.net`, polled to completion and cached on device.
  - **EMODnet Bathymetry WCS** (online, European waters, 3.75 arc-second
    coverages, request splitting to stay under the server cell limit).
  - **Local files**: GEBCO classic NetCDF (CDF-1/CDF-2) and single- or
    multi-band float GeoTIFF (uncompressed, Deflate, LZW, PackBits; strips or
    tiles).
- **Depth profiles**: great-circle profile between two points with a labelled
  chart (nice-step axes) and summary statistics.
- **Exports** via the system file picker (SAF): GeoTIFF (float32, north-up),
  grid CSV, profile CSV.
- **Seismic survey mode**: place a source and up to ten receivers on the map or
  define an A-B profile line, edit them on a 2-D depth section, load seafloor
  sediment thickness from GlobSed v3 (NOAA NCEI, one-time download, cached), and
  export `env.jl` + `source.jl` with Hamilton-style geoacoustic classes
  (mud/sand/rock over basement), PML boundaries and `MonopoleSource`/`Receiver`
  arrays matching the Fdtd2DElastic contract.
- **Grid conventions**: rows north-first, columns west-first, bounds on outer
  cell edges, elevations positive up (water depth negative), as in the
  EMODnet/GEBCO sources.

## Installation

- **IzzyOnDroid / F-Droid client**: add the
  [IzzyOnDroid repo](https://apt.izzysofts.de/fdroid/repo?fingerprint=3F:0A:20:1C:68:71:D0:DE:BB:1D:B5:54:03:9B:1B:82:3F:DB:17:36:69:F6:0F:8D:C7:9A:CE:66:9B:EE:FA:FB)
  (`https://apt.izzysofts.de/fdroid/repo`) and install `io.github.st0n89.bathyapp`.
- **Obtainium / direct download**: signed release APKs are attached to every
  [GitHub release](https://github.com/St0n89/BathyApp/releases);
  [Obtainium](https://github.com/ImranR98/Obtainium) can follow the releases page.
- Official **F-Droid** inclusion is in progress; the build recipe lives in
  [`fdroid/io.github.st0n89.bathyapp.yml`](fdroid/io.github.st0n89.bathyapp.yml).

Release APKs are signed with the project release key; updates install over each
other with `adb install -r` (same certificate, higher `versionCode`). Debug
builds use a per-machine debug key and cannot replace a release install.

## Building

No binary wrapper jar is committed; CI pins Gradle 8.9.

```bash
gradle :core:test :app:assembleDebug
```

with JDK 17, Gradle 8.9, AGP 8.6.1, Kotlin 2.0.20, `compileSdk 35`. The APK ends
up in `app/build/outputs/apk/debug/`. On a memory-constrained machine, keep
`org.gradle.jvmargs` small (`-Xmx448m -XX:MaxMetaspaceSize=288m`) and run
`:app:packageRelease` separately if the D8 merge gets killed.

### CI / releases

`.github/workflows/android.yml` runs the unit tests and builds debug + release
APKs on every push and pull request, uploads them as artifacts and attaches them
to a GitHub Release for `v*` tags. Failing builds append to one rolling
`CI build failures` issue, which is closed automatically by the next green run.

Signing in CI uses the repository secrets `BATHY_KEYSTORE_B64`,
`BATHY_KEYSTORE_PASSWORD`, `BATHY_KEY_ALIAS` and `BATHY_KEY_PASSWORD`; without
them CI falls back to an ephemeral key, which produces APKs that cannot update a
previous install.

## Data attribution

- GEBCO Compilation Grid, https://www.gebco.net
- EMODnet Bathymetry, https://emodnet.ec.europa.eu/en/bathymetry
- GlobSed v3 sediment thickness (Olson et al.), NOAA NCEI
- Natural Earth 50 m coastlines and land polygons, public domain,
  https://www.naturalearthdata.com
- NASA Blue Marble Next Generation (July 2004, with bathymetry), NASA Earth
  Observatory / Visible Earth
- Optional satellite layer: Esri World Imagery, attribution "Esri, Maxar,
  Earthstar Geographics, and the GIS User Community"

## License

MIT, see [LICENSE](LICENSE).
