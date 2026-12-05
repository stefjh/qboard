# QV.AC workspace runtime boundary

Joining the workspace enables project review. Ask requires linking the phone as an account device and saving the reviewed agent approval. Device
pairing uses a separate private replica, a separate consent step and the existing
project and agent selection. Local dictation, correction and translation
do not use this connection. Only a confirmed voice request uses the selected
desktop agent; the Android editor remains its answer destination, never an
implicit source of context. QBoard inserts a finished message but never presses
Send.

## Ownership

Both outbound adapters receive the same one-method `OutboundTextAuthorizer`.
The keyboard renders review state and returns a decision for a single ticket.
The workflow owns cancellation, the pause deadline and the confirmed destinations.
Every newly allocated chat requires confirmation during a pause. The Desktop preview
shows how much of the request timeout remains. Choosing New chat skips reading the
previous chat reference during the handshake. Continuation and clarification still
require an intact reference whenever one was saved.
The Desktop adapter binds the preview, chat and turn in a `PreparedDesktopTurn`
before review. The editor adapter rechecks its editor lease and selection at insertion.

The workflow boundary separates `WorkspaceEnrollment` (inspect/join/leave) from
`AgentConnector` / `AgentExchange` (one approved request). Android invitation
scanning is a third port. `WorkspaceConnection` is their composition holder,
not a single interface that grants all three authorities.

`EndpointId`, `WorkspaceId`, `AgentId` and `ProviderIdentity` are bounded opaque
values in `core`. QVAC's exact 64-hex key format is checked in `PeerProtocol` and
the existing saved-grant codec, rather than imposed on every future connector.
Stored grant fields, consent markers and hashing bytes remain unchanged; typed
IDs do not silently migrate or reapprove a saved grant.

```mermaid
flowchart LR
    UI[Keyboard and workspace settings] --> Ports[Workflow agent contracts]
    Ports --> Peer[runtime-peer: checked Kotlin adapter]
    Peer --> Binder[Private same-UID Binder channel]
    Binder --> Worker[Separate workspace worker process]
    Worker --> Guest[native-guest: pinned Core compatibility adapter]
    Guest --> Core[QV.AC Core workspace member]
    Core --> Desktop[Approved desktop workspace and agent]
    Scan[workspace-qr-android: in-memory camera decoder] --> UI
```

- `workspace-qr-android` only decodes camera luminance and returns an opaque
  one-use result handle. The invitation itself stays in memory, outside Android's
  saved activity state. The scanner is not exported and does not open URLs.
- `runtime-peer` owns one bounded Binder request per exchange. Its service is
  non-exported, checks the sender's UID and uses a separate private process.
  Cancellation invalidates the phone operation; it does not assert that an
  already submitted desktop job has stopped.
- `native-guest` owns Core construction, workspace and device invitation validation and the
  isolated JS worklet protocol. `workspace-agent` owns all vendor request and
  policy operations, including exact workspace/agent/provider identities.
  The guest imports the supported operations from `workspace-agent/src/mobile-api.mjs`.
  The injected `core-api.mjs` adapter translates raw Core records to normalized
  records consumed by conversation/delegation code. Security fingerprints are
  calculated from the complete raw record before projection. The mobile host
  passes the same API instance throughout a session; business code does not
  acquire a hidden second vendor client.
- Workspace enrollment accepts member invitations for one shared workspace.
  The separate device flow validates a delegated device QR against the saved
  desktop owner's member key. It requires a fresh project grant, stores the
  account replica separately, and checks Core's runner before a chat write. More than one eligible shared agent requires
  desktop configuration, not a guessed selection by display name.
- After approval, QBoard stores the exact chat reference for the selected workspace,
  agent and provider. Follow-ups reuse it. **New chat** requests a separate conversation.
  Cancelling before submission keeps the previous chat selected. A clarification stays bound to its pending
  request and uses the original phone time and timezone.
- `AskConfiguredAgent` consumes a clarification once and independently revokes
  its callbacks on close. A late open is released without sending; late answers
  and completed question cleanup cannot revive a closed action. Exchange cleanup
  is idempotent. A canceled asynchronous chat creation cannot replace the pointer
  belonging to a newer operation.

## Storage and network

The Core replica lives under the application's `noBackupFilesDir` in
`qvac-native-guest`. It may contain replicated dedicated-workspace history;
this is disclosed before enrollment. There is no local HTTP listener. The Core
guest disables model downloads and model hosting. UDP/P2P connectivity is owned
by Core, not a service provider URL typed by the user. A successful connection
does not prove a desktop model is loaded or that a model's answer is correct.

When accepting a reply, QBoard checks the agent, model and executing device on
the model-request records for that run. Each final text chunk must belong to a
completed round on the approved device. A chat agent switch observed after the
request boundary invalidates the reply. The stock Desktop controls execution
after submission. These checks cannot attest to the model weights or undo tools
that have already run.

Disconnect revokes the local approval. In member mode it also asks Core to leave.
After the worklet closes, Android erases both the original member store and the
optional linked-device store without following symlinks. An interrupted erase
resumes before the next worker opens either store. A check on an unpaired phone
asks for an invitation without creating a Core identity. Android can terminate the process; admission remains
durable and is rechecked on the next user action. No always-running background
worker is introduced.

