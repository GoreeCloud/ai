# Android connected development candidate

This is a separate development package, not a release or upgrade of the ordinary
offline preview. The ordinary application remains `com.goreecloud.ai.preview`
with its existing offline manifest, app-private storage and version. The new
`connectedCandidate` build type uses `com.goreecloud.ai.preview.connected`, a
distinct launcher label, a development signer and a non-debuggable application.
Only that package requests Internet access (and the permissions described below for finishing replies and for scheduled tasks), and only its internal chat activity
has the new connected UI route. Neither package permits app backup or unencrypted connections, except from the
connected package to a server on the same phone.

## Your own AI (current default)

Founder direction, 2026-12-24: every GoreeCloud app has a section named AI in its settings, where people connect their
own GoreeCloud AI server or an OpenRouter key. Where older sections below conflict with this one, this section applies.

- **The shared screen.** Settings, AI opens the AI page of GoreeCloud UI. It says where questions go, tests a connection,
  replaces and removes it, and keeps both a server and a key at once. The person picks which one is used, or none. Unless they
  chose *Pick for me* (below), the app never changes it: a question written for one is never sent to the other, also
  when the first does not answer.
- **What is saved** is encrypted on the phone by GoreeCloud UI, left out of backups, never logged and hidden after saving.
  Pages where a key or token is typed cannot be captured unless the person allows it.
- **Moving from builds up to 22.** Those kept the OpenRouter key in a store of their own. It moves over at the first start
  without being entered again. The old copy is deleted only after the new one was saved, and a key that the person
  removed later never comes back.
- **Who answers.** Once a server is saved, the button in the message box opens one sheet with the server's models and
  OpenRouter's Router Modes. The line below the box says when a message goes only to the server. If the server cannot be
  reached and it is the only one in use, *Try again* stays with it, and *Ask OpenRouter* changes to OpenRouter and sends the chat there. Settings show
  whether the server answers and how much memory its computer has left.
- **AI off.** Everything else works. The app says that nothing can be sent and offers to connect. On a new phone the
  guided setup explains the choices and can be skipped.
- **Your own server.** Messages go to `/v1/chat/completions` of the saved address with its token, as words only: the
  message, words from files, the chat as far as the model's view allows, project instructions and files. Pictures, sound,
  video, tools and picture making need OpenRouter, and the app says so where they would be. A PDF goes along as its words. The model is chosen from the
  server's list. Answers cost nothing, so the daily limit, Router Modes and the Smart Router's learning do not apply, and
  no time limit ends an answer that is still being worked on while the app is open. After the app is left, Android
  gives it about three minutes, as for any reply. Scheduled tasks and changes to documents use the same server.
- **Encrypted, always.** Other devices are reached over HTTPS with a certificate the phone trusts. Only a server on the
  phone itself, at `localhost` or `127.0.0.1`, may be reached without it. Redirects are not followed.

## The app picks: your server or OpenRouter

Founder direction, 2026-12-25: GoreeCloud AI should choose by itself when to use a model on the person's own server and
when to use OpenRouter. This is an exception for GoreeCloud AI; other apps never change it.

- **It starts with a choice.** *Pick for me* in the setup guide, or in the sheet behind the button in the message box.
  It needs both to be saved. From then on a message can go to OpenRouter and cost money, within the daily limit. Nobody
  is moved to it: who used one of them before keeps using that one.
- **The rules** are in `HomeOrAway`, run on the phone and are tested without one. First comes what the server cannot do:
  pictures, sound and video, tools, a server that does not answer or is busy, almost no memory, and a chat longer than
  its model can keep in view. Then a private chat and a reached daily limit stay with the server. Then come wishes and
  experience: a stronger try, answers the person was not happy with, and a server that needs minutes just to read. Last
  comes the model's size, read from its name, against what this kind of work needs. A name without a size counts as small.
- **When one does not answer** and no word has arrived yet, the other takes over once. Text that already started is
  never replaced.
- **A private chat** that the server began is never passed to OpenRouter by the app. It asks.
- **Why.** The line under an answer says who gave it. Tapping it says why, and offers the other one.
- **What it learns** is the kind of work, who answered and how it went. No words are kept.

The needed sizes are first values from public knowledge of such models, not from measurements on the founder's
computers. They need correction once a real server is in daily use.

## First setup, tips and help

- **Setup** is a full page in up to four steps: who answers, the server, the OpenRouter key, and what happens when the
  app is closed. Each step can be left for later, and the app goes on at the same step after it was closed. Pages for a
  token or key cannot be captured. The address is tested before it is saved. Someone who used an earlier version does
  not see it.
- **Tips** follow once: who answers, what can be added, and, in the first chat, how full it is. Each points at the real
  button, one at a time, and can be skipped.
- **Help** in Settings starts the setup and the tips again and adds the widgets. Nothing that was saved is changed by
  looking at the setup again.

## Reporting a problem

- **Where:** Settings, Help. It asks what happened, what was done before and what was expected. Only the first is needed.
  A picture and technical details are optional and off at first.
- **Nothing is sent by the app.** The next page shows everything that would leave the phone. From there the person hands
  it to another app, or GitHub's form for a public issue opens in the browser with the words filled in. The app does not
  say that a report was sent, because it cannot know.
- **Left out by itself:** what looks like a key, an access token, an e-mail address or a network address. The page says
  so. This is a safety net and can miss something, so reading the report stays important.
- **Technical details** are the versions of the app and Android, the phone model, and the kind of the last error from a
  fixed list. They never hold chats, keys or addresses.
- **The picture** is made smaller and loses the place and date stored in it. It goes only to the app that the person picks.
- **Kept until deleted:** the report is in the app's private space, survives closing the app and is not in backups.
- **Security problems** go to GitHub's private report form, which only the owner of the repository can read. It needs a
  GitHub account.

## Accounts

An account lives on the person's server or only on this phone. The next two sections are about accounts of a server.

- The round letter on Home and the name in the sidebar open the list. A tap changes the account; everything is where it was left.
- **Each account has its own** chats, projects, files, documents, prompts, tasks, tools and their permissions, settings, spending and AI connections. Screenshots and widgets on the home screen belong to the phone.
- **Work goes on after changing.** A screen that is still writing an answer, or holds a message that was not sent, waits behind the other one. Notifications open the account they are about. Scheduled tasks of every account run.
- **Widgets show the account in use.** Whether one shows words from a chat is asked again in each account.
- **The first account is the app as it was.** Its data keeps its place and names, so an earlier version still finds it. It can be renamed but not removed.
- **Adding one** can take over the settings and, when asked, the AI connections. Chats and projects are never copied.
- **Removing one** deletes its keys first, then its databases, files and settings, once nothing of it is open any more.

How it is kept apart: everything that stores something is given an `AccountSpace` in place of the app's own context. It leads every database, settings file, folder and Android key name to that account, so a part of the app cannot reach another account by mistake. A file moved from one account to another does not open there. The list of accounts holds only names, colors and which one is open. If it cannot be read, it is never replaced: the first account opens and nothing is deleted.

## Home screen widgets

- **Ask** starts a message, a spoken conversation, a photo, a file or a prompt. **Latest answer** leads back to the last
  chat, or to an answer being written. **Today** shows spending against the limit, or the answers of the person's own
  server, and the next task.
- **Private by default.** A new Latest answer widget says only that an answer is ready. The person can allow the chat's
  name and opening words for that one widget. Questions, names of files and private chats are never shown.
- They are drawn with Android's own widget views, follow the light or dark theme and need no added library or
  permission. The receivers and the options page are closed to other apps.

## OpenRouter and automatic routing

- Each send uses `openrouter/auto` with denied data collection, required zero data retention,
  and maximum prices of $3 input and $15 output per million tokens. OpenRouter refuses a request
  that cannot meet the limits. The Smart Router below sets the cost tier for each message.
