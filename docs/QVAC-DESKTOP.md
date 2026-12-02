# Ask QV.AC Desktop from QBoard

QBoard uses a dedicated workspace and an existing shared agent. For the mobile
adapter and build requirements, see the [runtime guide](WORKSPACE-RUNTIME.md).

## Pair QBoard with Desktop

Use the following steps with stock QV.AC Desktop 0.22.0. Keep Desktop open throughout. On the phone, tap **QBoard Settings → Connect QV.AC Desktop → Show pairing steps** to reopen the guide at any time.

1. **Desktop — choose a workspace and project.** In **Settings → Workspaces**, open a dedicated workspace for QBoard. Its history can sync to the phone. In the **Chats** sidebar, expand **Projects** and choose the project for keyboard requests. To create one, click **+** beside **Projects**, enter a name and click **Create project**.
2. **Desktop — share the agent.** In **Settings → Agents**, select an agent hosted on this computer and choose a downloaded model. Under **Sharing**, share exactly one agent with the dedicated workspace. Review its tools and turn off **Exec** and **Mcp Call**.
3. **Desktop and phone — join the workspace.** In Desktop **Settings → Workspaces**, open the dedicated workspace’s menu and choose **Invite a member…**. On the phone, open **Connect QV.AC Desktop**, tap **Scan workspace QR**, review the history notice and scan. Continue when **QBoard Android** appears in Desktop **Settings → Members** for this workspace.
4. **Desktop — grant project access.** Return to **Chats → Projects**. Hover over the intended project folder in the sidebar, click **⋯ → Edit → People**, then **Add people**. Select the current **QBoard Android** member and click **Add 1**. In **People**, verify that both the phone and the account that owns the agent are listed. If both are already there, continue. If you see **Invite a member…**, you’re in workspace settings. Return to the project folder in **Chats** for **Add people**.
5. **Phone — save the project approval.** Scan the QR from your own Desktop. Review the project, agent, model, Desktop public key and additional member count. Compare the project audience with **People**, then tick the consent box and tap **Save agent approval**. If the earlier check timed out, tap **Check saved workspace** to pick up the grant from step 4.
6. **Desktop and phone — enable Desktop execution.** Open Desktop **Settings → Devices → Add a device**. On the phone, tap **Pair as my account device** and review the account access notice. A linked device can sync account data, including private chats. If you accept, tap **Scan device QR** and scan this second code. Review and save the agent approval again. QBoard confirms **Account device linked and agent approval saved**. To revoke account access later, remove the device in Desktop **Settings → Devices**.
7. **Phone — try the first question.** With an on-device speech model installed, focus a text field and tap **Ask QV.AC**. Say “What is two plus two?” and tap **Stop & Ask**. On Desktop, expand the shared project under **Chats** and open **QBoard keyboard** to watch the turn. Keep the phone field open for the answer. Later questions reuse that chat until you choose **New chat**.

Camera permission is needed for scanning. Each spoken question is transcribed on the phone. For a draft, state the recipient and context you want the agent to use. If a detail is missing, choose an answer and tap **Send choice**. Review the inserted draft before sending it.

## Desktop 0.22.0 compatibility

The workspace invitation gives the phone membership. Project access makes the keyboard chat visible under the approved project. Stock Desktop dispatches these requests to an account device, so the second pairing step links the phone to the account that owns the desktop agent. Desktop handles its own tool approvals.

QBoard accepts a reply for the submitted request, chat, agent and approved computer. It keeps follow-ups in that project chat until you select **New chat**. Use **Check saved workspace** to review changes to the agent or model.

## A request keeps waiting

In Desktop 0.22.0, expand the shared project under **Chats → Projects**. Select
**Show all** if the list is truncated. The first question creates a row titled
**QBoard keyboard** when the request reaches Desktop. Clicking the row opens it.
After **Stop & Ask**, the keyboard shows the progress of that request.

- **Preparing** includes waiting for the approved project to become writable on the
  phone. Workspace membership and a visible project grant can both precede this.
- **Sending to the chat** means QBoard has started the Core submission. A timeout
  at this point leaves its outcome uncertain.
- **Request queued** means Core has recorded this request on the phone. Keep the original field and
  the paired desktop workspace open. QBoard tries the approved desktop’s device key and
  watches for a connection while workspace sync continues. **Desktop connected** confirms a direct connection. The chat or reply can also arrive by indirect sync.
