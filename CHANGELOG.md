# Changelog

Internal document revision: rev.79. Last edited: 2027-01-02T13:16:52+00:00

## Unreleased
- The app has its own pages for waiting and for no connection. A light runs down the line of the app while something loads. Without a connection a new chat says what is wrong and what still works, written words wait in their box, and a lost answer shows what was done before it. A server that does not answer is told apart from a missing connection.
- One choice covers all tools of a plugin: ask every time, or allow up to low, medium, high or critical risk. Critical needs a second yes. Single tools can still be set, and Never always stays.
- Every plugin account shows up in every project and is off there until it is turned on. Projects keep what was turned on for them by hand. What was on only because it was on everywhere is off in projects now; chats without a project stay as they were.
- 160 more project icons, 1,654 in all, with new groups for computers, phones, notes, git and code, biology and anatomy.
- Chat and activity are one view. Under the name GoreeCloud AI every real step stands on a slim line while it happens: project files that were read, tools, a picture, a question to the person. Afterwards the steps fold into one line with their number and the time. What went wrong stays in view. A simple answer has no empty line.
- Any number of tools can be on. With more than fit into a message, the model looks for the ones it needs, so "Too many tools are on" is gone. It is also told by name which services are connected.
- Fixed: an account that was given to a project was ignored there when the project had chosen its tools before. Servers that were saved inside a project could not be used by any chat; they are in Plugins now, and on in that project.
- Fixed: switches and permissions in Plugins waited for servers that did not answer, sometimes for minutes, and seemed frozen.
- Fixed: Remote Desktop Commander was asked at an address that does not exist. An account connected before has to sign in once more.
- Fixed: Cloudflare Pages asked only for the right to see who somebody is. It asks for websites and their addresses now.
- A chat says when a service that is on cannot be used, and why. Something that has to wait says so instead of doing nothing.
- Fixed: on pages about an account, a project's memory, prompts, tools and services, the clock became unreadable and Back was gone once the page was scrolled. The strip that holds them stays now.
- What projects remember, and their memory rules, are kept on the person's GoreeCloud AI server too. The server names the kinds it keeps, and the app sends memory only to one that keeps it.
- Fixed: when a project was deleted on another device, this phone kept what the project had remembered. It goes too now.
- The encrypted backup of the connected Android app also holds what projects remember, their memory rules and scheduled tasks. Restored tasks are off until the person turns them on. Older backups still open.
- Fixed: the name of an account is no longer cut in the middle of a word in the sidebar of the connected Android app.
- A scheduled task can use tools: the accounts that are chosen for it, and of those only tools that are always allowed.
- A person can allow providers that collect data: never, only with free models, or with every model. It starts at never and needs a full-page warning and a check mark. Private chats never use such providers. A line above the message box and the foot of each reply say so while it is on. It replaces the switch "Free models that keep data", which does not carry over.
- Fixed: with that switch on, a private chat in the Free Router could reach a provider that keeps data. It cannot any more.
- Fixed: the app could close at its first page when a scheduled task was being looked at in the same moment.
- The page of a project is a list of what belongs to it: instructions, files, tools, prompts, memory and cache. Each project remembers for itself, decides how far back the model reads, and keeps answers of tools that only look things up for a short time. A reply that used a tool teaches nothing.
- Links in replies and in own messages of the connected Android app are rows with a picture, a title and the site, and open in the browser. Only links that the person wrote or a tool gave are loaded beforehand. This can be turned off in Settings.
- Answers that used a tool can show how full something is as bars, and offer one or two next questions that a tap asks. What tools did is one quiet line that opens; anything that went wrong stays in view.
- Real Excel, Word, PowerPoint and PDF files in replies of the connected Android app, made on the phone, with Open and Share. Totals in Excel files are formulas. A new kind of message, "Documents and files", lets the router pick a fitting model, and artifacts list the files.
- Let the connected Android app look things up through GoreeCloud Mesh, for an account that lives on a GoreeCloud AI server. The entrance is on that server, takes a sign-in of its own, and cannot change anything.
- Connect services in Plugins of the connected Android app: Remote Desktop Commander, Gmail, GitHub and Cloudflare Pages, with several accounts of each. The person signs in in the browser, chooses where an account may be used, and every project can choose its own tools. Not tried with the real services yet.
- Choose several chats at once to move, archive or delete them. The archive keeps chats out of the way, and search still finds them.
- Let the model see eight times as much of a long chat in the connected Android app: about 65,000 tokens, or 98,000 for code and pages. Saved chats can be four times as long. Start the prompt library with two examples instead of eleven; examples of earlier versions that nobody changed go away.
- Add the part that writes Word, Excel and PowerPoint files on the phone, with every sum worked out. It is not on a screen yet.
- Give the connected Android app the sidebar of GoreeCloud UI, as separate pieces of frosted glass that float over a blurred page: the places, what is in the chosen one, and the router below. Every place, list and button stays where it was. New are a close button and a little more of the page in view. Back, a tap beside it, a swipe and the menu button work as before.
- Let the person choose how much GoreeCloud Context may send for one question: 4, 8, 16 or 24 KB. Rules that always go along and are longer than 4 KB made every question fail before. The policy and the model can allow less, and GoreeCloud AI says so.
- Work with long documents of rules that GoreeCloud Context sends in sections; before, such an answer was thrown away as unexpected. When rules that match are left out, GoreeCloud AI says so before the person decides and again beside the answer. Two reasons why Context gives nothing, about files from GoreeCloud Drive, have plain words.
- Let the server say how much a single local model can keep in view, whatever name it was given. Found with the first real model: llama.cpp calls it by its file name.
- Keep an account on the person's own GoreeCloud AI server from the connected Android app: chats, projects, files, documents, prompts, tasks, tool servers and settings. The app works on without a connection and sends the rest later. Two phones can write in the same chat without losing a message. Keys, permissions of tools and private chats never leave the phone, and tasks arrive turned off so that nobody pays twice. An account that was only on the phone can move to the server and is compared there afterwards.
- Let the GoreeCloud AI server keep accounts without an AI model, and run it in a locked-down container behind a web server. See `deploy/README.md`.
- Take an empty test screen out of the connected Android app. A library had brought it along, and any other app could open it. It showed nothing and held nothing. The package check now refuses every open door that is not on its list.
- Sign in to a GoreeCloud AI server from the connected Android app, with GoreeCloud Identity in the phone's browser. The app never sees the password. The page has a drawing and movements of its own, says plainly what is wrong when something is, and locks an account when its person signs out.
- Call the connected Android app with "Hey GoreeCloud" and ask. The answer is shown and read aloud. It is off until turned on, and listens while the phone charges, always, or only while the app is open. The call is recognized on the phone, and nothing before it is kept or sent. On the locked screen only general questions are answered, or none. In development: not tested yet with real voices in a real room.
- Let the connected Android app keep several accounts and change between them. Each has its own chats, projects, files, tasks, tools, settings, spending and AI connections, in places and under keys of its own. An answer goes on after changing. What was on the phone before is the first account and has not moved.
- Let an app ask the GoreeCloud AI server where people sign in, before anybody is signed in. The server says only which GoreeCloud Identity it believes.
- Let people sign in to the GoreeCloud AI server with GoreeCloud Identity. The server checks the sign-in completely and asks Identity again for every request, so signing out works at once. It proves who it is with a key of its own. Tested with a stand-in for Identity, not yet with the real one.
- Offer 1,494 project icons in 32 categories in the connected Android app instead of 475 in 14, on a page of their own with a row of categories and a search that knows what people mean. Icons that suit the project's name are offered first. Every icon chosen earlier stays as it is.
- Teach the GoreeCloud AI server to keep accounts: chats, projects, prompts, files, agents, tasks, tools and settings for each person, locked with a key of their own. Two devices cannot overwrite each other, a file counts only when it arrived completely, and a copy for backups can be made while the server runs. The sign-in through GoreeCloud Identity is not built yet, so the server does not offer accounts to apps yet. See `docs/SERVER-ACCOUNTS.md`.
- Add reporting a problem to the connected Android app, under Help in Settings: three questions, an optional picture and optional technical details. The app sends nothing by itself. The person reads the whole report first and then sends it with another app or posts it on GitHub, which is public. What looks like a key, an e-mail address or a network address is left out. The report stays on the phone until it is deleted. Help also shows the version, the source code and a private way to report a security problem.
- Let the connected Android app choose between the person's own server and OpenRouter for each message. This starts only when the person chooses it, because chats can then go to OpenRouter and cost money. The server answers when it is good enough; what it cannot read, is too hard for it or takes too long goes to OpenRouter. If one does not answer, the other takes over once. A private chat is never passed from the server to OpenRouter without asking. The line under an answer says who gave it and why.
- Add a guided first setup, three tips that point at the real buttons, a Help page that starts both again, and three home screen widgets to the connected Android app: Ask, Latest answer and Today. A new widget shows nothing from a chat until the person allows it.
- Say in the connected Android app when the person's own server is still loading its model, instead of calling it busy, and when that server runs low on memory. The notice in the message box leads to the number in Settings and goes away with the next message.
- Say that a model is still loading. A question to the GoreeCloud AI server while llama.cpp was loading its model used to look like a failed answer. The server now says that it is loading and when to try again.
- Make the dashboard of the connected Android app more useful. The top is smaller, spending and answers fit on one line, and there are new places to make a website, picture, document, spoken conversation or scheduled task. Answers from scheduled tasks stay there until they are read, and a missing backup is suggested. Recent chats show how their last answer began.
- Let people connect their own AI in the connected Android app: their own GoreeCloud AI server or an OpenRouter key, in the AI section that all GoreeCloud apps share. The app never switches between them by itself. A server answers with words, costs nothing and offers its models to choose from. A key saved by an earlier version moves over by itself. The app also works with AI off, and its screenshot choices now come from GoreeCloud UI.
- Show how full a chat is in the connected Android app: a small ring beside Send, a warning when the chat is almost full, and a line in the chat where the model's view begins once older messages are left out. Tapping the ring shows what fills the chat and starts a new one. Older messages were left out before too, without saying so.
- Let messages in the connected Android app carry sounds, videos and the pages of a PDF, made smaller on the phone and without where or when they were recorded. Speak a message instead of typing it, have answers read aloud, and talk back and forth. Words are made on the phone or not at all, only voices on the phone are used, and the microphone is open only while the screen shows it. Adds the microphone permission and AndroidX Media3.
- Let apps see how full a conversation is. The server says how much each model can keep in view, how much an answer used, and when a conversation is longer than the model can read, which used to look like a failed answer. It also says when the computer runs low on memory.
- Add Router Modes to the connected Android app: Smart, Code, Free and Image Router with one OpenRouter key, picked for each message or by hand. Let people add to an answer while it is being written. Pin up to ten projects. Offer 475 icons, 30 colors and any mixed color. Let people decide about screenshots; pages for keys start blocked.
- Fix local models that think first: a model program that sends the thinking separately, as llama.cpp does by default, no longer ends the answer with an error. The thinking is left out of the answer.
- Add a server that a person can host for their own apps. Each app gets its own access token, which can end by itself and can be removed at once, even while an answer is being read. Apps can test the connection, see the models and ask questions, whole or streamed. Other devices need an encrypted connection. Questions, answers and tokens are never logged or kept, and nothing is sent anywhere except to the model on the same computer. Tested with a stand-in model only.
- Let local models answer as long as they need: no limit on words, silence or time, because they cost nothing. Stop now ends a silent request at once. Limits on length, time and cost stay for paid models.
- Give every reply through the Smart Router up to 12,000 tokens instead of 4,096, so that long answers are not cut off. One reply can cost up to 18 cents at the price limit instead of 6.
- Add Scheduled to the connected Android app: questions asked at a set time, once or repeating, answered into a saved chat. They follow the daily limit and the same privacy and price limits, use no tools, and run each time at most once. Adds the Android permissions to start again after a restart and to see whether there is a connection.
- Let chats in the connected Android app use tools from MCP servers, with a lasting choice for every tool (ask every time, always allow, never allow) and allow once when one asks. Each use is kept with its reply. Add documents that are written, changed with a model and kept encrypted on the phone. Make pictures in a chat through OpenRouter, only with providers that keep no data.
- Redesign the connected Android app in evergreen with frosted glass: a new sidebar with panels for chats, projects, artifacts, files and images, a new message box and a new Home. Messages can carry photos and files, which are read and made smaller on the phone and kept encrypted with their chat. Replies can include interactive answers drawn by InteractiveUI.
- Give interactive answers room to finish. A third of them were cut off in the first live trial, because many models think before they write.
- Let replies in the connected Android app contain small working tools, such as a calculator, drawn by InteractiveUI. Off by default, because the instructions for the model add to the cost of every message.
- Stop the Smart Router from treating everyday words such as "private school" or "return policy" as code, which would have used a stronger and dearer model than needed.
- Add a sidebar, a Home dashboard, private chats, a prompt library and a Smart Router to the connected Android app. The router sorts each message on the phone, picks a low-cost, balanced or strong level on OpenRouter, switches when a model is not available and learns from results without keeping any words.
- Back up and restore whole projects in the connected Android app: color, icon, instructions, drafts, files, pins and which chats belong to them. Give each project a lasting ID.
- Redesign the connected Android app around a home page and projects with their own color, icon, files and instructions; add project files, pinned chats, moving chats and project deletion.
- Say in plain words when an answer from GoreeCloud Context was changed on the way or when Context is busy, in the Context window and in `chat --context`. Before, the window showed a note that Context writes for an AI.
- Rebuild the Context window with Qt Quick after the approved drawings: each part of a file as a page with its lines, the exact text beside it, light and dark, and settings. It has to be built once; see `docs/CONTEXT.md`.
- Give GoreeCloud Context the question, so a Context chat gets the matching parts of files instead of whole files, and say when nothing matches.
- Show the official GoreeCloud AI icon in the Context window and the project conversation browser.
- Add `context-window`: a desktop window to connect to GoreeCloud Context, use the switch, see everything before it is sent, and read the record.
- Let a connected Android chat follow a project's instructions, shown word for word before use, and list each project's chats.
- Add `chat --context`: approved files from GoreeCloud Context for the local model, with an off switch, permission for each question and a record without content. Unsaved personal chats only.
- Let a Context chat wait up to 300 seconds for a silent local model. Other chats keep the 30-second limit.
- Let a connected Android reply finish after leaving the app, with private notifications; redesign Projects and tools and let drafts fill the chat composer.
- Add passphrase-encrypted chat backup, verified restore that never overwrites newer text, and single-chat text export to the connected Android build.
- Redesign the connected Android chat with a menu, formatted replies, run details and ask again; allow screenshots; open straight into the chat.
- Add a development library that uses a local MCP server over standard streams, protocol 2026-07-28 only, with no application wiring.
- Retain bounded metadata-only recovery records for explicitly approved saves across database reopen, without automatic retry.
- Add optional atomic save receipts and an additive conversation schema v1-to-v2 migration; qualify recovery with disposable SQLite fixtures.
- Move caller-bound destination reads and confirmed writes off the Compose UI thread; reserve once without holding storage I/O under session locks.
- Connect the reusable assistant pane to an explicitly caller-bound save review, with a synthetic integration fixture.
- Add a reusable native completed-response save review dialog and a test-APK-only UI fixture.
- Add explicit completed-turn save review gate and one-attempt protection for the native personal conversation store.
- Add the native personal conversation library with explicit title creation, rename, read-only history and confirmed removal.
- Add an owner-local personal conversation storage foundation with explicit completed-turn saves and revision-scoped history.
- Support explicitly supplied bounded multi-turn context in local development sessions, without implicit history replay.
- Add explicit bounded local chat sessions for different single-turn prompts, with generation budgets and admission expiry.
- Add explicit operator cancellation of bounded inference qualification sessions, rejecting incomplete streams and requiring fresh authorization for recovery.
- Qualify bounded operator-selected single-turn prompts and real multi-token streaming without a persistent listener.
- Add an ephemeral authenticated fixed-prompt native inference qualification endpoint with completion and SSE verification.
- Preserve active personal and project draft edits in memory across rotation without implicitly saving them.
- Add independent, explicitly selected personal draft storage and editing on Android without a project or network access.
- Migrate the Android development preview to Kotlin/Jetpack Compose with a pinned source-linked GoreeCloud UI Expressive theme, discard confirmation and unchanged SQLite storage.
- Add an explicit synthetic local model completion/stream qualification command and non-persistent measurement report.
- Introduce native Android offline workspace preview with independent project settings, local saved drafts and Android build validation.
- Preserve project theme continuity across composer and project-owned dialogs.
- Add independently persisted, scoped desktop project browser themes.
- Preview and save independent desktop project appearance with vector glyphs and RGB colors.
- Manage project-local non-executable connection definitions in the desktop browser.
- Select saved project prompt and conversation copies in reviewed desktop requests.
- Select saved project sources explicitly for reviewed desktop requests.
- Include saved project instructions explicitly in reviewed desktop requests.
- Inspect saved project conversation model and context provenance without replaying data.
- Compare exact saved original and regenerated responses in a read-only desktop dialog.
- Navigate direct parent and child project conversations using reviewed lineage references.
- Add explicit owner-local desktop prompt checkpoints with scoped recovery and compare-and-swap replacement/removal.
- Regenerate a reviewed desktop conversation response into an independent branch with explicit model confirmation and cooperative stop.
- Add independent native project model switching and explicit profile-default restoration in the desktop composer.
- Add cooperative desktop request stopping with a serialized save boundary and explicit draft-preserving target refresh.
- Add explicitly confirmed desktop response streaming with provisional preview and completion-gated turn persistence.
- Add opt-in reviewed desktop conversation history with exact bounded replay and saved sequence provenance.
- Add explicit desktop project message composition and nonstreaming model request/save through the existing local gateway.
- Create and branch saved project conversations from the desktop browser using explicit confirmation and atomic revision checks.
- Add optional desktop project conversation browsing, literal search and revision-checked single-turn review.
- Recover new-document drafts from concurrent project changes using explicit revision refresh and fresh confirmation.
- Create native text and Markdown project documents with reviewed exact draft and revision, distinct local authorship provenance, version editing and text export.
- Add sortable project document columns and preserve visible source selection across refresh and filtering.
- Show live document draft state, bounded text statistics and UTF-8 storage limit in the desktop editor.
- Invalidate stale desktop document reviews immediately after draft edits, including undo/redo changes.
- Added confirmed, bounded literal replace-all in the desktop document draft, with undo and renewed save review.
- Require graphical widget tests and zero skipped tests in Linux hosted validation.
- Added passive JSON and HTML/HTM/XML syntax highlighting in the desktop editor.
- Added visible logical line numbers, go-to-line and a passive native Markdown block preview.
- Added bounded in-document literal find, next/previous navigation and passive Python syntax highlighting.
- Added project document search and type filtering plus editor wrap, monospace and cursor position controls.
- Added a local graphical project document workspace with source browsing, editor launch and reviewed file import.
- Added native save dialogs for exact retained text and original-file export, refusing overwrites and unsaved drafts.
- Added desktop document ancestor browsing, exact preview and confirmed non-destructive restoration.
- Added an optional owner-local desktop document editor with reviewed non-destructive saves and read-only extraction display.
- Added explicit bounded original-file retention, metadata inspection and digest-pinned exact-byte export for project documents.
- Added revision- and digest-pinned portable text export for retained project documents, including extracted DOCX text.
- Added revision-pinned document ancestor history and explicit non-destructive restoration of retained text.
- Added scoped document edit previews with exact replacement spans and optional digest-pinned non-destructive save.
- Added bounded revision-pinned MCP review summaries for one exact scope, with counts and minimal metadata.
- Added revision-checked offline MCP review status with minimal metadata and no manifest upload or execution grants.
- Added offline scoped MCP tool manifest preview, digest-pinned review baselines and change detection without granting execution.
- Added revision-checked MCP definition editing, disabling/restoration, qualification status, inventory filtering and scoped settings counts.
- Added separate searchable offline third-party (100) and GoreeCloud (15) MCP catalogs, settings navigation metadata and scoped registration from catalog entries.
- Added consent-gated native SearXNG search for unsaved chats and independently scoped custom MCP connection definitions.
- Added bounded document extraction, non-destructive project text revisions, explicit lexical project RAG, and passive structured code blocks.
- Added revision-checked personal and project agent profiles with guided defaults, advanced instructions/output style, reversible archive and structured settings counts.
- Added a typed, searchable settings registry and independent revision-checked HTML sharing themes for personal and project scopes.
- Added passive browser-readable HTML exports for revision-checked personal and project chat copies; JSON remains default.
- Added non-destructive project response regeneration with explicit send confirmation, bounded optional history and atomic replacement branch creation.
- Added atomic same-workspace conversation branching with preserved historical provenance and direct-parent lineage.
- Added independent revision-checked project model preferences with explicit streaming declarations and saved-turn model scope.
- Added revision-checked selected-turn copies from project chats using the existing portable chat-copy format.
- Clean-slate product documentation, local-only CLI gateway and selectively imported dense-vector codec.
- Synthetic and retained upstream tests; no live inference, release or production deployment.