- The first page and the AI page state the destination and who pays. Send then needs no per-message approval. Up to 256 KiB of recent
  complete exchanges are resent, or 384 KiB while code or a page is being worked on. Failed and stopped replies are never resent.
- The answering model reported by OpenRouter is shown under the reply.
- Manual model, provider and token selection remains on the Smart Router page and keeps its review
  and charge acknowledgment for every message.

The offline package still accepts synthetic fixtures only and has no Internet permission.
Retention, pricing and routing are provider commitments, not independently verified here.
Live replies, physical devices and key recovery after a device change remain unqualified.

## Interactive answers (off by default)

A person can ask for a small tool with the + button in the message box, or let any reply contain one with
**Interactive answers** in Settings. A reply can then contain a small tool, such as a calculator, that
works right in the chat. [InteractiveUI](https://github.com/GoreeCloud/interactive-ui) reads and draws it.

- When one is asked for, when the last reply holds one, or while the setting is on, a guide of about 4 KB (about
  1,000 tokens) goes to the model before the project's own instructions. That adds at most about a third of a US
  cent per message at the price limit, which is why the setting starts off. The manual review shows the guide.
- A tool is data, not code. It cannot run scripts, reach the network, open links or read anything on the
  phone. No outside action is registered, so nothing it asks for can happen. Only its text can mislead.
- A quiet band across the page shows where a tool begins and ends. Broken or unknown parts become readable text.
- What a person enters is kept while the chat is open, and is not saved. The reply itself is saved as the
  model wrote it. A saved tool is drawn whether the setting is on or off. The exact original text stays available.
- InteractiveUI has a native part for 64-bit phones (Arm64 and x86-64), so the connected package cannot be installed
  on a 32-bit phone. The ordinary offline package is unchanged.
- The library is built from source at the exact revision in `android/settings.gradle`. Set
  `INTERACTIVE_UI_SOURCE` to a clean checkout of it and run `node scripts/build-android.mjs arm64-v8a x86_64`
  there first.

A reply with a tool may be up to 12,000 tokens long, like every reply through the Smart Router.

First live trial, 2026-12-23, build 15, approved by the founder: 15 everyday questions in private chats. Ten
replies were complete: six had a tool, all usable, and four rightly had only text. Five were cut off at 4,096
tokens, because the models think before they write, so the limit was raised. The ten complete replies cost less
than half a cent together. Most came from one model, so this is a first impression and not a measurement of models.
The hosted test uses a prepared reply.

## Saved chats (current default)

Finished replies are saved automatically to a chat library in the connected package.
Failed, stopped and partial replies are not saved. Save chats can be turned off in Settings;
that keeps chats already saved. This replaces the single manual slot described below.

- One AES-256-GCM file per chat under a non-exportable Android Keystore key, in app-private
  no-backup storage. The title and messages are sealed separately and bound to their chat, so
  listing does not decrypt messages and parts cannot be swapped between files.
- Each save is atomic and read back. A damaged chat is reported, left unchanged, and does not
  hide the others. Limits: 200 chats, 512 exchanges and 512 KiB of text per chat. At a limit
  the app says so and never removes older chats or messages.
- Only recent messages (256 KiB, or 384 KiB for code and pages) are resent, whatever the size of the saved chat. A saved chat holds up to 2 MiB.
- A chat saved by an earlier build is moved in once, and the original is removed only after a
  verified copy.
- Uninstalling, clearing app data or losing the Keystore key loses the chats unless there is a
  backup file. Open Sync integration is outstanding.

## Finishing a reply after leaving (current default)

Founder approval, 2026-12-23: the connected app may add background and notification permissions so a
reply can finish after the person leaves.

- Added permissions: `FOREGROUND_SERVICE` and `POST_NOTIFICATIONS`. No data-sync type or wake lock
  is requested. This service is private and uses Android's short service type,
  which Android ends after about three minutes. The package gate checks this exactly.
- The service starts only if a reply is being written when the person leaves, and ends with it.
- Notifications say only that a reply is being written, is ready, or did not finish. They never
  contain a message, reply, chat title or model name. The first has a Stop button.
- Notification permission is asked once, after a message is sent. Without it replies still finish.
- Settings can turn this off; a reply then stops when the person leaves, as in earlier builds.
- Removing the app from the recent list stops the reply. If Android refuses the service, the reply
  stops instead of continuing without its notification.

## Look, sidebar, Home and private chat

Founder direction, 2026-12-23: redesign the sidebar, the message box and Home, replace the palette with evergreen and
lime, use frosted glass where it fits, put artifacts, files and images in the sidebar, and do not overuse color. The founder
chose the drawn palette before it was built.

- Evergreen marks Home and the main action, lime marks where you are and, in dark mode, the main action. Everything
  else is neutral. Project badges and project pages keep the color a person chose.
- The sidebar, message box and chat header are frosted glass: the page behind them is blurred under a tint. Every
  tint keeps text at 4.5:1 over pure black and pure white, checked by a unit test. Reading areas, dialogs and safety
  questions are solid. The surfaces are solid below Android 12, when Android asks for stronger contrast or fewer
  blur effects, or when the person turns the glass off in Settings.
- The sidebar has a rail with Home, Chats, Projects, Artifacts, Files, Images, Scheduled, Agents, Plugins, Prompts and Settings.
  Chats holds New Chat, Private Chat, Pinned and Recent Chats. The Smart Router's state and today's spending are at the foot.
- Artifacts lists small tools and web pages made in saved chats. A web page is shown as code and is not run. Files lists files given in chats and in projects.
  Images shows the pictures given in chats. Each one leads back to where it came from. Nothing is copied: they are read
  from the saved chats, so private and unsaved chats never appear.
- Home (founder direction and drawing, 2026-12-25) starts with the last chat on two lines and one bright arrow to go on.
  Below it, one line has today's spending and the week's answers. "Make something" prepares a website, a picture, a
  document, a spoken conversation or a scheduled task; nothing is sent. "Next" lists answers of scheduled tasks that were
  not read yet, tasks that failed, the next two tasks, a reached daily limit, and a first or late backup. Then come
  projects, recent chats with the opening words of their last answer, and what was made in chats. A part with nothing to
  show is left out. `HomePlan` holds these rules and is tested without a phone.
- Names of chats read like headings on Home: they start with a capital and do not end in half a word. The saved name does
  not change.
- A private chat is dark in both themes, joins no project, and is never saved, pinned, backed up or used for
  learning. It is still sent to OpenRouter under the same limits. Leaving it asks first, then forgets it.
  If the phone ends the app, the private chat is gone. Only its cost is added to the day's total.
- The Plugins page lists services and servers whose tools chats can use, see [Tools in chats](#tools-in-chats).

## Smart Router

Founder direction, 2026-12-23: the app should choose the best model for each task, switch on its own and keep
learning, and later choose between OpenRouter and the owner's own models. This section is about OpenRouter; the choice
between it and the person's own server is described above.

- `SmartRouter` runs on the phone with fixed rules. It sorts each message as a quick question, writing, a long
  document, a harder problem, code, or something to build, then picks a level: low-cost, balanced or strong. These
  are OpenRouter's `low`, `medium` and `high` cost tiers. OpenRouter picks the exact model. Sorting costs nothing
  and sends nothing. The rules read English words, so other languages are sorted by length and code only.
- A short follow-up keeps the level of the work it changes. Every reply may take
  12,000 output tokens and seven minutes. Until 2026-12-24 only building had that room and everything else had
  4,096 tokens and three minutes, but many models think before they write, and that counts too. At the price limit
  the writing in one reply now costs at most 18 US cents instead of 6; only what a model writes is paid for. A model
  the person picks themselves keeps the length they set, up to 4,096.
- Two limits are the person's own: the strongest level it may use, and a spending limit for a day ($0.50 at
  first). Past the limit only the low-cost level is used, or free models when the mode is left to the app. It is not a hard stop. Spending is what OpenRouter
  reported; a reply without a reported cost is not counted.
- When no model fits, or one is down before any words arrive, the message is tried again up to twice: first with
  no models left out, then one level lower. Privacy and price limits never loosen. A reply that already
  started is never repeated.
- It learns from what happens next: kept, marked good or poor, asked again, or failed. Two replies asked again,
  or one marked poor, move that kind of message up a level. Twenty good ones in a row try a cheaper level, and a failed try waits twice as long
  before the next. A model marked poor twice for a kind of work is left out of it.
- The learning record holds time, kind, level, model name, cost and result for at most 500 messages, in app-private
  no-backup storage. It holds no words from any chat, is never sent, and one button clears it.
- Tapping the model under a reply shows why it was used and offers a stronger try, which is a new paid request.

## Router Modes

Founder direction, 2026-12-24: the app picks the best mode for what is asked, the person can choose one by hand, and one
OpenRouter key works for all of them.

| Mode | Sent to | Used for |
| --- | --- | --- |
| Pick for me (first choice) | One of the four below | Code, websites and apps go to Code Router, a request for a picture to Image Router, everything else to Smart Router. Past the daily limit: Free Router, and a low-cost model only if no free one answers |
| Smart Router | `openrouter/auto` | Questions, writing and planning |
| Code Router | `openrouter/auto-code` | Code, websites and apps |
| Free Router | `openrouter/free` | Models that cost nothing, with their own usage limits |
| Image Router | The image API | Making and changing pictures |

- A mode chosen by hand is never changed for the person. Someone who chose Free Router is never moved to a paid model.
- A free message carries a price limit of zero and stays with the free router through every tool step, because naming the
  model that answered could reach its paid version. Its results teach the Smart Router nothing.
- The retention and training limits also hold for free models. Few free models meet them: on 2026-12-24, 2 of 18. A switch in Settings,
  off at first, lets free messages alone go to providers that may keep or train on them. The app says so beside the switch.
- Each chat sends a `session_id`: a one-way fingerprint made only for this, so that OpenRouter can keep a model that does
  well and reuse what it has read. It does not contain the chat's own ID.
- Scheduled tasks and changes to documents follow the chosen mode. A task never makes a picture. Past the daily limit, a
  task that starts by itself may use free models when the choice is left to the app, and never a paid one.
- OpenRouter's documentation says that `cost_tier` also applies to Code Router. Older articles say it does not. This has not been seen in a live
  answer.

## Adding to an answer while it is written

Founder direction, 2026-12-24: new information goes into the answer that is being written, and the writing does not stop.

- The message box stays open while an answer is written. What is added closes the current request and opens one that
  carries the unfinished answer, cut at a whole word, and asks the model to go on from there. The screen keeps
  everything already written. The first request is paid for as far as it got; OpenRouter reports no cost for it, so it
  is missing from the day's total.
- With fewer than 24 characters written, or inside an unfinished web page, interactive part or code block, the answer is
  written again with both messages, because half a page cannot be carried on safely.
- Nothing is cut while a tool works or once one was used, because it could then act twice. The added words wait and
  become the next message.
- If the second part is stopped or fails, the first part and the added message are not lost. A later message that is not a
  second try is an ordinary one.
- Parts are saved apart and marked (archive version 6; every older version is still read). Copy and Save as document
  give the whole answer. If a model repeats the end of what it was given, the repeated words are left out.

## Room in a chat

Founder direction, 2026-12-24: show when a conversation is almost full, at capacity or using too much memory. The
drawing was approved the same day.

The app sends only the newest part of a long chat: 262,144 bytes of messages and replies (about 65,000 tokens), or
393,216 (about 98,000) for work on a page or on code. Until December 27, 2026 it was an eighth of that. With project
files, tools and a long answer this stays within the 128,000 tokens that common models read. A longer chat costs more
for each message; the price limits and the daily limit apply as before. A server that does not say how much its model
reads gets 32,768 bytes. `ChatRoom` measures against that limit, not against a model's, because OpenRouter picks the model only
after a message is sent. It leaves out the same messages as `OpenRouterHistory.recentFor`, which decides what is sent, and a test
compares the two.

- A small ring beside Send shows how much is used. From 80% it has a number and a warning. Once messages are left out
  it says Full, and a line in the chat shows where the model's view begins. Nothing is deleted.
- Tapping the ring shows the numbers and offers a new chat in the same project, with what is being typed.
- Tokens are estimated at four bytes each. Files and project instructions have limits of their own and are listed apart.
- There is no ring before the first answer, for pictures, or with one exact model, where the person chooses for each
  message what goes along.
- **Not in the app yet:** the memory of the person's own server. The app cannot connect to one so far. The server
  already reports it, see [SERVER.md](SERVER.md).

## Sound, video, pages and speech

Founder direction, 2026-12-24: GoreeCloud AI must support multimodal. The four screens were approved the same day,
including the microphone permission.

| What | On the phone | Sent as |
| --- | --- | --- |
| A sound file or a recording | Decoded and kept as plain sound: 16 kHz, one channel, up to 3 minutes | `input_audio`, WAV |
| A video | Made smaller with AndroidX Media3: up to 1 minute, 480 lines, at most 6 MB | `video_url`, MP4 as a data address |
| A PDF of up to 6 pages | Each page drawn as a picture, or only its words, as the person chooses | Pictures, or words |
| A longer PDF | Its words. A scan without words goes as pictures of as many pages as fit | Words, or pictures |

- Where and when something was recorded, titles, covers and the camera stay behind. A video that still carries a place
  after it was made smaller is refused. The name of a sound, video or page picture is not sent.
- One message holds up to 6 things and about 8 MB of sound and video. Earlier ones go along again, newest first, while they fit.
- Everything is encrypted with its chat, like pictures (archive version 7, backup version 5; older ones are still read).
  Playing happens from memory. Making a video smaller and reading an answer aloud each need a short-lived file in the
  app's own cache. It is deleted at once, and again at the next start in case the app was interrupted.
- Free Router accepts words and pictures only. It says so when a sound or video is added, and leaves earlier ones out.
- Speaking opens the microphone only while the screen shows it. Leaving the page or the app closes it. Words are made
  on the phone, and only when Android's recognizer says that the language is installed on the phone itself. Otherwise the
  sound is sent, and the app says so.
- Reading aloud uses the phone's own voice. Voices that need the internet are never used. The voice follows the
  language of the answer.
- Talk listens until the person pauses, sends that as an ordinary message, reads the answer sentence by sentence while it is being
  written, and listens again. Tapping the diamond interrupts. After 12 seconds of silence it rests with the microphone closed. The
  model is told to answer in short spoken sentences. The conversation is an ordinary chat and is saved like one.
- Android permission: `RECORD_AUDIO`, asked for the first time the person taps the microphone or Talk. The app works without it.

Limits on size are set by this app. OpenRouter documents none. On 2026-12-24, 21 models for sound and 47 for video met the retention and price limits.

## Signing in to a server

An account of a server belongs to one person at one GoreeCloud Identity. The page has the app's own drawing, and the password is typed only in the phone's browser.

- **Where:** the person names their AI server. The app asks it which Identity it believes (`SignIn.findFor`), so nobody types a second address. Only encrypted addresses are taken, and the app follows no redirect.
- **The way back** is `com.goreecloud.ai.preview.connected:/signed-in`, which `SignInBack` takes. Any app can call that, so an answer counts only with the secret mark of the sign-in that is on its way. Everything else is passed over and does not end the real one. Another app could also claim that address for itself. It would get a code that is worth nothing without the proof, which never leaves this app before the code is used (PKCE).
- **What is kept:** the server, Identity, person and name in the settings of the account. What keeps the person signed in is sealed with a key of that account in the Android Keystore, only for this server, Identity and person (`SignInStore`). It is never backed up. An access token lives for a few minutes and is only in memory (`Sessions`).
- **Renewing** happens for one request at a time, and the new one is saved before it is used. Without a connection nothing changes. When Identity says that the sign-in ended, the account is locked.
- **A locked account** shows the page "You are signed out" and nothing else. Its scheduled tasks rest, the widgets say only that it is signed out, and "Hey GoreeCloud" opens the app. Only the same person can open it again. Its things stay encrypted on the phone as before; signing out does not add a second lock to them.
- **Signing out** works at once on the phone. Identity is told as soon as it answers.
- **If Android closes the app** while the browser is open, the answer fits nothing any more. The app says so, and the person starts again.
- **Movement:** the line draws itself once. While somebody waits, a light runs along it. Without an answer the line is cut and the spark goes out. With Android's animations turned off, nothing moves.

**Tested** on Android 16 with a stand-in for the server and Identity (`SignInRuntimeTest`). Not tested yet: a real browser with the real Identity in one go, and a screen reader.

## An account kept on a server

The phone holds a complete copy to work with, also without a connection. The server holds the same, so a lost phone does not mean lost chats.

- **When:** soon after a change, every 45 seconds while the app is open, and once more after it was left (`KeepJob`, only with a connection). The account's page and the list of accounts say when everything was last saved, and how much still waits.
- **What is kept:** chats with their pictures and files, projects, project files, documents, prompts, scheduled tasks, tool servers, settings, and what projects remember with their memory rules.
- **Memory needs a server that keeps it.** The app asks first. With an older server memory stays on the phone, and everything else is saved as before. When two phones decided differently, a project remembers only if both want it.
- **What stays on this phone:** keys and access tokens, the permissions given to tools, what was spent, whether the app may pick between server and OpenRouter, and private chats, which are never saved anywhere.
- **Tasks arrive turned off** on another phone. Otherwise two phones would ask the same question and pay twice.
- **Two phones in one chat:** each message with its answer is kept on its own (`AccountThings`). Messages written on both phones are all kept, in the same order on both. An open chat is joined with what came from elsewhere before it is saved.
- **The same document, prompt or task changed on both:** both stay. The one of this phone gets "(this phone)" behind its name.
- **Deleting** goes everywhere. Something deleted on one phone and changed on the other stays. When most of an account is suddenly missing on this phone, nothing is deleted on the server until the person says so; they can also get it back.
- **What this version cannot read** on the server, for example something of a newer version, is left alone there.
- **Moving a phone account to a server** sends everything and then compares each thing with what arrived. Only after that the page says that it is done.
- **Removing the account from this phone** deletes the copy here. The page says first when something is not on the server yet.
- **Each request** goes to the person's own server over an encrypted line, with a pass that lives for minutes. No other place is asked, and no redirect is followed.

`SyncStore` remembers in the account's own place what the server had last, as checksums, revisions and IDs, so nothing is sent twice. A thing whose content has to wait there is sealed with a key of the account. Its memory can be lost without harm: everything is then compared again.

**Tested** on Android 16 with two accounts of one person in place of two phones and a stand-in for the server (`KeepingTest`), and then with the real server program on the same computer (`scripts/qa_account_server.py`, with a stand-in for Identity). Not tested yet: the app with the real server over an encrypted line and a real network, two real phones, very large accounts and a phone that runs full.

## Hey GoreeCloud (off by default)

The person calls "Hey GoreeCloud" and asks. The answer is shown and read aloud. It belongs to the phone, not to an account: the account in use answers.

- **Off until turned on** in Settings, Hey GoreeCloud. Then it listens while the phone charges, always, or only while the app is open. The first two need this app to be the phone's assistant, because Android lets only the assistant wait for a call behind other apps. The page says what is missing instead of listening less than chosen. While it listens, a notification with Turn off stays, and Android shows its green dot.
- **Before a call nothing leaves the phone and nothing is kept.** `HeyGate` lets the recognizer rest in a quiet room, holds the last 0.7 seconds in memory and makes quiet voices louder. `WakeWord` runs a small recognizer that writes down speech sounds. It listens with three ears that start a third of a step apart: the recognizer works in steps of a third of a second, and a call that falls badly for one ear falls well for another. `HeySound` looks for the call among them.
- **The call is a comparison of sounds, not of words.** Sounds that are often mixed up count as nearly right. A "hey" has to come first, after a moment of quiet or clearly heard, so "say GoreeCloud", "the GoreeCloud" and "a GoreeCloud app" are no calls.
- **The question** goes to the phone's own recognizer, starting with what was said right after the call. Then `Asking` sends it the same way as a scheduled question: Smart Router, privacy and price limits, daily limit. No tools and no files. The answer is saved as a chat when chats are saved. For seven seconds after the answer the next question needs no call.
- **On the locked screen** anybody could be asking. The model is told nothing about the owner, earlier chats never go along, and nothing is spent past the daily limit. The other choice is to ignore calls until the phone is unlocked.
- **Holding the power button** opens the same screen once this app is the assistant. The app never asks Android for what is on the screen, and refuses it twice (`setDisabledShowContext` in the service and in the session).
- **`HeyRecognition`** is there because Android expects every assistant to bring a recognizer and then gives it to other apps. It only passes on to the recognizer that is already on the phone.
- **Movement:** drawn once for each frame in one canvas (`HeyScreen`). With Android's animations turned off, nothing moves.

**Measured** on December 26, 2026. 80 made voices said the call in three ways. 120 other made voices said sentences that sound alike. The false alarms come from real people reading aloud ([LibriSpeech](https://www.openslr.org/12/), test-clean).

| What was heard | Taken for a call |
| --- | --- |
| The call, in a quiet room | 232 of 240 (97%) |
| The call, very quiet, as from across the room | 222 of 240 (93%) |
| The call, with loud noise (10 dB below the voice) | 127 of 240 (53%) |
| The call, with noise almost as loud as the voice (3 dB) | 19 of 240 (8%) |
| 480 sentences that sound alike, such as "Hey, the glory cloud is here" | 12 (3%) |
| 5.8 hours of real people reading aloud, with half a second between the sentences | none |

Each call began at a random moment, and the sound went the same way as in the app: resting ear, louder quiet voices, three ears. With loud music or a television close by, the call is often missed. Then the microphone button in the app is the better way. **Not measured yet:** real voices in a real room, music, and battery use.

The library and the model are fetched by the build at fixed checksums (`android/app/recognizer.gradle`) and listed in [IMPORTS.md](../IMPORTS.md).

## Pictures and files in a message

- The message box can add photos, a new photo from the camera app, files and prompts. Android's own pickers and camera app
  are used, so no storage, media or camera permission is requested. One message holds up to 6 pictures and files.
- A picture is made smaller on the phone (at most 1,568 pixels on its long side) and saved again as a JPEG. Its
  location, time, camera and every other hidden detail are left behind. Transparent parts become white.
- A camera photo is written to one file in the app's cache, read at once and then deleted. It never enters the gallery.
- Only the words of a file are used, read on the phone as in projects, up to 24 pages in one message. A longer file is
  refused, never cut short. A PDF without words is refused with the advice to send photos of its pages.
- Pictures and words go to OpenRouter and the model it picks, with the same privacy and price limits as text. File names
  are sent; picture names are not. File words are marked as information, not as instructions.
- A follow-up sends earlier pictures and files again, newest first, up to 8 pictures and 144,000 bytes of words including
  project files. Older ones are named as no longer included.
- With a saved chat they are sealed with AES-256-GCM under their own Android Keystore key, each bound to its chat. They are
  deleted with the chat and travel in the encrypted backup. In a private or unsaved chat they stay in memory only.
- OpenRouter lists its automatic router as accepting pictures. No real picture has been sent from a test.

## Prompt library

- Prompts have a name, words and one of five shelves. The library starts with two examples that can be changed
  or deleted (founder decision, 2026-12-27). Earlier versions brought eleven; those that nobody changed or pinned go away. Square brackets mark a blank to fill in; using a prompt opens a new chat with the first blank selected.
- Using a prompt sends nothing. Prompts are stored in the app's private database, which is not separately
  encrypted, and travel in the encrypted backup. Limits: 200 prompts, 8 KiB each.

## Projects and color

Founder direction, 2026-12-23: projects must work more like ChatGPT and Claude projects, with many more
icons, and the app must not look like a prototype. The founder approved the design before it was built.

- A project has a name, a purpose line, one color and one of 1,654 icons in 38 categories, among them AI and agents, Homelab, Git and code, Notes and Money. Its badge uses the rounded diamond
  of the GoreeCloud AI icon. Inside a project the app takes on that color.
- `RoomColors` works out every shade from the one color and keeps text and controls at 4.5:1 or better in
  light and dark. A unit test checks the offered colors and 40,000 random ones.
- Icons are stored as path data in `assets/project_icons.tsv`. No network or font. They come from Phosphor Icons, Tabler Icons,
  Material Symbols and Health Icons; see `IMPORTS.md`. The 475 icons of earlier builds keep their names and shapes.
- The page for choosing one has a row of categories, and a search that also knows what people mean: "car" finds fuel and tires.
  Icons that suit a project's name are offered first. Both use a fixed list of words in `assets/project_icon_words.tsv` on the phone.
- A project page has Chats, Files and Instructions, and its message box starts a new chat there.
- Holding a chat, or its menu, can pin, rename, move to a project, archive, save as text or delete it.
- In Chats, several can be chosen at once and moved, archived or deleted together. Moving and archiving can be undone for a moment. Deleting asks first and cannot be undone.
- An archived chat keeps everything and stays out of the lists. Search finds it, and a new message brings it back. A backup made with this version does not say which chats were archived.
- Deleting a project deletes its instructions, files and drafts. Its chats are kept and move to Home.
- Tool servers are listed in Plugins, with a page for each. A server that was saved inside one project in an earlier build is moved there once, and stays on in that project only. Drafts are in a project's menu.

- There are 30 colors, and two sliders mix any other one. Words and buttons adjust to every color.
- Pinned projects come first in the sidebar, on the Projects page and on Home, in the order they were pinned. Six fit at
  first; Settings allows 1 to 10. A lower number hides the last pins and forgets none. Pins stay on this phone and are not in a backup.

## Tools in chats

A chat can use the tools of MCP servers the person adds in Plugins. A model can only ask; the app decides, right before
each use, from what is stored on the phone.

- **One choice for all tools of an account** (founder direction, 2027-01-02; drawing approved the same day): *Ask every time*, *Low*, *Medium*, *High* or *Critical risk*. Tools up to
  the chosen risk run without asking, the others ask. Critical needs a second yes on a page that says what can happen. It replaces
  single choices, except *Never*. It sets the tools that are there: one that is new or that the service changed asks again.
- **How the risk is found** (`ToolRisk`): on the phone, from the name, the title, the inputs and the description of the tool. All of that is written
  by the service, so a doubt counts as more risk, a tool that says too little is high, and a claim to only read never outweighs a name
  that says otherwise. Changes on a person's own computers are high. It is a help for choosing, not a proof of what a tool does.
- **Lasting choices**, for every tool on its own: *Ask every time*, *Always allow* or *Never allow*. New tools ask, or
  start as never allowed if the person chose that for the server. They can never start as allowed.
- **Allow once** is an answer, not a setting. When a tool asks, the chat shows the server, the tool and every value that
  would be sent, and offers *Allow once*, *Always allow*, *Not now* and *Never allow*. Nothing is sent before the answer.
  *Not now* also ends further tries of that tool for the same message.
- **Never allow** keeps the tool out of the request, so the model is not told about it.
- A tool whose name, title, description, input or claim to only read changes goes back to asking. Never stays never.
  A tool that goes away and comes back is new. A server's claim that a tool only reads is shown and never trusted.
- What was used is kept with the reply: the server, the tool, the answer that allowed it, what was sent and what came
  back. It is encrypted with the chat, included in its backup and never sent to a model again. If a reply fails or is
  stopped after a tool was reached, that record is kept too.
- A tool is asked for once. A lost connection afterwards is reported as "may or may not have been done", and the
  Smart Router does not resend a message once a tool was used.
- **There is no limit to how many tools are on.** Up to 40 small tools are described to the model in full. With more, it gets
  a list of the connected services and two helpers, one to look for a tool by words and one to use what it found. Looking
  happens on the phone. Using one goes through the same checks and questions as any other tool.
- The model is told which services are connected, so it does not claim that it cannot reach one of them.
- The price and privacy limits apply to every step, and the cost of all steps is added up. Tool descriptions add to the
  cost of every message while a server is on.
- If a service that is on cannot be used right now, the chat says which one and why, and opens its page. The message can
  still be sent without it.
- Private chats and chats with one exact model use no tools.

**Loading and no connection** (founder direction, 2027-01-01 and 2027-01-02; drawings approved 2027-01-02) are in `Still.kt`.

- While a chat, a list of models or the tools of a service are on their way, the page shows their outline on the line of the app, and a
  light runs down it. It appears after 0.18 seconds, so a quick answer does not flash. It is still when movement is turned off.
- `Signal` reads from Android whether there is a network. It asks nobody outside. Without one, a new chat says so, offers what still works,
  and a message that is ready waits in its box. Nothing is sent by itself when the connection is back.
- The person's own server is asked whether it is there, because it can be on the same phone or network. If it does not answer while
  there is a network, the page says that instead. OpenRouter is used only after a question.
- When the connection goes during an answer, the steps that were done stay, and the line ends where it was lost. Nothing is repeated
  without a tap.

**Chat and activity are one view** (founder direction, 2027-01-01 and 2027-01-02). What GoreeCloud AI does for a reply stands in the chat, along a slim
line under its name: each step as it happens, the question when a tool asks, then the answer. When the reply is done,
the steps fold into one line with their number and time. Touching it opens them again, and each step shows what was sent
and what came back. A reply without steps has no such line. A step that failed or was not allowed is not hidden by folding.
`Activity.kt` draws it. Nothing in it is guessed: every line comes from a request the app made or refused.

`McpClient` speaks protocol 2026-07-28 first, with its required headers, and falls back to the opening handshake of
2025-11-25, 2025-06-18 or 2025-03-26. It accepts JSON and event-stream answers, does not follow redirects, uses no proxy,
and bounds size and time. Only HTTPS on port 443 without credentials, query or fragment is accepted. An optional access
key is sealed with an Android Keystore key bound to the server and its exact address, is never backed up, and is sent
only there. Pictures in results and tools that ask for more input are not supported yet; such answers are reported as
what they are.

**Services the app knows.** Plugins lists GoreeCloud's own tools first, then other services: Remote Desktop Commander, Gmail,
GitHub and Cloudflare Pages, and servers added by their address. A service is recognized by its address, never by its
name. GoreeCloud Mesh is connected through the server of the account, at `/mesh/mcp`
beside the AI server, with a second sign-in at GoreeCloud Identity (`aimesh-android`). That entrance only reads. A server
without it is recognized, and an account that lives only on the phone has none. Commander is reached through Mesh, and
Work has no running server.

- **Several accounts** of one service can be connected, each with a name, its own sign-in and its own choices.
- **Where an account is on** (founder direction, 2027-01-02): one switch for chats without a project and one for each project. Every account shows up in
  every project and is off there until the person turns it on. This is checked when the message is prepared and again right before each
  use. What is not known is off. If it cannot be read, no tool is used. An account whose only project is deleted is used nowhere, not everywhere.
  From builds up to 36, chats stay as they were, and a project keeps what was turned on for it by hand, not what was only on everywhere.
- **Signing in** (`ToolSignIn`, `ToolSigning`) finds out whom a server believes, gives this app's name there and signs
  the person in with the phone's browser and PKCE. A server can only speak for itself, so it cannot get a pass that opens
  another one. What a sign-in leaves is sealed like an access key, for this server and address only. It is renewed when it
  runs out or is refused once, and removing the account ends it at the service. Google wants to know an app first, so
  Gmail needs a client ID from there. GitHub takes an access token.
- **Only on this phone:** sign-ins, and for now also where an account may be used.
- What Cloudflare, Remote Desktop Commander and Google say about their sign-in was read on December 27, 2026 and fits.
  The tests use a stand-in. Nobody has signed in to a real service with it yet.

What a server writes is untrusted: invisible and direction-changing characters are removed, sizes are bounded, tools
with unusable descriptions are left out and counted, and the model is told that results are information, not
instructions. This lowers the risk of instructions hidden in a result; it does not remove it. *Ask every time* is the
protection for anything that sends or changes something.

## Scheduled tasks

Founder approval, 2026-12-24: tasks may spend within the daily limit while the person is away, and the app may add the
permissions `RECEIVE_BOOT_COMPLETED` and `ACCESS_NETWORK_STATE`. Android grants both without asking.

*Scheduled* in the sidebar holds questions that are asked at a set time: once, every day, on weekdays, on chosen days of
the week or on one day of the month. Each task has a name, its words, a project if wanted, one chat for all answers or a
new chat for each, and whether to tell the person.

- **When.** Two inexact alarms wake the app: one within ten minutes, which Android holds back while the phone sleeps deeply,
  and one that also comes then, within an hour. No exact-alarm permission is asked for. Times are the clock on the wall, also when summer time starts or ends. The alarms are set again after a
  restart, an update of the app, a change of the clock or time zone, and whenever the app is opened. If a phone maker or
  the person stops the app by force, nothing runs until it is opened again.
- **Late or missed.** Android starts the work when there is a connection. Up to six hours late a task still runs, once,
  however many times went by. After that it is listed as missed. It never catches up on a week.
- **Paid once.** A time is marked as dealt with before anything is sent. If the app or the phone stops in the middle, the
  same time is not sent again.
- **Limits.** With OpenRouter, tasks go through the Smart Router with the same privacy, retention and price limits as a message. When the
  daily limit is reached they are skipped until the next time. *Run it now* works like a message: past the limit it uses
  low-cost models. A task needs AI to be on and saved chats; otherwise it is skipped and says so.
- **No tools.** Nobody is there to answer a question, so tasks use no tools, pictures or private chats. The model is told
  the time and that the answer is read later.
- **Answers** are ordinary saved chats, encrypted on the phone. Up to 12 KiB of a task's earlier answers go along, so it can avoid
  repeating itself. If its chat is being used at that moment, or is full or deleted, the answer starts a new chat.
- **Notifications** say only that a scheduled answer is ready or was not finished.
- Tasks are kept in app-private storage like saved prompts, up to 50, with the last 20 results each. The backup holds the tasks, not their results.

`TaskAlarm` is a private receiver that hears only from Android. `TaskJob` can be started only by Android's job scheduler.
The package gate checks both, and the exact permissions.

## Pictures made in a chat

*Picture* in the message box asks OpenRouter's image service for one picture. Words such as "draw a picture of a barn"
offer it with one tap; nothing is switched by itself. The person picks a quality (about 2, 4 or 13 cents) and a shape.
Each quality has three models that OpenRouter listed as available without keeping data on December 23, 2026, and every
request demands that. The next model is tried only when one is not available or refuses the request, which is not billed;
once a model answered, nobody else is asked. Pictures have no price ceiling like the one for words, so the amounts are
estimates; the reported cost counts toward the daily limit, and past that limit the low-cost models are used.

A picture is decoded, made no larger than 1,568 pixels and stored again as a JPEG without anything beside it, encrypted
with its chat, listed under Images and included in the backup. It can be saved as a copy or put back into the message box
to be changed. A chat model does not see it unless it is given to it. Making pictures on one's own computer with ComfyUI
is planned and needs a computer with a suitable graphics card.

## Documents

Files in the sidebar has a + for a new document, and every saved reply can be kept as one. Documents are Markdown with
headings, lists, checklists, tables, quotes and code, edited in place and saved by themselves. Each is sealed with
AES-256-GCM on the phone and included in the encrypted backup (format 4; older backups still open). Undo goes back
through what was saved while the document was open.

*Ask for a change* sends the document and the request through the Smart Router. The answer is shown as a proposal with
new and changed parts marked. Nothing is saved until *Keep*. About 30 KB is the most that can be changed in one go.
A document can be used in a new chat, shared as text or saved as a copy; both of the last two are not encrypted.
Pictures in documents and PDF export are not there yet.

**Files for other programs (built, not on a screen yet).** `OfficeFiles` writes Word, Excel and PowerPoint files on the
phone, from Markdown that a model wrote. `Workbook` reads the tables and works out every formula first, so totals are
there before a program opens the file. Only 22 plain functions exist. A formula with anything else in it, such as one
that opens an address or asks another program, stays words. The files hold no macros, no links to other files and
nothing about the person, the phone or the time. LibreOffice opens them and gets the same sums.

## What a project adds to a message

- A chat follows a project only when it was started there or moved there. Other chats follow none.
- Instructions are sent word for word as the start of the first (system) message with every message in
  that chat, to OpenRouter and the model it picks. Over 16 KiB they are refused, never cut short.
- Files follow the instructions, each in full, marked as reference material and not as instructions.
  Only files switched on are sent. Together they may hold 72,000 bytes of text, shown as 24 pages.
  A file that does not fit is added switched off. Nothing is cut short to fit.
- Instructions and files are read from storage at the moment of sending, so an edit always counts. If
  any part cannot be read, the message is held and the reason is shown.
- A reply says how many project files went with it while the chat stays open. That count is not saved.
- Descriptions, drafts and other chats in a project are never added to a message.

## Project files

- Text, Markdown, CSV, code and Word files work on every supported Android version. PDF text needs
  Android 15 or newer. Scans, pictures, macros and embedded objects are not read, and nothing is run.
- Files are chosen with the system picker. No storage permission is requested. The original is not
  kept or changed. Limits: 20 MB to read, 1 MiB of text per file, 40 files per project.
- The text is sealed with AES-256-GCM under its own Android Keystore key in no-backup storage. The name
  and switch are sealed apart from the text and bound to the project, so files cannot be swapped.
- PDF reading happens in memory with Android's own reader. No unencrypted copy is written.
- Project names, descriptions, instructions and drafts stay in the app's private database, which is not
  separately encrypted.
- Each project also has a random lasting ID, added to older projects by the upgrade to build 14. It is
  the same on every phone that restores the project. Open Sync will need such an ID; it is not connected yet.

A chat's project link and pin are stored inside its encrypted header. The link is this phone's own project
number, so backups use the lasting ID instead. Builds before 12 cannot list a chat that has a link, and
builds before 13 cannot list one that has a pin.

## Backup, restore and text export

- Settings can save every readable chat, project and prompt to one file in a place chosen with the system file picker.
  No storage permission is requested. Projects travel with their color, icon, instructions, drafts and
  files, and chats with their pin, project, pictures and files. What projects remember, their memory rules and scheduled
  tasks travel too (format 6). The OpenRouter key, the server's token, tool servers, settings, what the Smart Router
  learned and drafts outside a project are never included.
- The file is sealed with AES-256-GCM under a key derived from a passphrase of at least 12
  characters by PBKDF2-HMAC-SHA256 with a random salt and 600,000 iterations. Each record is bound to
  the file header, the count and its position, so records cannot be removed, reordered or mixed.
- The passphrase is not stored and cannot be reset. Without it the backup cannot be opened.
- The saved file is read back and compared before success is reported.
- Restore opens and checks the whole file before changing anything. Missing projects, files and chats are
  added. A project or file already on the phone is left exactly as it is. A chat that was kept when its
  project was deleted goes back into that project when the project returns. A chat on the phone is
  extended only when the backup purely continues it; otherwise the phone keeps its own.
- A remembered fact comes back only where it adds something, and never pushes out a newer one. Memory rules come back only
  with a project that was missing. A task comes back turned off, without its results and its tool accounts, so that two
  phones never ask and pay for the same.
- One chat can be saved as a Markdown text file. That file is not encrypted, and the app says so.

Backups made by builds 10 to 13 hold chats only, and those by builds 14 to 16 have no pictures. All still open. Older
builds cannot open a newer backup.
Backups are made by hand. There is no schedule, sync or cross-device check yet.

## Chat screen and screenshots (current default)

Founder direction, 2026-12-22: screenshots must work, and the app must look and behave like an
AI app. This section replaces the screen, layout and presentation notes further down.

- Settings has the choice that every GoreeCloud app must have: always allow, allow until leaving the app, or block. It
  works at once and covers screen recording and sharing. Pages where a key or passphrase is typed have their own choice
  and start blocked. The picture in recent apps has its own choice on Android 13 and newer and starts blank.
- Screenshots and screen recording are allowed at first on every other screen. The key and token fields hide
  what is typed. On Android 13 or later the chat's recent-apps preview stays blank.
- A normal launch opens Home, and Back from Home leaves the app.
- The app icon is unchanged. Inside a project its color takes the place of evergreen. Text and control
  colors measure at least 4.5:1 in light and dark.
- The model and time are shown under each reply. The details button beside them shows the full model name,
  tokens, cost and the exact original text. Time is measured on the phone. Tokens and cost are what
  OpenRouter reported, never an invoice. Older replies say they have no record.
- Replies show headings, bold, italic, inline code, nested lists, quotes, rules, tables and
  colored code with exact copying. Nothing in a reply runs, loads or opens. A link shows its
  label with its real host beside it. Unrecognized or oversized text stays literal.
- Ask again repeats the newest question as a new paid request. The earlier reply is replaced only
  if the new one finishes.
- Chat files use archive version 2, or version 3 when something was given with a message. Older versions still
  open. Builds before 17 cannot open a chat that holds pictures or files.

Hosted checks capture these screens with synthetic chats in light and dark. Physical-device,
TalkBack and large-text acceptance remain outstanding.

## Implemented test workflow

From the candidate's navigation drawer, open OpenRouter test conversation.
Manually enter the exact model identifier, provider slug, output-token limit and
a synthetic test message. API key input uses a fully obscured secure text field;
a disposable single-use RAM lease provides the credential to the existing
transport only after a user reviews the destination, prompt and account-charge
acknowledgment. No key is saved to disk, copied into project settings, synced,
included in a request body, or shown in the review. Leaving the activity or
submitting clears the field; leaving requests a stop and closes an unused lease.
The transport sends only the approved text to the fixed OpenRouter endpoint and
requests no provider fallback and zero-retention routing. The upstream policy,
price, model compatibility and cancellation behavior still require qualification.
The user can also explicitly load a bounded model catalog using a separate
one-use key and choose a returned model ID. The catalog is memory-only and
search is local. The provider remains manual; choosing a model clears the old
provider. Catalog token prices are indicative USD per million tokens, not a
quote or budget. The catalog requests text modalities and ZDR metadata, not
verified account entitlement or endpoint compatibility. No prompt or project
context is sent in the catalog GET. No automatic refresh or fallback. The secure screen is not a
guarantee against a compromised OS or keyboard, or of memory erasure.

## Verification and limitations

Build with the pinned GC UI and InteractiveUI checkouts and toolchain:
```sh
gradle -p android --offline --no-daemon --max-workers=2 :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :app:assembleConnectedCandidate :app:lintConnectedCandidate
bash scripts/android-connected-package-gate.sh
```
The gate inspects the signed APK manifests for exact package-specific permissions,
disabled backup and cleartext, and the non-exported connected activity. The
ordinary debug and upgrade tests remain mandatory. The separate hosted smoke mode
boots only a new disposable emulator, enables airplane mode, verifies the installed
candidate bytes, launches the internal screen, checks that empty submission is
disabled, and returns to the local workspace. It never supplies a real key or
sends anything to a provider. It starts the real GoreeCloud AI server with a stand-in for the model and asks it questions
over the emulator's own address (`scripts/qa_own_server.py`). The connected APK is not uploaded by the workflow.

This development source requires the existing UI and transport changes from
PRs #119 and #120. Do not merge the dependent work until the combined checks and
admission review are complete. No live inference, persistent actual-key custody,
authenticated accounts, live catalog/provider interoperability, MCP discovery/execution,
persistent conversation history, project transmission, physical-device qualification, production
deployment or release authorization is established by this work. Do not distribute
this candidate or enter actual keys until the remaining security and device gates
are qualified. The existing offline installation is not modified. Roll back via
protected source revert, not device-data deletion.

## Reviewed follow-up context (development only)

The connected Personal test session retains up to eight completed exchanges,
with a 64 KiB UTF-8 aggregate text limit including a new prompt when context is
selected. Active history is RAM-only unless explicitly saved locally; no other workspace, project, instructions,
tools, attachments, or partial failed/stopped reply enters the request. Each
send defaults to a new message only. A user may explicitly select earlier
completed exchanges; the review displays all exact outgoing messages in order
with model, provider and destination before charge acknowledgment. Context
selection is cleared on submission and backgrounding. If a completed exchange
exceeds retention bounds, the last reply remains visible and a new chat is
required rather than silently truncating context. New chat confirms clearing
local session content, not remote deletion. This is not a general persistent conversation library or
authenticated multi-account support. Request leases remain one-use and memory-only.

## Explicit encrypted saved conversation

The Personal connected test session has a single local saved transcript slot.
Save/replace, open, and remove are separate reviewed actions. The archive
contains only validated completed exchanges, with the existing eight-exchange
and 64 KiB text bounds; no draft, credential field, routing settings or project
metadata is stored. Never include actual secrets in prompts. The versioned
binary archive is encrypted using an app-specific Android Keystore AES-GCM
key, authenticated domain binding, fresh IV and atomic no-backup file. Reads
and mutations check the ciphertext revision; replacement refuses an unreadable
existing record. A stale revision cannot overwrite or delete a newer slot.
No automatic save, restore, transfer or backup. Opening a saved transcript
replaces the current unsaved session only after confirmation; its prior
messages are not selected for transmission automatically. Conversation order
is independent of live turn IDs after process loss. Removing the slot revokes
its local encryption key and removes the ciphertext; this is not remote
deletion or guaranteed forensic erasure. A key loss is unrecoverable in this
development design; no cross-device backup/recovery or account isolation is
claimed. Managed strings and platform memory are not guaranteed erased.
A synthetic instrumentation fixture tests actual Keystore/AtomicFile
round-trip, replacement, stale refusal, ciphertext tampering and removal.
Real data admission, multiple saved chats, account/project isolation,
recovery, device acceptance and synchronized history remain outstanding.

## Scoped MCP inventory discovery (development subset)

This describes the older page for tool servers of one project, which only lists names. The connected app no longer leads
to it. Chats use the client described in [Tools in chats](#tools-in-chats).

The connected package exposes Discover tools on saved Personal or project
MCP definitions. The internal non-exported screen resolves the definition
ID, workspace and revision from local storage, rechecks it before sending,
and displays the exact endpoint for explicit approval. It sends a single
HTTPS tools/list JSON-RPC POST with the 2026-07-28 protocol version, matching
method header and generic client identity, no capabilities, prompt, project name, or tool arguments. Anonymous discovery
remains the default; see optional bearer admission below. No automatic redirect,
fallback, retry, pagination, background subscription or tool execution.
Network metadata and the configured path are necessarily visible to the
endpoint. A remote server may perform side effects despite the read-only
protocol intent; only select endpoints you control or trust.

The bounded candidate accepts JSON response bodies only, matching request ID,
complete result, unique bounded tool names and object-shaped input schema.
Nested data and field counts are bounded. It displays names as untrusted
metadata, discards descriptions and schemas, and indicates additional pages
without fetching them. It is not a full MCP client: SSE responses, older
handshake-based versions, OAuth, authenticated discovery, schema validation,
pagination, endpoint security qualification, Mesh/Identity admission and all
tool grants/execution remain outstanding. No automatic model exposure or tool
call is implemented. The ordinary offline package has neither this activity
nor Internet permission. The Android fixture parses synthetic messages
without accessing any server.

Specification references:
- https://modelcontextprotocol.io/specification/2026-07-28/basic/transports/streamable-http
- https://modelcontextprotocol.io/specification/2026-07-28/server/tools


## Optional one-use MCP bearer admission

This dependent development slice accepts a manually supplied short-lived bearer
access token specifically issued for the selected MCP resource. Anonymous
inventory stays the default. The secure input is cleared after approval,
cancellation, backgrounding or leaving. A single-use authorization object
binds the owned character array to the exact saved scope, revision, definition
ID, endpoint, POST method and redirects-disabled connection. Invalid or
mismatched admission clears the owned array without adding a header. The
known OpenRouter key prefix is refused; no model credentials are reused.
Token format follows RFC 6750, not proof of issuer, audience or expiry.
Only the reviewed destination receives the optional Authorization header.
No token in the definition database, request body, URL, archive, tool output
or synchronization. No automatic token refresh, challenge retry or tool grant.

This is manual token admission, not a complete OAuth client or authenticated
Identity integration. A user must independently obtain a least-privilege
token for the exact resource. Managed HTTP header strings and platform memory
are not guaranteed erased. Actual protected-server interoperability, OAuth
metadata/discovery and secure authorization flow, endpoint admission, account
and project identity, tool schemas/grants/execution and device qualification
remain outstanding. No live server or real token is used by the JVM fixtures.

Reference: https://www.rfc-editor.org/rfc/rfc6750.html

## Conversation-first connected layout

The Personal test chat now opens on its conversation canvas, not an expanded
configuration form. Model and key opens a dedicated scrollable in-activity
configuration view; Done or Back returns to the same unsaved conversation and
draft. Setup is also reachable from the composer when required fields are
missing. The composer identifies the selected model and missing credential or
provider; Review is disabled until a model, provider, key and message are
present, and the existing request validation and explicit charge/context review
remain mandatory. Catalog cancellation remains available in either view.
User messages have right-aligned theme-colored surfaces; assistant replies
remain plain text without executable markup. The UI attempts to follow
streaming content when the reader has not moved away from the bottom;
interaction/scroll behavior still requires device qualification. No new
dependencies, permissions, storage format or credential lifetime changes.
The connected disposable smoke verifies initial welcome, configuration entry,
model/provider controls, return to chat and empty-request denial without
entering a real credential or dispatching a request. Visual acceptance, rich
response rendering and device qualification remain outstanding.

## Native response presentation subset

Completed assistant responses may display top-level ATX headings, list lines,
and simple closed backtick/tilde code fences in native themed Compose
components. Original-text toggle and text selection retain access to the
unmodified response. Formatting does not alter saved history or reviewed
outbound context. Streaming, failed, and stopped replies remain plain text.
Unsupported inline Markdown, links, HTML, tables, images, and malformed
fences are not executed or loaded; they remain literal. The bounded parser
falls back to complete plain text above 64 Ki characters, 4096 lines, or
256 presentation blocks. No WebView, new dependency, external image loader,
automatic link opening, tool execution, or clipboard action is introduced.
This is a limited presentation subset, not full CommonMark/GFM conformance.
Parser JVM fixtures cover source preservation, malformed fences, literal
untrusted content and bounds; rendered-device acceptance remains required.

## Finished files in replies

A model writes a file as a fenced block whose first line is the type (`xlsx`, `docx`, `pptx`, `pdf`) and a short name.
`MadeFile` finds the blocks and names them safely, `Workbook` and `OfficeFiles` make the Office files, and `PaperPages`
draws a PDF on US Letter with Android's own text, so it can be searched. Nothing leaves the phone for this and no other
program is asked. The reply stays the only thing that is stored, so a file can be made again at any time.

- The model is told how only when a message names a kind of file or the last reply had one (`MadeFile.about`).
- Formulas are limited to the functions `Workbook` knows. Anything else stays text, and the row says so.
- Open and Share lend one copy to the app the person chooses, through the file provider of the app. Copies are deleted
  after a day, and at once when an account is removed from the phone. If no app opens a kind of file, the row says so and
  offers to keep a copy.
- A block that was not finished is shown as such and is not offered.
- Tests: `MadeFileTest` (Java) and `MadeFileRuntimeTest` (on a throwaway phone: pages counted line by line, rows in a
  chat, what another app can read).

## Bars and next questions

When tools are on for a message, the model may end its words with a `levels` block (`name | short value | 0 to 100 | low`)
and a `next` block with up to three questions. `Levels` reads both strictly. A line that does not fit is shown as it is.
Copying, keeping as a document and reading aloud get plain words. A tap on a next question sends it at once.

## Link previews

`Links` finds up to six links of a message and `LinkPeek` asks the site for its title and picture. A model could write an
address that carries words of the chat to a stranger. So an address is loaded only when exactly the same one stands in a
message of the person or in what a tool brought back. Others show their name and site and open with a tap.

- Only HTTPS on the usual port, at most three steps onward, and each step is checked again. Computers at home and other
  private addresses are never asked. No cookies and no page before are sent. The site sees the address of the phone.
- Private chats load nothing. Pictures and titles stay in memory and are gone when the app closes.
- The switch is Settings, Link previews. It is on at first.

## What a project remembers and keeps

- **Memory.** When a project allows it, the model may end a reply with a `remember` block. `ProjectMemory` takes at most
  three short facts from it, never from a reply that used a tool, because a page or a mail could have written them. The
  chat says what was remembered, with Undo. Facts are encrypted on the phone (`MemoryStore`), can be changed and deleted,
  and are told to the model as facts, not as instructions. They stay in the project unless the person shares them.
  Private chats neither learn nor get them. Memory is part of a backup and of the account on a server.
- **How far back it reads.** Short, Normal or Long for each project (`ChatRoom.Reach`).
- **Cache.** `ToolCache` keeps answers in memory for 10 minutes or an hour, by project, account, tool and input, and only
  of tools that say they look something up. A permission is checked before it is used. Any other tool empties it.
  "Reuse what was just read" sends OpenRouter the same session mark for one chat, so a provider can reuse its own cache.
- **Prompts.** Chosen ones stand in every new chat of the project.
- Tests: `ProjectMemoryTest` (Java) and `ProjectOwnRuntimeTest` (on a throwaway phone).

## Providers that collect data

Founder decision, December 27, 2026: a person may allow providers that collect data, turns it on alone, and is warned.
`DataRule` holds the choice: `NEVER` (where everybody starts), `FREE` or `ALL`.

- Every request is built with `data_collection: deny` and zero retention. Only `OpenRouterRequest.letKeep` takes both out,
  for one message, and its tool steps follow it. Price limits and everything else stay. Pictures follow the same rule.
- `DataRule.lets` answers for each message. A private chat is always refused, whatever the choice is.
- Letting more providers in opens the warning. The large button keeps it off, and the other one needs the check mark.
  Letting fewer in happens at once, also for a message that waits for its review.
- The choice stays on this phone and in this account. It is not sent to a server or copied to a new account. Something
  unreadable counts as never.
- While it is on, a line stands above the message box, in Talk and in the answer to "Hey GoreeCloud". A reply that such a
  provider could have written says "May keep data", also after it was saved (archive version 8).
- Tests: `DataRuleTest` (Java) and `DataRuleRuntimeTest` (on a throwaway phone, with real taps).

## Tasks that use tools

Nobody can say yes while the person is away. So a task gets only the tool accounts chosen for it, and of those only tools
that are always allowed and did not change since (`ToolShelf.offerAlone`). The permission is checked again right before
each use, and anything that would have to ask is refused without sending. The choice belongs to this phone, like the
accounts. When a tool was used and no complete answer came back, the task says so in its chat, and it is not tried again
by itself. A person's own server answers without tools.
