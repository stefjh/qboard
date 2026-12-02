# QBoard privacy

Effective date: 2026-11-30. This policy describes the publication source. The
release audit records which capabilities a particular APK actually includes.

## Local keyboard use

QBoard records microphone audio only after you start voice input. Speech
recognition, correction and translation use models on your phone. QBoard inserts
the result into the field you opened; it does not press Send or submit the field.
Your messaging app decides what happens when you send that text.

Audio is held temporarily for the current operation. QBoard removes its temporary
recordings when the operation ends and cleans interrupted recordings on a later
start. It does not create a transcript history for ordinary local dictation.
An operating-system or storage failure can interrupt cleanup.

A transcription failure that cannot be retried releases the private recording during cleanup. After a temporary failure the keyboard waits up to two minutes for a retry. Starting the app after an interruption triggers cleanup of leftover recordings in the main process. The IME applies Android secure-window protection while displaying the keyboard, including transcript review.

QBoard stores the models you install, your settings, language choices and saved
prompts in its Android app storage. It uses the active editor connection for
insertion. Explicit selected-text processing reads only the selected text needed
for that operation. A voice request does not need or automatically read the
conversation, recipient, contacts, calendar or other app's messages.

## Model acquisition

Models are downloaded only after you choose to download them, or imported through
Android's file picker. Download destinations include the QVAC model registry and
Hugging Face. These services receive connection information such as your IP
address and the requested model file. The downloader checks the catalog's file
size and SHA-256 before accepting a model. Model providers publish their own
privacy policies and model licenses.

Downloading a model is not permission to send your recordings or text to that
provider. The downloaded model runs locally. Where your operating system offers
per-app network controls, you can disable network access after downloads when
you do not use the desktop agent.

## Optional QV.AC Desktop agent

The networking worker runs in a separate process under the keyboard’s Android UID. Android grants it access to the same private files as the keyboard, including temporary recordings. The review controls govern requests through QBoard. A compromised dependency running in that process would share those permissions.

Desktop use is separate and opt-in. Connect only a workspace and agent you intend
to use. A workspace member invitation grants access to that workspace; it is not
a local-only or zero-retention transport. Treat the invitation as a secret.

Linking QBoard through Desktop Settings → Devices also makes this phone a device
of your account. Account data, including private chats, can sync to the phone.
QBoard sends keyboard requests only to the approved project and Desktop agent.
Disconnect in QBoard to erase local pairing. Revoke QBoard separately in Desktop
Settings → Devices to remove its account access.

Joining, checking and using a workspace requires network participation. Peers and
the network's bootstrap or relay infrastructure may observe connection metadata,
including IP addresses and connection timing. Encryption does not make that
participation anonymous or prevent an approved workspace participant from
retaining information it receives.

Before an agent request leaves the keyboard, review the transcript and its destination.
“Show complete Desktop message” includes the instructions, writing preferences and
phone time. Before insertion, review the text and receiving app. You can pause
repeat reviews for one hour and resume them from the keyboard. During the pause,
QBoard still asks before using a new destination, sending a Desktop clarification
choice, or inserting a Desktop reply. It also asks when the preview displays an
escaped control character such as a text-direction override.

An explicit voice agent request sends its locally transcribed instruction to the
approved workspace agent, together with the captured phone time and timezone,
configured writing guidance and any clarification choice you confirm. The time
context grounds relative dates such as “tomorrow”; it is not a location lookup.
The request does not send microphone audio or silently attach
editor text. Include the recipient's name and any private context you want the
agent to use in your spoken instruction. QBoard cannot infer who is receiving a
message from an arbitrary Android text field.

The QV.AC workspace can retain and replicate requests, answers, tool activity and
chat history on participating devices, including the phone's workspace replica.
The agent may use the desktop's configured knowledge, skills and tools. Those
tools may send information to other services. Review the desktop configuration
and its approvals before connecting. QBoard does not approve desktop tools for
you. A requested draft is still model output; verify facts, names and times.

Stopping, disconnecting or timing out does not guarantee a remote request stopped
running, and does not erase workspace history already retained elsewhere.
Late answers cannot authorize insertion into another editor. Remove workspace
membership and stored history in QV.AC when needed. Clearing QBoard app storage
removes the phone's app data and models; it does not erase other members' copies.

## Permissions and disclosure

- Microphone: capture an operation you start.
- Internet: download models and use an explicitly approved desktop connection.
- Camera, if the desktop scanner is included: scan a workspace invitation on
  demand. QR images are not uploaded by QBoard.
- Android input-method binding: insert text into the active field.

QBoard has no advertising, analytics or automatic crash-reporting service.
Diagnostic codes and counts exclude your audio, message bodies, invitations,
workspace keys and credentials. Do not include private contents in public issue
reports. Android itself, your keyboard host app and the operating system have
their own data handling policies.

## Source and contact

Source and issue tracker: https://github.com/stefjh/qboard-pub
Publication does not occur until that repository and the release source are
publicly accessible. Please use the issue tracker for privacy questions without
posting recordings, invitations or personal messages.
