# Third-party notices

BlueCom itself is licensed under the [Apache License 2.0](LICENSE). It includes or links the
following third-party components, each under its own license.

## Bundled source code

| Component | Version | License | Where |
|---|---|---|---|
| [Opus](https://opus-codec.org) (libopus) | 1.5.2 | BSD-3-Clause | `third_party/opus/` (full text in `third_party/opus/COPYING`) |
| [RNNoise](https://github.com/xiph/rnnoise) | 0.2 | BSD-3-Clause | `third_party/rnnoise/` (full text in `third_party/rnnoise/COPYING`) |

Opus and RNNoise are compiled into the app as native libraries. Their copyright notices and
license conditions must be kept when redistributing source or binaries. Local changes to both
are listed in [third_party/README.md](third_party/README.md).

## Libraries pulled in by Gradle (not stored in this repository)

| Library | License |
|---|---|
| AndroidX (Core, Activity, Lifecycle, Navigation, DataStore, Room, CameraX) | Apache-2.0 |
| Jetpack Compose and Material 3 | Apache-2.0 |
| Hilt / Dagger | Apache-2.0 |
| Kotlin and kotlinx.coroutines | Apache-2.0 |
| [ZXing](https://github.com/zxing/zxing) core | Apache-2.0 |
| Google Play services Nearby (`play-services-nearby`) | Android Software Development Kit License / Google APIs Terms of Service (proprietary; not redistributed here, downloaded from Google Maven at build time) |

The default radio (Nearby Connections) needs Google Play services on the phone. The Wi-Fi Direct and
Bluetooth LE transports do not use any Google library.
