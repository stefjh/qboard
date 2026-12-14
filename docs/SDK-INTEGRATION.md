# External runtime boundaries

QBoard owns the capability contracts in `core` and `workflows`. It has two
independent vendor adapters: `runtime-qvac` for local inference and `runtime-peer`
for the approved desktop workspace. The app composes them; workflows do not
import Android, QVAC, network or storage implementations.

## Local inference

The source, SDK coordinate, NDK and worker capability recipe are pinned in
[gradle/qvac-development.json](../gradle/qvac-development.json). Prepare a verified
project-local artifact repository with:

```bash
python3 tools/prepare-qvac-development.py
python3 tools/verify-qvac-development.py
```

`--rebuild` stages a new build of that recipe. Activation is atomic. A failed
build leaves the selected candidate intact. Gradle consumes only its exact
verified file set, with no `mavenLocal()`, sibling checkout, private endpoint or
version search fallback. Changes to the recipe, native payload and dependency
locks must be reviewed together. Weights are explicit downloads/imports, not APK
assets. Raw PCM allows the audio-decoder/FFmpeg libraries to be excluded.

For JVM-only changes, run `./gradlew :core:build :workflows:build`. Gradle
locates the local Maven repository during configuration and verifies its
contents when a build resolves the SDK or reads its native archive. The JVM
modules can therefore build before the native SDK cache has been prepared.

The candidate build and APK release check compare the packaged SDK worker with
`docs/release-evidence/sdk-worker.sha256`. For an SDK upgrade, derive that pin
from `assets/io/tether/qvac/sdk/barekit/worker/index.bundle` in the verified SDK AAR
before packaging the app.

The current recipe builds QVAC SDK 0.26.0 from its tagged Kotlin and
Android sources. One `npm ci --ignore-scripts` installs the locked published
worker and its Android peers. The preparation step checks the publisher's
archive SHA-256 and the nested generated Kotlin contract SHA-256 before
compiling the Kotlin client. Use `--contract-archive` to supply the same
verified archive locally.

The custom worker includes transcription, text generation and translation and
excludes the FFmpeg decoder. The patch normalizes generated AIDL command-line
comments in published source archives and maps native debug paths to stable
values. These steps keep Gradle metadata independent of checkout paths and
temporary filenames.

```mermaid
flowchart LR
    Recipe[Reviewed SDK recipe + manifest + lock + patch] --> Check[Immutable SdkBuildInputs]
    Check --> Stage[Exact upstream revision in disposable checkout]
    Stage --> Install[npm ci: frozen package graph]
    Install --> Bundle[Selected capability bundle + upstream ABI verification]
    Bundle --> Build[Kotlin host and Android shim source build]
    Build --> Cache[Atomic verified local Maven candidate]
    Cache --> Adapter[runtime-qvac]
    Evidence[Independent source and license qualification] -. release gate .-> Cache
```

The lock is a dependency identity boundary, not a license authority. Native
prebuilds still need corresponding-source/build-origin qualification. Local
artifact hashes detect drift; they do not authenticate all statically linked
upstream sources.

The SDK preparer also accepts `--source` with
a QVAC Git checkout and `--gradle` with the builder's Gradle launcher. It checks
the checkout's commit against the pin, exports committed SDK files into a temporary
directory, applies the same reviewed inputs, and builds a fresh candidate. Build
prerequisites include Java 17, Node 22.21+ on the 22.x line or Node 24.9+, npm,
Gradle 9.5.0, Android SDK 36 and the pinned NDK. Review native source and attribution evidence before binary distribution.

## Workspace integration

The separate [mobile adapter pin](../gradle/native-guest.json) and
[npm lock](../native-guest/package-lock.json) identify the Core client, its
reviewed compatibility patch and worker dependencies. The adapter uses packaged
worker assets and a non-exported Android service. It creates no TCP/HTTP listener
and does not download executable JavaScript at runtime. See
[WORKSPACE-RUNTIME.md](WORKSPACE-RUNTIME.md) for the verified behavior and the
public-source blocker. Updating the local SDK does not qualify a Core upgrade.

## Qualification

The public build includes the local speech SDK and the Desktop workspace adapter.
Use the [build instructions](../README.md#build-the-android-release-candidate) to produce the candidate.
Check the [third-party notices](THIRD-PARTY.md) against the release APK and verify the keyboard and Desktop pairing on a physical device.

The release audit checks the complete Desktop guest against
[its reviewed SHA-256](release-evidence/guest-worker.sha256). To renew the pin
after a guest change, run the locked offline guest build twice in clean output
directories and compare both bundles. Record the matching digest from those
builds before checking the packaged APK.

Gradle also checks the three locally resolved SDK modules against individual
SHA-256 entries in its dependency verification metadata. Those pins cover
the Android archives, Kotlin artifact, POMs and Gradle module descriptors.
When renewing them, compare the changed executable contents and dependency
descriptors against the reviewed source build before accepting any new digest.

The [RC1 dependency provenance audit](PACKAGE-PROVENANCE.md) identifies which SDK, Core and networking artifacts were traced to their publisher or reproduced from source.

For a publication review, run
`python3 tools/check-release.py --public-release --artifact app/build/outputs/apk/release/app-release-unsigned.apk`.
The report shows mismatched worker and lock pins under `evidence.provenance`,
pending guest attributions and inventory hashes under `evidence.guest_inventory`,
and the changed native entries under `artifact.native_inventory_comparison`.
Use the reviewed inputs and package sources to resolve these differences before
updating the approval records. Rebuild and rerun the gate before distribution.
