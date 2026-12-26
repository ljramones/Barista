# Barista

Barista is a Java 25 service in development for running language models locally with ExpressoInference. A developer can import a GGUF model once, try it in a terminal, then point an application at the same running service. The server keeps the model in memory between requests, and each request gets a fresh inference session.

**B9 admission is in local development. B0–B4 hardware qualification is pending.** The CLI and local server are packaged against ExpressoInference 0.2.0 for the B0–B2 raw-text checks. B3 streaming and cancellation await engine 5b-1. Chat awaits 5b-2 with engine Phase 5. [Implementation status](docs/implementation-status.md)

## Build and verify

Use JDK 25 and the Maven wrapper. The B9 branch uses Cupping’s pinned S5 scanner candidate. Install its library in the Maven repository used for the build. The default build runs software tests using isolated temporary stores. The engine build also requires the verified release bundles in the local Maven repository. [B9 build and qualification](docs/gates/B9.md)

```sh
./mvnw clean verify
./mvnw -Pengine clean verify
python3 scripts/package.py
bin/barista --help
```

For runtime configuration, a disposable service walkthrough and the real-engine qualification commands, see the [CLI reference](docs/cli.md) and [engine compatibility table](docs/engine-compatibility.md).

## Target CLI workflow

Start the service in one terminal. It listens on the loopback interface and stays running when a client exits.

```sh
barista serve
```

In a second terminal, import a supported local model and start a chat. After leaving the chat, inspect the service and unload the model.

```sh
barista import ./model.gguf --as local-8b
barista run local-8b
barista ps              # Show the resident model and current activity
barista stop local-8b   # Free memory and keep the installed file
barista list            # Show installed models, including unloaded ones
```

Applications will use the same local HTTP service. The planned OpenAI-compatible subset covers `GET /v1/models`, `POST /v1/completions` and `POST /v1/chat/completions`. Barista-specific operations such as importing a model, inspecting the queue and cancelling a request use `/barista/v1`.

## How serving works

Barista manages the local model catalog, request queue and host memory budget. An import assigns a name to a model identified by its SHA-256 digest. Each accepted request pins a revision, so changing the name’s target while a request waits cannot change which weights it will use.

The first release targets one resident model and one active generation at a time. A bounded queue serves waiting requests in arrival order. Inside the server, ExpressoInference handles prompt rendering, tokenization, sampling and GPU execution. If a client disconnects during generation, Barista requests cancellation and waits for the engine to confirm release before starting the next request.

## Roadmap

| Phase | Planned outcome |
| --- | --- |
| B0–B1 | Verify a direct engine run and build a local model catalog that survives an offline restart. |
| B2 | Return a text completion from the CLI, then serve a second request using the same loaded weights. |
| B3 | Add interactive chat, live streaming, cancellation and receipts recording the model, engine build and effective settings. |
| B4 | Ship the CLI and local server as 1.0 after checking numerical equivalence with direct engine runs, client behaviour and service overhead. |
| B5 | Add an optional desktop client for the same service. |
| B6–B8 | Extend the released service with verified downloads and rollback (B6), concurrent execution (B7), and native packaging and dedicated-host deployment (B8), as their prerequisites are met. |

## Design documents

- Product scope, local workflows and the division of responsibilities between Barista and ExpressoInference. [Approved concept](docs/concepts/Barista-Concept.md)
- Process boundaries, model storage, request lifecycle and HTTP contracts. [Architecture proposal](docs/architecture/Barista-Architecture.md)
- Milestones, engine dependencies and release acceptance criteria. [Phase roadmap](docs/roadmap/Barista-Roadmap.md)