- **The approved desktop agent is responding** means the phone has received activity
  from that agent for this request. A tool approval prompt must be handled in the desktop chat.

Leave the original field open for the answer. After **Stop & Ask**, the visible keyboard
asks Android to keep the display awake during transcription and the desktop wait. Locking the
phone or leaving the field ends the local wait. A queued request may still reach Desktop after
cancellation. Check the workspace before repeating it.

## What failure means

- **No workspace QR accepted:** use the member invitation from the dedicated
  workspace’s **Invite a member…** menu in **Settings → Workspaces**.
- **Admission was not confirmed:** approve any pending membership on the
  desktop. If the phone is already a member, use **Check saved workspace**.
- **The shared project has not synced and the desktop connection is unconfirmed.**
  From **Chats**, hover over the project folder and choose **⋯ → Edit → People**.
  **Add people** assigns project access to a current workspace member. After a
  completed disconnect and a fresh member join, the phone has a new identity.
  Use **Check saved workspace** to retry with the current identity.
  If both current members already have access, open **Invite**
  for that same workspace on Desktop and tap **Scan workspace QR** on QBoard.
  Scanning again refreshes the network addresses for the saved membership.
  QBoard can reuse those addresses for up to seven days when reopening the workspace.
- **The shared agent has not appeared / share exactly one agent:** check the
  exact dedicated workspace’s sharing settings and the agent’s downloaded model.
- **Policy needs review:** turn off **Exec** and **Mcp Call** on that shared
  agent, allow synchronization, then use **Check saved workspace**.
- **Could not reach the workspace / check timed out:** keep QV.AC Desktop open
  with the workspace online, check connectivity and allow QBoard Network access
  in Android app settings, then check the saved workspace again. This permission
  is separate from camera scanning and local microphone permission.

Cancelling a check stops waiting and clears its proposed approval; a late result
cannot offer that cancelled proposal for consent. Admission may already have
completed, so check desktop membership before scanning another invitation.

The phone cannot prove an external research result is true. When the agent lacks
calendar access or necessary evidence, it should ask rather than invent meeting
availability. When Desktop returns a bare word or repeats a single choice, QBoard previews it. Tap **Insert text** to use it in the original field. Mixed reply blocks and reasoning markup are rejected.
A timeout/cancellation after submission does not prove remote work stopped. A
late result never enters a new editor; retrying sends another request.

**Ask QV.AC** continues the last QBoard chat in the approved project, including after reopening the keyboard.
Tap **New chat**, speak, then tap **Stop & Ask** to start a separate Desktop conversation.
Check the transcript, project and chat on the keyboard, then tap **Send to Desktop**.
**Show complete Desktop message** displays the exact prompt, including the phone time and writing preferences.
When the answer returns, **Insert text** confirms the receiving app. **Skip text review for 1 hour** applies to later user-initiated text for confirmed destinations. New recipients and Desktop answers still prompt. **Resume text review now** ends the pause.
Cancelling before submission keeps the previous chat selected. Clarification choices stay in their original chat.
Changing the agent, provider, model or policy requires checking and saving a new
approval. Revoking approval prevents new submissions. **Disconnect workspace** erases both phone replicas, including a damaged pairing. An interrupted erase resumes before the next worker can open either identity. For a member-only pairing, the app also attempts to leave the workspace. The confirmation distinguishes a successful member leave from local erasure alone. For an account device, check **Settings → Devices** on Desktop to revoke it. Desktop history and already submitted work have their own lifetimes.
If the phone reports that local removal is unconfirmed, tap **Disconnect workspace** again. If QBoard loses confirmation after submission, the keyboard keeps a reminder across subsequent operations and restarts. Check the original chat on Desktop before retrying. Tapping the reminder acknowledges it locally. Desktop failure or cancellation closes the turn without delivering text.

**Message preferences** edits writing style and per-request wait time. The draft
is retained across rotation and uses the same Save/Discard/Keep editing navigation
as voice and action settings. These preferences do not grant tools, select a
recipient, change the output protocol or authorize sending.

After an interrupted account link, scan a fresh device invitation from the same Desktop using **Pair as my account device**. Sending stays disabled until you save the reviewed result. To start over with the existing project membership, choose **Remove incomplete device link** and confirm. This erases the phone’s local account replica. Check Desktop **Settings → Devices** separately for any registered device.
