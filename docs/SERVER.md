# The GoreeCloud AI server

Internal document revision: rev.5. Last edited: 2027-01-01T20:09:50+00:00.

The server lets your own apps use the AI model on your computer, also from other devices. You host it yourself, and each app gets its own access token. It is in development and not deployed anywhere.

## Start it

You need Linux, Python 3.12 and a model program on the same computer that speaks the OpenAI chat format and asks for a token, such as llama.cpp.

1. Give each app access. The token is shown once:

   ```sh
   python3 -m goreecloud_ai server --state-dir "$HOME/.goreecloud-ai-server" add-app "My phone"
   ```

   Add `--days 30` to end the access by itself.

2. Put the token of the model program in the protected environment variable `GCAI_ENGINE_TOKEN`, then start the server:

   ```sh
   python3 -m goreecloud_ai server --state-dir "$HOME/.goreecloud-ai-server" run \
     --listen 192.0.2.10:8480 --certificate cert.pem --private-key key.pem \
     --engine http://127.0.0.1:8080 --model local-model
   ```

3. In the app, enter the server's address, such as `https://ai.example:8480`, and the token.

Without a certificate, the server accepts connections from the same computer only. That also suits a web server in front of it that takes care of encryption. Repeat `--model` to offer more models; the first is the default. With one model you can choose any name. With more, use the names that the model program gives them, or the server cannot say how much each can keep in view. `--answers` sets how many answers it gives at the same time (2 unless you change it). Restart the server after you renew the certificate.

`apps` lists who has access and the day each app was last used. `remove-app "My phone"` ends access at once. An answer that is being read stops within about five seconds.

## For app developers

Every request needs `Authorization: Bearer <token>`. The paths and the chat format match OpenRouter and OpenAI, so an app can use the same code for all of them.

| Request | Answer |
| --- | --- |
| `GET /v1/key` | Tests the connection: `{"data": {"service": "goreecloud-ai", "api": 1, "label": "My phone", "expires_at": null}}` |
| `GET /v1/models` | `{"object": "list", "data": [{"id": "local-model", "object": "model", "context_length": 32768}]}` |
| `GET /v1/status` | `{"data": {"memory": {"state": "ok", "available_percent": 46}}}` |
| `POST /v1/chat/completions` | An answer. With `"stream": true` it arrives in pieces |

A chat request may contain only:

- `messages`: 1 to 256, each with a `role` and text in `content`. Roles are `user` and `assistant`, and `system` for the first message. The last one is from the user.
- `model`: one from the list. Without it, the first one is used.
- `stream`: true or false.
- `max_tokens`: 1 to 131072.

Anything else is refused, so an app never believes that a setting worked when it did not. A request may be up to 512 KB.

- **`finish_reason`** is `stop`, or `length` when the answer reached `max_tokens`.
- **A stream is complete only when `[DONE]` arrives.** Lines that start with `:` only keep the connection open while the model thinks. After the stream has started, an error arrives as `data: {"error": …}`, without `[DONE]`.
- **Thinking:** when a model thinks first, only its answer is passed on. That can take minutes on a slow computer, so ask for a stream. It sends a sign of life every five seconds, and a request without a stream may time out.
- **Room:** a model can keep only so much of a conversation in view, counted in tokens. `context_length` says how much, or null when the model program does not say. An answer has `usage` with `prompt_tokens`, `completion_tokens` and `total_tokens`; in a stream it is in the last piece before `[DONE]`. The conversation is `total_tokens` out of `context_length` full. A model's thinking counts as part of its answer, but not in the next question, so the number can go down again. Without `usage`, show nothing rather than a guess.
- **Memory:** `state` is `ok`, `low` (under 10% free), `critical` (under 5%) or `unknown`. It is about the whole computer, because long conversations and large models need memory there.
- **To stop an answer,** close the connection. The model program is then told to stop too.

| Code | Meaning | What the app should do |
| --- | --- | --- |
| 400 with `"type": "context_full"` | The conversation is longer than the model can read. `used` and `size` say by how much | Leave out the oldest messages, or suggest a new chat. Say so |
| 400, 411, 413, 415 | The request is not supported | Fix the app |
| 401 | The token is wrong, expired or removed | Ask the person for a new one |
| 404 | That model or address does not exist | Get the list of models again |
| 502 | The model did not finish | Tell the person. Do not try another service |
| 503 with `"type": "model_loading"` | The model program is still loading its model. `context_length` is null until then | Say so, and try again after the seconds in `Retry-After` |
| 503 | The server is busy | Try again after the seconds in `Retry-After` |

Every error looks like `{"error": {"code": 401, "message": "…"}}`.

## Security

- **Access:** a token is 256 random bits. The server keeps only its SHA-256 digest, in a private folder. Without a valid token, every address gives the same refusal. There is no sign-up and no shared token.
- **Privacy:** questions, answers, tokens and network addresses are never logged or kept. The list of apps holds a name, dates and the day of last use. The model program may keep its own records.
- **No detours:** a question goes only to the model program on the same computer. Nothing falls back to a cloud service.
- **Limits:** 64 connections at a time, 20 seconds for a request to arrive, and TLS 1.2 or later. Someone who can reach the server can still use up its connections, so keep it on your private network.
- **What a token does not do:** it opens only the four requests above. It is not a sign-in for a person. What a person keeps on the server is separate, see [SERVER-ACCOUNTS.md](SERVER-ACCOUNTS.md).
- **The same operating-system user** can read the folder and the server's memory. Run it as a user of its own.
