# Third-party dependencies and notices

QBoard's original source and documentation are licensed under
[Apache License 2.0](../LICENSE). [NOTICE](../NOTICE) identifies QBoard and retained
attributions. Third-party components and models keep their own licenses.
No code, resources or build files were copied from another keyboard.

This is a component inventory and a record of unresolved audit work. It is not
a legal opinion or a completed corresponding-source audit. Review the outstanding native attributions against the final APK before distribution.

## Distribution inventory

| Component | License declared by upstream | Distribution and source evidence |
| --- | --- | --- |
| QBoard original source | Apache-2.0 | Root LICENSE and NOTICE; copies packaged under assets/licenses, checked for byte equality. |
| Kotlin, coroutines and serialization | Apache-2.0 | Pinned Maven coordinates, Gradle locks and verification metadata; include applicable notices in the final artifact inventory. |
| CameraX and ZXing, if scanner included | Apache-2.0 | FLOSS Android camera and QR implementation; no Google Play Services/ML Kit runtime. Check the resolved dependency graph for the final profile. |
| QVAC SDK | Apache-2.0 | Source revision and worker recipe in gradle/qvac-development.json; upstream LICENSE and NOTICE retained in the AAR. |
| QV.AC Core mobile workspace host | Apache-2.0 declared in the npm package | Public corresponding source is not established: the package's advertised qvac-core repository returned unauthenticated 404 during the 2026-11-19 review. A successful npm install or readable compiled JS is not this source qualification. |
| QVAC inference and Bare native libraries | Apache/MIT/ISC and bundled third-party terms | Each final native library needs an exact source revision, patches, license and accepted build origin. SDK-level declarations are not a complete binary inventory. |
| Bergamot Translator and Mozilla certificate data | MPL-2.0 | Exact source links and license text packaged as described below; review against final native bytes. |
| Geist font | OFL-1.1 | Pinned font bytes, upstream license and provenance below. |
| Gradle wrapper | Apache-2.0 | Unmodified wrapper and upstream license below; build-time tooling. |

