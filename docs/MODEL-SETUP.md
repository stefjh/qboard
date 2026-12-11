# Models in QBoard

**First use.** Enable QBoard and allow the microphone. Choose the language
you normally speak. Setup recommends a compatible
transcription model and shows its catalog name on the button. If your previous speech setting was Auto, choose a language once to resume
recording. You can change it in **Voice & languages**.
Tap **Download**, confirm, and keep the screen open through verification. Once
the model is ready, use **Return to keyboard** if you opened the page from the
keyboard. No separate selection is needed for the model QBoard already uses
for those settings.

If checking the files fails, tap **Check files again** on the same page. A failed
check does not mean the model is missing and does not confirm an installation.
**Return to keyboard** appears only when the displayed model is verified,
configured for that category and compatible with the current speech language.

On a fresh install, QBoard recommends **TranscribePsy2 0.6B Q4** (25 European
languages, about 411 MiB). To start with a smaller download, choose **Voice &
languages → Model preference → Smaller compatible download**. The full list
of speech models is under **Models & storage → Transcription model**. Existing saved
preferences and installed model files remain in place when upgrading.

After transcription, setup asks about **translation**, then **Draft and AI
commands**. Each Yes opens the corresponding model page. Download or import
the files, select the model if you changed it, then tap **Continue setup**.
**Skip for now** advances without a download. Returning before you finish
leaves the question open. Models remain available in **Models & storage**.

To translate with just the translation pack, choose the input language under
**From**, choose the output language under **To**, and leave **Correction** off.
This also works for selected text. **From → Auto** uses the local text model
to identify the original language.
Draft, correction and inline AI commands use that same text model. The
separate **Draft with QV.AC** desktop action has its own workspace setup.

Once QBoard is selected, **Try dictation** opens a practice field. On the
keyboard, a red requirement or error message explains what to fix for the
control you use. Dictation can still write your words if text processing is
unavailable. Correction and inline AI commands still need the selected on-device
text model; QBoard does not substitute a desktop or hosted provider.

**Switch models.** Open **Settings → Models & storage** and pick the model
category. The page shows the model configured for that category separately
from the model you are browsing. Choose a model, then **Download** or
**Import matching file**. Import checks the contents against the exact catalog
entry; renaming a different model will not make it match. After verification,
tap **Use this model** to switch. Downloading and importing do not change the
current choice. For speech, **Keep as my choice** pins the model already
recommended by your current settings. The translation pack is used
automatically by Translate once installed.

**On-device text.** Qwen3.5 0.8B Q4 (533 MB) remains the default. To try
Qwen3.5 2B Q4 (1.28 GB), open **Models & storage → On-device text model**,
download it, then tap **Use this model**. The selected model handles local
Correction, custom prompt actions and text-based source language detection.
The larger model uses more storage; its correction quality and latency
have not yet been compared on the phone.

**Translation.** Install **TranslatePsy EuroNano Base-Memory** under **Models
& storage → Translation model**, or use the named model button when
Translate reports it missing. The complete pack is about 65 MB. It translates
on the phone and routes non-English pairs through English. Its language list is
separate from the speech model's language list.

To change the saved default, open **Voice & languages → Transcription language**,
choose a language, and tap **Save voice settings**. An installed model may be incompatible with the selected
language. The local text model always handles the ordinary text actions. Desktop-agent
models are managed separately in QV.AC Desktop. The model page shows the
model’s own license and pinned source before an explicit download.

If a transfer fails, review the message on the model page. Allow QBoard Network
access for downloads, check available storage, or use **Import matching file**.
Leaving Settings or cancelling stops the foreground transfer; reopen the model
page to check its files before retrying. An installed model remains separate
from a loaded model: **Unload models** frees the runtime without deleting the
verified files.

For translation stages whose source is English, each sentence must fit in 120 UTF-8 bytes, including spaces and punctuation. This limit also applies to the intermediate English sentence when translating between two other languages. If the keyboard reports this limit, try shorter sentences.
