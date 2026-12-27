# Optional Media3 SABR VOD Source — Provenance & Attribution

Adapted for SmartTube VOX (`minSdk 21`, `Java 8`, `AndroidX Media3 1.2.1`) from:
- **Upstream Repository:** `https://github.com/yuliskov/NewTube` (`:sabr-media3` module)
- **Pinned Source Commit:** `6f96a1b42bb9272935360d7e5aec34d35f2753f0`
- **License:** MIT License (`LICENSE-NEWTUBE`, Copyright (c) 2020-present yuliskov) and Apache License 2.0 (`UPSTREAM-LICENSE`), compatible with VOX.
- **Asset Directory:** `common/src/main/assets/vox-sabr-legal/`

## Retained Protocol & UMP Definitions
- The schemas in `common/src/main/proto/sabr/` derive from `exoplayer-amzn-2.10.6/library/sabr/src/main/proto/sabr` with Java package `com.newtube.sabr.proto.*` (isolated from Legacy `com.google.android.exoplayer2.source.sabr.protos.*`, zero class collisions).
- Generated Java classes are build artifacts produced via `com.google.protobuf` plugin `0.9.5` and `protoc` / `protobuf-javalite` `3.17.3`.
- The four `ump` Java classes (`UMPDecoder`, `UMPInputStream`, `UMPPart`, `UMPPartId`) adapt `library/sabr/.../parser/ump` using bounded `InputStream`s (fail-closed on truncated integers/parts, excessive controls, and unknown framing).
- `SabrProtocol`, `VoxMedia3SabrMediaSource`, `VoxMedia3SabrMediaPeriod`, `VoxMedia3SabrSampleStream`, `VoxSabrTransportPolicy`, `VoxNoRedirectHttpDataSource`, and `SabrSubtitleSourceFactory` are backported to `androidx.media3:media3-{exoplayer,common,datasource,extractor}:1.2.1` with VOX redirect/credential/timeout/cancel/Retry-After hardening.

## Synthetic Test Fixtures
- Unit/E2E fixtures in `common/src/test/resources/` (`aac.mp4`, `avc.mp4`, `avc-low.mp4`, `opus.webm`, `vp9.webm`, `sabr_fixtures/`) are synthetic FFmpeg outputs; no downloaded media, music, or user data is included.
