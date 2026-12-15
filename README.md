# QBoard

**[Download QBoard v0.1-rc1 (signed APK)](https://github.com/stefjh/qboard/releases/download/v0.1-rc1/qboard-0.1-rc1-arm64.apk)**

Android 10+ · ARM64 · Prerelease · [Release notes and SHA-256](https://github.com/stefjh/qboard/releases/tag/v0.1-rc1)

QBoard is an independent, open-source voice keyboard for Android. Use it
alongside your typing keyboard. QBoard inserts text into the active field so
you can review and send it yourself.

Dictation, correction, translation and editable prompts work offline after
you download or import the models. Say `AI COMMAND … END AI COMMAND` to give
an instruction for the current recording.

Pairing with QV.AC Desktop 0.22.0 adds **Ask QV.AC**. Review the transcript and
destination before sending it to the approved project. Requests can include
confirmed clarification choices, your writing guidance and the phone’s time
and timezone. Audio and existing editor text stay on the phone. QBoard inserts
the answer in the original field, and follow-ups use the same chat until you
choose **New chat**. Linking an account device can sync private chats to the
phone. Enabled Desktop tools can use external services. [Desktop guide](docs/QVAC-DESKTOP.md)

## First use

1. Open **QBoard**, enable the keyboard in Android, and grant microphone access.
2. Choose your transcription language, then download or import the suggested
   model and tap **Continue setup**.
3. Set up translation or **Draft and AI commands** if you use them. Both are
   available later under **Models & storage**.
4. Tap **Choose keyboard**, select QBoard, then open **Try dictation**. In the
   practice field, tap **Listen**, speak, and tap **Stop**.
5. For desktop research, open **Connect QV.AC Desktop** in Settings and follow
   the [step-by-step pairing guide](docs/QVAC-DESKTOP.md#pair-qboard-with-desktop).
   It covers the workspace invitation, **Add people** in the project, and the
   account-device QR for Desktop execution.

Privacy and license notices are available offline under **Privacy & licenses**.

## Build the Android release candidate

Use JDK 17, Android SDK 36, NDK 29.0.14206865, Python 3.12 and Node 22.21+ on the 22.x line or 24.9+. Set `ANDROID_HOME` and `JAVA_HOME` before building. From the repository root, run

```sh
python3 tools/prepare-qvac-development.py &&
  ./gradlew :app:writeReleaseCandidateManifest &&
  python3 tools/check-release.py --public-release --artifact app/build/outputs/apk/release/app-release-unsigned.apk
```

Gradle installs the guest packages from their npm lock into a temporary build directory. For an offline build, populate the npm cache as well as the Gradle dependencies and use `--offline`.

The result is an unsigned arm64 APK for `io.github.stefjh.qboard`, version `0.1-rc2` (104). This build includes the real keyboard, local inference, the QR scanner and the Desktop workspace client.

### Qualify the signed APK for a Pixel

Have a protected builder check out the approved commit and build the unsigned APK there. Allow the protected job to attest only an approved release revision that it built. Keep its attestation key separate from the Android signing key. The builder runs the advisory scan below on its own build output. A completed scan exits 0 for no findings or 1 for matches. An incomplete scan exits 2 and cannot supply a release statement. The release statement separates the two packaged workers, the Android release runtime, and the remaining locked build and verification inputs. For matches, a release reviewer must record a rationale in `accepted_findings` for each accepted GHSA before the builder signs the statement. Preserve the statement and detached signature beside the release evidence.

```sh
python3 tools/check-malware-advisories.py . --include-vulnerabilities \
  --unsigned-apk app/build/outputs/apk/release/app-release-unsigned.apk > "$QBOARD_BUILD_STATEMENT"
```

Sign the statement bytes with the builder’s protected signing service (ECDSA P-256 with SHA-256, OpenSSL detached signature format). Configure `QBOARD_BUILDER_KEY` from the signing environment’s trust store. Supply the statement and signature as `QBOARD_BUILD_STATEMENT` and `QBOARD_BUILD_SIGNATURE`. Before the APK signer can access its key, its job must run this gate on its private, immutable copy of the APK. The check covers every APK byte, the checkout commit, dependency inventories and the signed review from the last 24 hours.

```sh
python3 tools/release_authorization.py --unsigned app/build/outputs/apk/release/app-release-unsigned.apk \
  --builder-key "$QBOARD_BUILDER_KEY" --build-statement "$QBOARD_BUILD_STATEMENT" \
  --build-signature "$QBOARD_BUILD_SIGNATURE"
```

After successful authorization, sign that same file and keep the signed APK beside the unsigned one as `app-release.apk`. Put your Android SDK build-tools directory on `PATH` so that `apksigner`, `zipalign` and `aapt` are available. Set `QBOARD_SIGNER_SHA256` to the 64 hexadecimal digits of the expected release certificate fingerprint from your signing records.

```sh
release_dir=app/build/outputs/apk/release
python3 tools/signed_candidate.py \
  --unsigned "$release_dir/app-release-unsigned.apk" --manifest "$release_dir/qboard-candidate.json" \
  --builder-key "$QBOARD_BUILDER_KEY" --build-statement "$QBOARD_BUILD_STATEMENT" --build-signature "$QBOARD_BUILD_SIGNATURE" \
  --signed "$release_dir/app-release.apk" --signer-sha256 "$QBOARD_SIGNER_SHA256" \
  --output "$release_dir/qboard-signed-candidate.json" &&
  adb -d install -r "$release_dir/app-release.apk"
```

Qualification checks the SDK revision and version against the source pin and compares the reported runtime libraries with the release lock. The separate JSON record includes the build-reported SDK cache origin and artifact-set digest, the release commit, both APK digests and the verified signing certificate. The signature covers the APK. Run the external harness against the clean release checkout. Supply its exact Git revision as the candidate. Add `--offline` if the caches are populated. Add `--android --geist-file PATH` for the JVM tests, adapter consumers and unsigned APK checks.

```sh
git clone --branch rc1-candidate-harness https://github.com/stefjh/qboard-pub.git ../qboard-review &&
  git -C ../qboard-review checkout --detach 6a2c8410d8d7afbba7880badd16abfe51adbf6ca &&
  test "$(git -C ../qboard-review rev-parse HEAD)" = 6a2c8410d8d7afbba7880badd16abfe51adbf6ca &&
  python3 -B ../qboard-review/review.py --candidate "$PWD" --revision "$(git rev-parse HEAD)"
```

For physical acceptance, use the same pinned harness with the signed receipt and APK. Begin onboarding with a clean installation and QBoard unselected.

```sh
python3 ../qboard-review/fixtures/tests/pixel-acceptance.py \
  --apk "$release_dir/app-release.apk" --candidate "$release_dir/qboard-signed-candidate.json" \
  --signer-sha256 "$QBOARD_SIGNER_SHA256"
```

## Dependencies

| Component | Versioned upstream input | Build record |
| --- | --- | --- |
| QVAC Android speech SDK 0.26.0 | [Release tag](https://github.com/tetherto/qvac/tree/sdk-v0.26.0/packages/sdk-kotlin) | [Revision, worker profile, contract and lock hashes](gradle/qvac-development.json) |
| Desktop peer client | [Core 1.0.0](https://registry.npmjs.org/@qvac/core/-/core-1.0.0.tgz), [Harness 1.0.1](https://registry.npmjs.org/@qvac/harness/-/harness-1.0.1.tgz) | [Mobile adapter pin](gradle/native-guest.json) and [npm integrity lock](native-guest/package-lock.json) |
| Peer transport | [Hyperswarm 4.17.2](https://registry.npmjs.org/hyperswarm/-/hyperswarm-4.17.2.tgz), [HyperDHT 6.37.0](https://registry.npmjs.org/hyperdht/-/hyperdht-6.37.0.tgz), [UDX 1.22.2](https://registry.npmjs.org/udx-native/-/udx-native-1.22.2.tgz) | [Guest dependency graph](native-guest/package-lock.json) |
| Android and Kotlin libraries | Google Maven and Maven Central coordinates | [Version catalog](gradle/libs.versions.toml), Gradle locks and [artifact checksums](gradle/verification-metadata.xml) |
| Geist variable font | [Vercel source revision](https://github.com/vercel/geist-font/tree/a2357c1398c81d88ff84823a2f50af3152ee8733) | [File hashes and upstream locations](app/licenses/Geist-provenance.json) |

Gradle fetches the pinned font for the first build and checks its bytes before packaging it with the OFL. For an offline build, pass `-PqboardGeistFile="/path/to/Geist[wght].ttf"` from that revision and populate the other dependency caches first. Speech and language model weights are optional downloads or imports on the device.

## Distribution

The SDK and Desktop worker have separate pinned inputs. [SDK build guide](docs/SDK-INTEGRATION.md) · [Desktop runtime](docs/WORKSPACE-RUNTIME.md) · [Engineering review](https://github.com/stefjh/qboard-pub/blob/711a075c6420d92fde5fd2ce82f3762fc611e39c/docs/ENGINEERING-REVIEW.md)

Before publishing the signed APK, verify its contents and complete the physical keyboard and Desktop pairing checks. QBoard’s own code is licensed under [Apache-2.0](LICENSE). Third-party packages, fonts and model weights retain their respective licenses. See the [notices](docs/THIRD-PARTY.md).
