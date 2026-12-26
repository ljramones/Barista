# Barista CLI and local server preview

This development package targets Java 25 on macOS arm64. Verify the ZIP with `shasum -a 256 -c barista-0.1.0-SNAPSHOT.zip.sha256`, unzip it and use `bin/barista` inside the extracted directory. The real binding targets Apple M4 Max. Hardware qualification is open. See the [compatibility table](engine-compatibility.md) for the pinned runtime and capabilities.

## Local setup

For a disposable run, set `BARISTA_HOME` to a new private directory in both terminals. The default is `~/.barista`. B9 requires a qualified isolated scanner profile for imports and for serving a catalog revision. The M4 Max worker profile is pending. Existing entries without current admission evidence need a fresh protected import. [B9 admission requirements](gates/B9.md)

The engine also needs a measured profile. To produce it, run the repository’s `python3 scripts/qualify-engine.py "$GGUF"` on the qualified M4 Max during a gap between the engine’s timing windows under the shared GPU benchmark lock, then export `BARISTA_MEASURED_PROFILE` with the absolute path to the resulting `model.properties`. Real B1/B2 checks need loopback binding. Use a host terminal outside the sandbox or a sandbox granted that permission. The profile is specific to the host, runtime, context and model measured. Ensure that the memory budget minus the safety reserve covers the profile.

```sh
bin/barista serve
```

In the client terminal:

```sh
bin/barista import "$GGUF" --as local-8b
bin/barista list
printf '%s' 'The largest planet is' | bin/barista run local-8b --raw --seed 401 --max-tokens 32
printf '%s' 'The largest planet is' | bin/barista run local-8b --raw --seed 401 --max-tokens 32 --json
bin/barista ps
bin/barista stop local-8b
bin/barista list
```

The CLI reads the discovery file written by the server. Closing the terminal client leaves the service running. A stop drains requests and unloads weights. `bin/barista rm local-8b --yes` removes an alias. `bin/barista cancel UUID` signals a request. Version 0.2.0 can cancel queued work. An active blocking generation must return before the owner can release its session. Live streaming and active cancellation depend on engine 5b-1. Chat rendering depends on 5b-2 with engine Phase 5. The client supports interactive chat, piped chat and SSE parsing for engines that qualify those operations.

## HTTP

The server binds IPv4 loopback. Read the port from `discovery.json`. An inference token authorizes model listing and completion requests. Catalog mutations, status and metrics require the operator token. Credentials are stored in private files inside the store directory. The service rejects browser origins. This example reads the bearer credential from a file into curl configuration on standard input.

```sh
store=${BARISTA_HOME:-"$HOME/.barista"}
port=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["port"])' "$store/discovery.json")
printf 'header = "Authorization: Bearer %s"\n' "$(cat "$store/inference.token")" |
  curl --config - -sS "http://127.0.0.1:$port/v1/completions" \
    -H 'Content-Type: application/json' \
    -d '{"model":"local-8b","prompt":"The largest planet is","max_tokens":32,"seed":401}'
```

The preview text request accepts a string prompt, model alias, integral seed, positive `max_tokens` and temperature from 0 through 2. Defaults are 401, 32 and 0.7. The response includes one choice, token counts and available preview receipt fields. An optional UUID in `X-Request-ID` identifies a request for cancellation before its response headers arrive. The shared inference credential identifies one local principal.

Local routes use `/barista/v1`. The available operations are `POST /imports?alias=NAME` (body contains file bytes, optional `X-Expected-SHA256`), `GET /models`, `DELETE /models/NAME`, `POST /models/NAME/stop`, `GET /status`, `GET /metrics`, `GET /requests/UUID` and `POST /requests/UUID/cancel`. The application routes are `GET /v1/models`, `POST /v1/completions` and `POST /v1/chat/completions`. Unsupported capabilities produce a typed 400. Other failures include 401/403 (access), 404 (unknown model/request), 409 (drain or duplicate), 413 (size), 429 (queue pressure or deadline), 503 (engine unavailable) and 507 (disk reserve). Error bodies carry a code, message and request ID.

## Limits

| Environment variable | Default | Meaning |
| --- | ---: | --- |
| BARISTA_PORT | 0 | Loopback port, automatically selected at zero |
| BARISTA_MEMORY_MIB / BARISTA_RESERVE_MIB | 16384 / 512 | Host budget and service headroom |
| BARISTA_IMPORT_MIB / BARISTA_DISK_RESERVE_MIB | 8192 / 256 | Maximum upload and minimum remaining storage |
| BARISTA_QUEUE_COUNT / BARISTA_QUEUE_MIB | 8 / 2 | Maximum queued requests and total body bytes |
| BARISTA_CONNECTIONS | 32 | Maximum concurrent connections |
| BARISTA_QUEUE_SECONDS / BARISTA_RUN_SECONDS | 30 / 120 | Queue and execution deadlines |
| BARISTA_IDLE_SECONDS | 300 | Idle time before model unload |

The CLI returns 0 on success, 2 for usage, 3 when the service is unavailable, 4 on request refusal, 5 on execution or delivery failure, and 130 on interruption. Model imports stream from disk. JSON prompts are limited to 256 KiB and clients limit a response to 4 MiB. Keep the original input with its receipt when comparing results.