The public model catalog currently declares Apache-2.0 (TranscribePsy, Qwen,
TranslatePsy and MOSS), MIT (Whisper) and CC-BY-4.0 (NVIDIA Parakeet). Weights are
separate opt-in downloads, not APK contents. Keep model source links, licenses and
attribution available when offering a download. The pinned
[TranslatePsy model card](https://huggingface.co/qvac/TranslatePsy-EuroNano/blob/3a5e1e4e2f7001ff5cfd79785bef03cf19281b73/README.md)
declares Apache-2.0. Catalog declarations do not establish a new benchmark result
or independently prove upstream training-data rights.

The SDK NOTICE describes its entire model registry, including models QBoard does
not offer. Its Gemma/Llama/OpenRAIL text does not establish that those model weights
are packaged in QBoard. Conversely, an Apache-licensed SDK does not relicense any
restricted model. Preserve upstream notices; audit the actual bytes and catalog.

The Gradle wrapper scripts and JAR are unmodified upstream Gradle 9.5.0 files:
https://github.com/gradle/gradle/tree/v9.5.0

Their accompanying upstream license text is retained at:
gradle/wrapper/LICENSE-Gradle.txt

The wrapper JAR was verified against Gradle's published SHA-256:
497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7
https://services.gradle.org/distributions/gradle-9.5.0-wrapper.jar.sha256

The binary Gradle distribution is pinned by distributionSha256Sum in wrapper
properties. Gradle, AGP and the Kotlin compiler are build tools.

The keyboard ships Kotlin coroutines, the QVAC Kotlin SDK and its native inference
libraries. The Desktop adapter uses CameraX, ZXing and a separately pinned QV.AC
Core worker for pairing and communication with the approved Desktop agent.
Review the licenses of every distributed native addon and downloadable model
before uploading the first release. The [model catalogs](MODEL-SETUP.md) and
[SDK pin](../gradle/qvac-development.json) identify the artifacts to review.

## QVAC local inference runtime

The worker uses raw PCM for dictation, so it can omit the native FFmpeg
decoder. Verify its absence in the final APK or AAB when changing the pinned
SDK or worker profile. A feature toggle or a separate Gradle module alone
would still distribute any native library that appears in the artifact.

The SDK build packages the [MPL notices and source links](../runtime-qvac/src/sdk/assets/licenses/QVAC-MPL-NOTICES.txt)
and [MPL 2.0 license text](../runtime-qvac/src/sdk/assets/licenses/MPL-2.0.txt).
These cover the Bergamot Translator embedded by `@qvac/translation-nmtcpp`
and the Mozilla CA data embedded by `bare-tls`. The Bergamot fork revision,
vcpkg port and build patch are pinned in the notice. The translation binary's
build path contains the vcpkg hash prefix `a66e624b81`, which matches the
published source archive checksum and build patch. The Mozilla source link
is pinned to a commit that matches the SHA-256 inside the PEM embedded in
both TLS libraries. These notices supplement the SDK's bundled `LICENSE`
and `NOTICE`.

Before public distribution, verify the exact covered source and build patches
against each retained prebuilt and keep a durable copy alongside the release.
Complete the third-party inventory for that artifact and for any separately
distributed model weights. The internal installation build is not a public
redistribution audit.

## Geist font (2026-11-03)

The app bundles a pinned [Geist variable font](https://github.com/vercel/geist-font/tree/a2357c1398c81d88ff84823a2f50af3152ee8733/fonts/Geist/variable).
See the [upstream revision and hashes](../app/licenses/Geist-provenance.json).
The [SIL Open Font License 1.1](../app/src/main/assets/licenses/Geist-OFL.txt)
is packaged into the APK at `assets/licenses/Geist-OFL.txt`. The font is public QV.AC
website branding reference, not a claim of the consumer app's exact Android font.

## Open guest distribution reviews

Public qualification checks the final inventory against `docs/release-evidence/guest-inventory.sha256` and requires an empty pending list. On 2026-12-05 the source review found no root legal file in these four locked archives. The autobee README declares Apache-2.0. The corestore and varint READMEs declare MIT. The exact noise-curve-ed tag matches the published files. The evidence still leaves the distribution decisions below open. Record the publisher’s reviewer, date, exact-version evidence and disposition, rebuild the guest, and refresh the digest only after verifying the regenerated inventory.

| Archive | Declared terms | Missing evidence | Locked integrity |
|---|---|---|---|
| [autobee 2.15.0](https://registry.npmjs.org/autobee/-/autobee-2.15.0.tgz) | Apache-2.0 | Applicable attribution for this exact archive | `sha512-uQT+YQ2AbJDmaabScJ4P4Co6XrDqGcGbeBQhvGkOarRm9Bed7+8XAvE6sYqvNJR1D2orhgBxBDYTsQW6rSsGeA==` |
| [corestore 7.16.1](https://registry.npmjs.org/corestore/-/corestore-7.16.1.tgz) | MIT | Applicable copyright text | `sha512-Zk2lirmXxNKxdKp7aqObnPxQKUzc+DmAfzff45EZDxSeW2k8UbXlEEPrg35Xme5OC6E/ZkZgSZaAe3Ki9NI44w==` |
| [noise-curve-ed 2.1.0](https://registry.npmjs.org/noise-curve-ed/-/noise-curve-ed-2.1.0.tgz) | ISC | Applicable copyright text | `sha512-zAzJx+VwZM3w6EA1hTmDhJfvAnCeBQn/1FAeZ0LtGxCcCtlAK/uJXQVF/eDVUOaAZ286lHlx77WJ+qj9SmsRRg==` |
| [varint 5.0.0](https://registry.npmjs.org/varint/-/varint-5.0.0.tgz) | MIT | Applicable copyright text | `sha512-gC13b/bWrqQoKY2EmROCZ+AR0jitc6DnDGaQ6Ls9QpKmuSgJB1eQ7H3KETtQm7qSdMWMKCmsshyCmUwMLh3OAA==` |
