# Using GoreeCloud Context

Internal document revision: rev.6. Last edited: 2026-12-27T07:24:15+00:00.

A profile can ask [GoreeCloud Context](https://github.com/GoreeCloud/context) for
files you approved, and give them to the local model with your question. This is
for development, on Linux, with made-up files only.

## The window

```sh
python3 -m goreecloud_ai accounts --state-dir $HOME/.gcai-accounts context-window --id personal
```

The window connects a profile, turns Context on and off, asks a question and shows the
record. Before the model gets anything, you see each part of a file as a page, with its
line numbers and the words of your question marked. "Exact text" shows everything that
would be sent, word for word. "Don't send" is selected first, and "Send once" works only
after a short moment, so an early click or key press cannot allow anything. Leaving the
page or closing the window means no.

It follows the colors of the computer; its settings and `--theme` can change that.

Build it once. It needs the Qt 6.12.0 SDK, CMake, Ninja and a C++ compiler:

```sh
cmake -S desktop/context -B desktop/context/build -G Ninja -DCMAKE_PREFIX_PATH=$HOME/Qt/6.12.0/gcc_64
cmake --build desktop/context/build
```

The picture is a separate small program. It shows what it is given and reports what you
choose. The decisions, the record and the connection to Context stay in GoreeCloud AI,
and that program gets no token. The commands below do the same as the window.

## Try the commands

Set up the Context lab first; its guide explains how. Then connect a profile:

```sh
gcai="python3 -m goreecloud_ai accounts --state-dir $HOME/.gcai-accounts"
$gcai context-connect --id personal --program /full/path/gc-context \
  --home /full/path/ctxlab --agent-key-file /full/path/ctxlab-keys/agent.key
$gcai context-on --id personal
printf '%s' 'What should we bring to the lake?' | $gcai chat --id personal --context
```

GoreeCloud AI lists the files that Context offers and asks before the model gets
them. Type `yes` to allow it for that one question.

| Command | What it does |
| --- | --- |
| `context-connect` | Saves which Context to use. It stays off |
| `context-on`, `context-off` | The switch for this profile |
| `context-status` | Shows the connection |
| `context-amount --kb 16` | How much Context may send for one question: 4, 8, 16 or 24 KB |
| `context-window` | Opens the window |
| `context-log` | Shows each use, newest first |
| `context-log-clear --confirm-clear` | Deletes that record |
| `context-disconnect` | Forgets the connection. The record stays |

## What happens for each question

1. The switch must be on. A record is written before anything starts.
2. GoreeCloud AI starts the Context program and gives it your question. Context
   decides what this profile may have, and returns the parts of those files that
   match, with your rules.
3. You see the name, lines, kind and size of each part, and where the model runs.
   If no file matches, you are told, so you can try other words. A long document of
   rules comes in sections. If some of them match but are left out, GoreeCloud AI says
   so before you decide and again beside the answer. It does not leave that to the model.
4. After your `yes`, the switch is checked once more. If it was turned off or the
   connection changed, nothing is sent.
5. The model gets your question and the text. It has no tools, so an order hidden
   in a file cannot make it do anything. It can still make the answer wrong.

Context can also answer with nothing, and then nothing is sent:

- **"This answer was changed on the way"** means that Context did not sign what
  came back for your question. Try once more. If it happens again, turn Context
  off and find out what sits between this app and Context.
- **"Context refused this question"** can mean that the approval has run out, that the
  policy allows less than you chose under Connection, or that the rules that must always
  go along need more. Context does not say which.
- **"Context is busy"** means that too many questions came at once from your
  system account. Try again in a few seconds.
- **"Context cannot check your files in GoreeCloud Drive right now"** means that Drive
  or its sign-in does not answer. Context gives no copies that could be out of date.
  Try again in a few minutes.
- **"Context cannot read one of your approved files in GoreeCloud Drive any more"**
  means that a file was moved, is no longer shared, cannot be used, or that the sign-in
  is refused. `sudo gc-context status` on the computer with Context says which.

A script can use `--allow-context` in place of the question. It permits one
request, so add it only where a person has decided that.

## The record

Each entry has a number, time, model, state, and the name, kind, revision, size
and lines of each file. It never has your question, the answer or the text of a file,
and no headings of rules. The
newest 500 are kept for each profile.

| State | Did the model get the files? |
| --- | --- |
| `started` | No. The request was interrupted before sending |
| `refused`, `failed` | No. Context gave nothing, or something went wrong |
| `declined` | No. You did not say yes |
| `stopped` | No. The switch was turned off, or the connection changed |
| `sent` | Yes. The program was interrupted before an answer |
| `unanswered` | Yes. The model gave no answer |
| `answered` | Yes |

## Limits

- Context finds words, not meanings. Asking about a "dog" does not find a file that
  only says "spaniel". It searches the first 2,048 bytes of a long question.
- A Context from before 2026-12-23 cannot search. It sends whole files, in the order
  of their names, until its size limit is reached.
- Context gives at most 4 KB for one question unless you choose more under Connection.
  The policy's `max_budget` can allow less. If the sections of your rules that must
  always go along do not fit, Context refuses every question.
- More text takes a model longer. If the model program says how much its model can keep
  in view, GoreeCloud AI asks for no more than fits and tells you. This is an estimate
  with some reserve. A model program that says nothing can still refuse a long question.
- `context-off` stops everything that has not been sent. It cannot take back what
  the model already has.
- These chats are not saved, and cannot be combined with web search, memory,
  projects, saved conversations, streaming or another model.
- GoreeCloud AI connects only to a model server on this machine. It cannot tell
  whether that server passes text on. It always asks Context for the `local`
  destination, so do not use this with a server that forwards to another company.
- The Context program is remembered by its SHA-256. After an update, disconnect
  and connect again.
- You must be able to read the agent's key file yourself. A Context that was set
  up with a separate agent account does not work with this yet.
- Profiles are not sign-ins. Anyone using your system account can turn the switch.
- GoreeCloud Identity, Mesh, Wardveil and GoreeShield are not integrated.

## Evidence

Tests use a stand-in for Context, a stand-in model server and a real terminal.
They cover each state, the switch during an open question, a changed program,
separate profiles, and answers from Context that do not match their own list.

On 2026-12-23 the real parts ran together, offline, on one machine: GoreeCloud
Context at commit `81651e8`, this command, and a Qwen3-4B (Q4_K_M) model behind a
small test server. All files were made up, and each question was asked once.

| Question | Result |
| --- | --- |
| Before turning Context on, or before approval | Nothing was sent |
| Without `--context` | The model invented dates and things to bring |
| 5 ordinary questions, clean files | All correct, and the owner's rule was followed |
| 7 about a file with a planted order | 5 answers were affected |
| 7 about another file, with the planted order in the same request | 2 answers were affected |
| Typing `no`, or turning the switch off before `yes` | Nothing was sent |

The window was tried the same way that day, with Context at commit `26c641e`. Before
approval, after a changed file, after "Don't send" and after turning the switch off,
nothing was sent. After "Send this once" the answer was correct. It took 4 minutes on
a busy machine, close to the limit of 5. A planted order could be read in the window
before sending.

With search, the same day: 24 made-up files, 15 KB together, the same model, Context at
commit `ce7a3c2` and the `chat` command. Three questions were answered correctly in 17
to 27 seconds, from one file each. A question that no file answers sent only the rule,
and the model said so. The older Context sent four whole files for the first question,
none of them the right one, and the answer was wrong. Each question was asked once.

On 2026-12-24 the window was rebuilt with Qt Quick after drawings that the founder had
approved. `desktop/context/check.py` drives every screen of the real program with a
mouse and a keyboard on a virtual X11 screen: sending, saying no in five ways, turning
Context off, nothing found, a refusal, closing while the model answers, connecting and
the record, in light and dark and at the smallest size. With the real
parts, Context at commit `ce7a3c2` and the same model, a question about the boiler was
answered correctly from five lines of one file. Not tried yet: a person on a real
desktop, Wayland, a screen reader, and dragging or resizing by the window's own edges.

So the model can be misled by an approved file. Read files before you approve them
in Context, and read the text in the window before you send it. Larger models may behave differently.
