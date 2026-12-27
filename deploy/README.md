# Run the GoreeCloud AI server in a container

Internal document revision: rev.1. Last edited: 2026-12-27T15:40:00+00:00.

This server keeps the accounts of GoreeCloud AI. It has no AI model of its own here; `--engine` and `--model` add one later. It opens no port: a web server on the same computer takes care of encryption and decides who may reach it. Keep it on your private network.

You need Docker Compose, GoreeCloud Identity and a web server that shares the network `goreecloud-ai-ingress`.

1. Make two private folders, one for the data and one for the keys, and the keys themselves:

   ```sh
   S="python3 -m goreecloud_ai server --state-dir DATA"
   $S make-data-key KEYS/data
   $S make-identity-key KEYS/identity > public/ai-api.json   # the public half, for Identity
   ```

2. Let Identity know the app: `identity.py connect ai --keys public`.
3. Write the names from `compose.yaml` into a private `.env` file, then run `docker compose build` and `docker compose up -d`.
4. Let the web server pass requests for your address to `goreecloud-ai-server-1:8480`, only from your private network. Requests can be 64 MB.

**Backup:** `docker compose exec server python -P -m goreecloud_ai server --state-dir /data copy-accounts --data-key /keys/data /data/NEW-FOLDER` makes a complete copy while the server runs. Keep the data key too, in another place. Without it nobody can open the accounts.

**Way back:** `docker compose down` stops it. The apps keep working with their own copies and send what is new once the server is back.