## Vendor pin and compatibility patch

The [vendor pin](../gradle/native-guest.json) records the exact Core and SDK versions,
reviewed source hashes, Android ABI and patch ID. The npm lock pins dependency integrity.
`native-guest/prepare.mjs` patches a disposable build copy, not `node_modules`.
Patch `delegation-only-mobile-guest-v2` adds an explicit `mobile-guest` export
and an opt-out for Core's blob HTTP listener. It also imports Core's context
overflow constant through the existing public `@qvac/harness/errors` export
instead of the full local-inference harness barrel. Two reviewed phone image
processor modules become explicit `PHONE_MEDIA_NOT_SUPPORTED` capabilities:
image normalization and preview encoding fail if called. They never return
unchanged bytes as a claimed conversion or silently pretend to decode media.
These phone capabilities are not desktop agent tools and do not change the
desktop's independent inference or tool implementation.

Every modified vendor file has a pinned source hash. The source hash, expected
package identity and exact patch shape must match.
An upstream mobile export requires qualification before this patch is retired.

The runtime's generated native libraries are compared with the verified SDK
AAR. Existing libraries are reused only when ELF load segments match. A
duplicate SONAME or a different shared library with the same filename fails the
build. A delegation-only worker that unexpectedly links a media or inference
engine also fails preparation. This removes the phone media dependency graph
before linking; it is not a packaging exclusion of required shared libraries.
The APK's independent no-FFmpeg license gate stays enabled. No model weights
are committed or bundled by this adapter.

The Kotlin contracts and JavaScript vendor API are replaceable boundaries. The
current native Bare host still shares exact libraries with the pinned SDK; this
binary coupling is explicit and guarded by collision/ABI checks. Replacing that
host requires separate native qualification. Moving files into another Gradle
module would not remove this requirement or settle upstream license/source gates.

Guest preparation also reads the actual `bare-bundle` file inventory. It records
only included npm packages, their distinct nested lock paths, versions and
original tarball integrity, plus linked native addons. It retains each
available LICENSE, COPYING and NOTICE document in `licenses/qvac-guest-NOTICES.txt`.
Core's original LICENSE and NOTICE remain byte-for-byte separate, with hashes
in the vendor pin; `qvac-core-MODIFICATIONS.txt` identifies the compatibility
changes. Every changed generated vendor module carries a QBoard modification
comment. These are additional guest assets, not replacements for SDK notices.

The corresponding `licenses/qvac-guest-inventory.json` is deliberately not a
legal clearance or a source-build attestation. Six exact package releases did
not contain license/notice text in their npm tarballs. All their published files
now have verified public source mappings, including an alternate matching tag
for `noise-curve-ed`. The inventory separates source verification, declared
license, actual upstream notices, canonical license text, derived-data
attribution and review disposition. One canonical Apache license is shared by
three declarations; the exact MIT notice for the generated MIME data is retained
separately. Three missing copyright-text reviews remain pending. The evidence
lives in `native-guest/licenses/provenance.json`; no author or year is guessed.
The independent APK checker binds this evidence to the actual bundle closure.
Native wrappers' license files also do not establish the complete provenance of
all code statically linked inside a native binary.

## Publication qualification

This source compatibility adapter is **not an officially supported upstream
mobile guest API**. The npm package labels Core Apache-2.0 and supplies its
license and notice, but the advertised source repository
`https://github.com/tetherto/qvac-core` returned HTTP 404 without authentication
during the 2026-11-19 audit. The installed package exposes generated `dist-lib`
JavaScript; a complete preferred-source build, including native dependencies,
has not been established. Check the packaged notices and native inventory of the final APK with [the release checker](../tools/check-release.py).

The [RC1 dependency provenance audit](PACKAGE-PROVENANCE.md) identifies which SDK, Core and networking artifacts were traced to their publisher or reproduced from source.

### Authority at submission

The phone rechecks the approved agent, model, tools and audience against its local replica before sending. The stock Desktop write accepts the project, agent, chat and message. It carries no condition on the reviewed policy revision or membership. Changes can replicate between the check and execution. Desktop enforces its current execution policy and tool approvals. Restrict membership and tools on projects used for sensitive requests.

### What the phone can authorize

The final phone check is a preflight. It compares the approved policy, membership,
provider, destination chat and exact outgoing text before requesting a write.
The stock Core write has no atomic condition for the reviewed policy revision.
A change during replication can reach Desktop between these operations. An
authoritative guarantee would require Desktop to validate a revocable grant for
this request, audience, provider and policy revision at acceptance and before
tool execution. QBoard treats an uncertain write as potentially submitted.

Both workers run under the keyboard's Android UID. For a public build the
publisher must decide whether to entrust those exact vendor bytes with that
authority. Record the decision with the APK and worker digests, the pinned Core
archive and modifications, the outstanding source-provenance limits and the
stock Desktop version exercised. The source audit supplies inputs to that decision.