- Development account context registry and explicit local account commands; authentication and full data isolation remain outstanding.

- Owner-local opt-in conversation history with separate account namespaces and optimistic revision checks. Single-turn model requests remain unchanged.

- Added explicit opt-in bounded multi-turn conversational context for the selected owner-local conversation. Legacy unsaved and save-only requests retain single-turn behavior.

- Added explicit conversation forking with lineage and independent continuation, plus bounded versioned JSON export.
- Added revision-checked review of one saved project chat turn without disclosing other turns or provenance.

- Added bounded process cache primitive and explicit owner-local saved-memory categories and commands. No automatic capture or model use.

- Added saved-memory review, scoped search, revision-checked editing and optional expiry, preserving existing memory records via additive migration.

- Added versioned active-memory snapshot export, validated same-profile restore, scoped cache occupancy and targeted invalidation.

- Added default-deny memory-category context consent, explicitly selected revision-checked memory references in unsaved local requests, and private request flag.

- Added consent-filtered lexical memory recommendations and bounded scoped cache metrics with independent reset.

- Added persistent disposable disk-cache library and non-mutating same-profile duplicate-memory review.

- Added explicit cache routing and non-mutating duplicate consolidation review with retention comparison.

- Added validated cosine-similarity workload with default-off and optional volatile cache use; recorded isolated GGML CPU candidate qualification.

- Verified isolated CPU text generation using digest-matched candidate weights; added original fixed-prompt qualification harness. No native engine admission or product integration yet.

- Recorded reduced native-source inventory, numerical test results and independent build/generation evidence; admission remains open.

- Recorded controlled native binary reproducibility and reduced-artifact retained-test evidence.

- Added opt-in bounded loopback text streaming for unsaved account chat and private mode.

- Added explicit persistent streaming and bounded conversation replay; incomplete responses and stale revisions do not append turns.

- Added scoped model metadata registration, listing, removal and explicit request selection.

- Added transactional requested-model provenance, saved alternate model selection, branch preservation and opt-in version 2 conversation export.

- Added private-by-profile prompt library foundation and explicit minimized chat-copy exports. Live sharing and collaborative membership remain unimplemented.

- Added revision-checked prompt organization and local search; added atomic import of minimized chat copies into independent conversations.

- Added owner-local project creation, listing, rename, revision-checked snapshot attachment and item inspection/removal.

- Added revision-checked project instructions and explicit bounded project context in unsaved chat.

- Added dedicated persistent project conversations with revision-checked completed turns and explicit context metadata.

- Added local project conversation search returning only matching turn references and revisions.
