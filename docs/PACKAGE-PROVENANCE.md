# RC1 dependency provenance

Reviewed 14 December 2026 for QBoard 0.1-rc1 (103), Android arm64. The
[receipt](release-evidence/package-provenance.json) binds the review to the
worker and lockfile hashes.

- **QVAC SDK 0.26.0.** Signed npm provenance identifies the publisher's
  release workflow and commit `852e5541277351a18f2c3d15a879dba99efe29a4`.
  A clean JDK 17 replay reproduced all 105 versioned Maven files. Maven
  index timestamps and their checksum sidecars account for the differences.
- **Desktop guest.** Two clean offline builds reproduced the worker, notices
  and 155-entry inventory. The `@qvac/core@1.0.0` registry archive and QBoard's
  changes account for the packaged Core files. The corresponding upstream
  Core source build remains unverified.
- **Native payload.** All 58 libraries match the recorded SDK, AndroidX,
  Bare Kit, NDK or reproduced Desktop guest inputs, with NDK stripping
  where recorded. The [native inventory delta](release-evidence/dev-chat-reuse-native-delta.json)
  records those incoming binaries. The underlying source builds of the
  publisher's native prebuilds remain unverified.

All 199 bundled npm versions passed archive integrity and registry signature
checks. All 120 advertised build attestations verified. The publisher chose a
reconstructed ISC attribution for `noise-curve-ed@2.1.0`. [Upstream notice request](https://github.com/holepunchto/noise-curve-ed/issues/8)

Use the [SDK build guide](SDK-INTEGRATION.md) and [release procedure](../README.md#build-the-android-release-candidate)
to replay the checks. The receipt preserves the earlier review's source
revision and archive hash. [Historical replay procedure](https://github.com/stefjh/qboard-pub/blob/711a075c6420d92fde5fd2ce82f3762fc611e39c/docs/PACKAGE-PROVENANCE.md#repeating-the-checks)
