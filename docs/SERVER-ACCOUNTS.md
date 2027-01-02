# Accounts on the GoreeCloud AI server

Internal document revision: rev.5. Last edited: 2027-01-02T00:36:41+00:00


The server can keep what a person has in GoreeCloud AI: chats, projects, prompts, files, documents, agents, tasks, tools, settings and what projects remember. A phone then holds a copy to work with, and a lost phone does not mean lost data. A person can also choose to keep everything on one device only; then this part is not used.

**State:** the storage, its interface, the sign-in through GoreeCloud Identity and the Android app's side are built and tested with made-up people. The real Identity does not know this server yet. Nothing is deployed.

## Who is who

- **A person signs in with GoreeCloud Identity.** The server knows them only by the issuer and the fixed number that Identity confirmed, never by a name or an address that an app sends. There is no sign-up here. Whoever runs Identity makes the accounts and says who may use GoreeCloud AI.
- **Identity is asked for every request,** so signing out works at once. When Identity does not answer, the answer is no.
- **An app's access token opens no account,** and a person's sign-in opens nothing else on the server.
- **Every request starts from the person who signed in.** No request can name another account, and the answer does not show whether somebody else has a file.

## What the server can read

Agents and scheduled tasks are meant to work while the phone is off, so the server must be able to read what it keeps. Whoever runs the server could read it too. The app says so before a person chooses.

| Protected against | How |
| --- | --- |
| Somebody who gets the disk or a backup | Each value and each file is locked with AES-256-GCM. Every account has a key of its own. Those keys are locked with the data key, which is kept outside the folder |
| Values that are moved, exchanged or rolled back in the database | Each value opens only for its own account, kind, id and revision. A complete older copy of the whole folder is not noticed this way |
| Half a file | A file counts only when it arrived completely and has the promised SHA-256. On the way back, a damaged one fails and never ends early unnoticed |
| A stolen, forged or foreign sign-in | Only a token of the exact Identity, for this server, from a listed app, for a person and at most five minutes old counts. Identity confirms it each time |
| Guessing which well-known files somebody keeps | Their names on the disk come from a key of that account |

**Still visible on the disk:** the issuer and number of each person, how many things of each kind there are, their ids, sizes and when files were added.

**Keys such as the one for OpenRouter** are saved as `secret`. The server can use and replace them, but tells no app what they are.

**Private chats** are never sent here. That is the app's part.

## Run it

A server can keep accounts without an AI model: leave out `--engine` and `--model`. [deploy/README.md](../deploy/README.md) runs it in a container.

It needs the Python packages [cryptography](https://cryptography.io) (Apache-2.0 or BSD-3-Clause) and [PyJWT](https://pyjwt.readthedocs.io) (MIT). The rest of the server works without them.

```sh
S="python3 -m goreecloud_ai server --state-dir $HOME/.goreecloud-ai-server"
$S make-data-key "$HOME/.goreecloud-ai-data-key"             # keep a copy somewhere else
$S accounts --data-key FILE                                    # who has an account and how much it uses
$S check-accounts --data-key FILE                              # open everything once and find damage
$S copy-accounts --data-key FILE /path/of/a/new/folder         # a complete copy, also while the server runs
$S remove-account --data-key FILE --yes ID                     # there is no way back
```

Then register the server with Identity. `make-identity-key` shows the public half of the key; the private half never leaves this computer:

```sh
$S make-identity-key "$HOME/.goreecloud-ai-identity-key"
$S run … --data-key FILE --identity https://identity.example/realms/family --identity-key FILE
```

The names are fixed: the service `ai-api`, the rights `ai.data.read` and `ai.data.write`, and the app `ai-android`. For an Identity with a certificate of your own authority, add `--identity-authority FILE`. To reach it inside a private network, add `--identity-connect IP:PORT`; its name is still checked. `--room` sets the gigabytes for each account.

**Without the data key nobody can open the accounts.** Keep it apart from the backups, or whoever has a backup can read it.

**To restore,** use the copied folder as `--state-dir` with the same data key. Every app notices that the server went back, reads everything again and sends what the server does not have any more.

## For app developers

**Where to sign in:** `GET /.well-known/oauth-protected-resource` ([RFC 9728](https://www.rfc-editor.org/rfc/rfc9728)) names the Identity of this server under `authorization_servers`, and the two rights. It needs no token, because nobody is signed in yet. It is the only thing that a stranger learns.

Every other request needs `Authorization: Bearer` with the person's access token from Identity. Errors look like those in [SERVER.md](SERVER.md).

| Request | Answer |
| --- | --- |
| `GET /v1/account` | `epoch`, `newest`, `used` and `room` in bytes, `counts` of each kind, and `kinds`, the kinds that this server keeps |
| `GET /v1/account/changes?after=0` | What is new, oldest first: `records`, `next`, `more`, `epoch` |
| `POST /v1/account/changes` | Saves up to 200 changes together, or none of them |
| `POST /v1/account/files/missing` | Of up to 1,000 SHA-256 values in `files`, those that the server does not have |
| `PUT /v1/account/files/<sha256>` | Takes a file of up to 64 MB |
| `GET /v1/account/files/<sha256>` | Gives it back |

A change looks like this:

```json
{"kind": "chat", "id": "c8Yk2", "base": 3, "change": "p1-000042", "value": {"title": "Boat trip"}, "files": []}
```

- **`kind`** is `chat`, `message`, `project`, `prompt`, `document`, `agent`, `task`, `tool`, `setting`, `file`, `secret` or `memory`. A server that does not name `kinds` is older and refuses `memory`, and with it everything sent in the same request. So ask first. Save each message on its own, so that two devices can add to the same chat.
- **`base`** is the revision that the app knew, or 0 for something new. If the server has a newer one, nothing is saved.
- **`change`** is a new random mark for each change. Sending the same request again after a lost answer is then harmless.
- **`value`** is any JSON of up to 1 MB. To delete, send `"deleted": true` instead.
- **`files`** names the files that belong to it. Send them first. A file that nothing uses is removed after a day.

To stay up to date, remember `next` and `epoch`, and ask with `?after=<next>&epoch=<epoch>`. Ask again at once while `more` is true.

| Code | `type` | What the app should do |
| --- | --- | --- |
| 401 | | Ask the person to sign in again. Keep unsent changes |
| 403 | | This app was not given that right |
| 404 | `missing` | Send the file first, or the account was removed |
| 409 | `conflict` | `records` lists what is newer. Read the changes, join them with yours, and send again |
| 410 | `start_again` | Read everything from `after=0`, compare, and send what the server lacks |
| 503 | `sign_in_unavailable` or none | Try again later. Keep unsent changes |
| 507 | `full` | The account is full. Say so |

**In the Android app** `AccountSync` does this work. It reads first, joins what changed in both places and sends the rest. A chat that cannot be read is never taken for a deleted one. When most of an account is suddenly missing on the phone, it stops and asks instead of deleting it on the server. `tests/test_account_sync_with_app.py` runs it against this server. `AccountPhone` connects it to the app's storage and `Keeping` runs it; see *An account kept on a server* in [ANDROID-CONNECTED-CANDIDATE.md](ANDROID-CONNECTED-CANDIDATE.md).

## Limits

64 accounts, 200,000 things and 20 GB for each account. Tests use made-up people and a stand-in for Identity. Not tested yet: a sign-in with the real Identity, a full disk, a power cut on real hardware and many devices over weeks.
