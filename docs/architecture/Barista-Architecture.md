# Barista architecture

*Design proposal 0.1, 14 December 2026. Based on the approved Barista concept.*

[Approved concept](../concepts/Barista-Concept.md) and [phase roadmap](../roadmap/Barista-Roadmap.md)

**Build one local Java 25 service. Ship the CLI first.** The service embeds ExpressoInference and stays alive between commands. The CLI, applications and later desktop UI all use the same HTTP interface. A disconnect triggers cancellation while the service stays available.

```mermaid
flowchart TB
    C["CLI"] --> H["Barista HTTP service"]
    A["Application"] --> H
    U["Desktop UI, later"] --> H
    H --> G["Request coordinator"]
    G --> S["Local model store"]
    G --> O["Engine owner thread"]
    O --> E["ExpressoInference"]
```

## The first release

A user starts `barista serve`, imports a local GGUF and runs a chat from another terminal. Several models can be installed. One is resident and one request executes at a time. A bounded queue absorbs short bursts. A second client can inspect progress or request a cancellation while inference runs. The service also supports text and chat completions from local applications.

## One server across two projects

The aligned roadmaps assign the HTTP server, clients, service tests and B9 model admission to Barista. ExpressoInference supplies the 5b-1 execution capabilities, the 5b-2 renderer, a direct reference and numerical fixtures. Cupping supplies the scanner and supporting qualification evidence. [Barista roadmap](../roadmap/Barista-Roadmap.md) · [ExpressoInference roadmap](https://github.com/ljramones/ExpressoInference/blob/main/docs/roadmap.md) · [Cupping roadmap](https://github.com/ljramones/Cupping/blob/main/docs/roadmap/Cupping-Roadmap.md)

**Dependency direction.** Applications can still embed the engine directly. ExpressoInference has no dependency on Barista. The proposed split needs a corresponding roadmap change in the engine repository.

## 1. Modules and process boundaries

Use a Maven reactor with a Java 25 toolchain. Package one launcher with a client classpath for ordinary commands and a server classpath for `serve`. Only the server opens the engine. A CLI call when the service is down returns a clear startup instruction.

| Module | Owns | Direct Barista dependencies |
|---|---|---|
| `protocol` | Versioned wire records, JSON field names, event types and error codes. | None |
| `client` | HTTP calls, credentials, streaming parser, deadlines and cancellation. | protocol |
| `cli` | Command parsing, terminal history, pipes, display and exit codes. | client, protocol |
| `core` | Domain records, queue, admission, model policy, deadlines and interfaces to storage and inference. | None |
| `store` | Immutable files, durable catalog, import staging and recovery. | core |
| `expresso` | Adapter for the pinned engine artifact, owner thread, capability checks and cleanup. | core |
| `server` | Startup, configuration, authentication, HTTP mapping, diagnostics and wiring. | protocol, core, store, expresso |
| `desktop` later | Screens, local view state and user actions. Separate distribution. | client, protocol |

### Implementation choices

Start with the [JDK HTTP server](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/com/sun/net/httpserver/HttpServer.html), virtual threads for blocking I/O, the JDK HTTP client, Jackson for JSON and picocli for the CLI. Pin versions and test request size limits, stalled writes and disconnects before committing to the transport. If the server cannot bound stalled writers, replace its HTTP adapter. Core logic stays unchanged.

**Build checks.** Reject engine, native runtime or GUI dependencies in the CLI client. Reject HTTP types in core. Only the expresso adapter imports engine classes. Test doubles live in test scope. Production startup fails if the required engine binding is missing.

## 2. The ExpressoInference boundary

The inspected [model implementation](https://github.com/ljramones/ExpressoInference/blob/f4bb9d4826a7387d37b1446885ecc2282fe18636/src/main/java/org/dynamisengine/nn/inference/llama31metal/LlamaModel.java) at revision `f4bb9d4` binds inference and closure to the opening thread. Its session can reserve additional positions with `admit(int)`. Its public `generate` overloads return token arrays. The adapter needs an incremental interface for live delivery and timely cancellation.

These operations define Barista’s internal engine interface. The adapter maps them to each qualified engine build. The operation names are descriptive.

| Operation | Contract with the engine | Evidence needed |
|---|---|---|
| Inspect and estimate | Report supported format, template, limits, numerical modes, residency and peak memory. | Verify public inspection support. A file size alone cannot establish the memory requirement. |
| Open and prepare | Open an immutable revision on the owner thread. Render the selected template, tokenize and return the exact input length. | Verify model opening and tokenizer access now. Qualify metadata-based chat rendering with engine Phase 5. |
| Reserve | Start a fresh session and reserve input plus maximum output positions. | Exercise exact fit, overflow and `KvCapacityException`. No partial generation on refusal. |
| Generate and cancel | Deliver committed output in order, a finish reason, counts, receipt data and a cooperative cancellation path. | Qualify an incremental engine entry point against direct generation. A pending question’s cancellation covers a different operation. |
| Release and unload | Close sessions, then models on the owner thread. Emit confirmation only after safe release. | Verify close, failed close, drain timeout and retry behaviour on the selected build. |

### What stays inside inference

ExpressoInference owns token IDs, rendering, detokenization, sampling, stop matching, numerical mode, chunking, KV pages and GPU work. Barista selects permitted options. It must never implement a second sampler or change the generation loop to obtain streaming. Unsupported capabilities remain disabled and visible in status.

## 3. Installation, identity and residency

**Installation is durable. Residency is temporary.** An alias such as `local-8b` points to a model file identified by its SHA-256 digest and a versioned serving profile. On acceptance, a request pins the digest and profile revision. Changing an alias affects later requests only.

### Model store

One server holds the data directory lock. A single catalog writer checks the expected revision before publishing an alias change. The CLI opens the user’s file and streams the bytes. The server never accepts an arbitrary filesystem path from an HTTP caller.

| Step | Required behaviour |
|---|---|
| Stage | Stream to a new file on the store volume. Enforce byte and free-space limits, compute the digest and check any supplied expected digest. |
| Inspect | Ask the engine to validate the staged artifact. Refuse unknown formats and unsupported profiles. A digest identifies the bytes. Publisher trust requires separate evidence. |
| Publish | Flush the file, publish immutable content by digest, then atomically replace a versioned catalog snapshot. Persist directory changes. Acknowledge only after durable publication. |
| Recover | On restart, validate the catalog and its references. Clean unfinished staging and identify unreferenced files. Keep uncertain files for review. Never infer a new alias from a filename. |
| Retire | Removing an alias does not revoke existing pins. Reclaim a file only after its aliases, queued pins, open handles and pending loads all reach zero. |

### One resident configuration

Key residency by digest, backend, numerical mode and load configuration. The oldest live request determines the next configuration. Reuse a matching model. Otherwise wait for safe release, unload, then load the next model. Keep queue order even when a later request could reuse warm weights.

A stop blocks new admissions for the resolved revision, drains accepted work and unloads it. It then clears the drain flag. A later request may reload the model. Idle expiry follows the same unload path. A queued pin protects the file, so switching models cannot deadlock on a later request for the old one.

## 4. Scheduling, cancellation and failure

One coordinator serializes admission, queue changes, reference counts and terminal outcomes. It dispatches commands to a dedicated platform thread that owns the engine. Handlers and timers send events to the coordinator. Storage workers handle uploads and catalog writes. Only the engine owner opens weights. Dedicated writers deliver responses.

### Request lifecycle

| State | Work and exit condition |
|---|---|
| Queued | Authenticate, validate, pin the revision and reserve queue bytes. Expiry or cancellation here removes the entry and its pin without creating a session. |
| Preparing | Take the only execution slot. Load if needed. Resolve the exact prompt length, validate capacity and reserve with the engine. Reject before committing a response on failure. |
| Running | The owner emits ordered output to a bounded buffer. A separate writer delivers it. A full buffer, deadline or disconnect signals cancellation. |
| Cancelling | Set a thread-safe signal that generation can observe while the owner is busy. ExpressoInference stops at the next step boundary, discards the ahead step and confirms release. Barista retains the slot and reservation until that confirmation. |
| Releasing | Close the session on its owner. Keep the slot and memory reservation until release is confirmed. An uncertain release disables new execution. |
| Closed | Return the slot and pin after release. Track delivery separately so a slow writer cannot hold the slot. Record one outcome for each. |

### A disconnect while a second request waits

Requests A and B pin the same model. A is generating when the terminal closes. The writer stops delivery and signals cancellation through a path independent of the output buffer. B stays queued. A cancellation command waiting behind a blocking generation call would arrive too late, so the signal must also reach the running call. After the engine confirms A’s release, B uses the resident model with a fresh session. If A disconnects during a shared load, the server keeps the load for B.

If completion wins the race, A may have succeeded with interrupted delivery. Preserve both facts. Ignore duplicate terminal events by request ID and execution generation. A failed close retains the reservation, makes readiness false and initiates owner-thread recovery. A drain timeout alone never permits reuse.

## 5. The CLI is the first client

Only `serve` starts a server. Every other command uses the same versioned client available to the later UI. Interactive history stays in the client process. It sends the full conversation on each turn and commits an assistant turn only after successful completion.

| Command | Service operation |
|---|---|
| `barista serve` | Start in the foreground, lock the store and bind loopback. On shutdown, close admission, cancel queued work and drain the owner. |
| `barista import ./model.gguf --as local-8b` | Stream the file to the local import endpoint and print the digest and alias. |
| `barista list` | List installed aliases and revisions, including unloaded models. |
| `barista ps` | Show the resident model, memory, active request, queue depth and last measured rate. |
| `barista run local-8b --raw` | Read a plain prompt from standard input and request a text completion. Useful before chat support lands. |
| `barista run local-8b` | Start interactive chat on a terminal. Accept a single user turn when input comes from a pipe. |
| `barista cancel ID` | Request cancellation of an authorized queued or active request. Repetition is harmless. |
| `barista stop local-8b` | Drain and unload the selected revision. Leave installed files intact. |
| `barista rm local-8b` | Remove the alias after explicit confirmation or `--yes`. Defer physical reclamation until safe. |

### For scripts and interactive sessions

Keep text on stdout and diagnostics on stderr. Use `--json` for one complete machine-readable result. Distinguish success (0), usage (2), service unavailable (3), refusal (4), runtime or delivery error (5) and interruption (130).

Use `--seed` and `--max-tokens` for reproducible runs. Return the effective settings and receipt with `--json`.

Ctrl-C during generation requests cancellation and stops printing. Closing the terminal leaves the daemon running. On a lost connection, report incomplete output. Never resubmit automatically after an uncertain or partially delivered generation.

## 6. HTTP and streaming contracts

Publish the supported fields and examples with each release. The first three routes follow a tested subset of the linked OpenAI interfaces. Local operations use the separate `/barista/v1` namespace.

| Route | Behaviour |
|---|---|
| [GET /v1/models](https://developers.openai.com/api/reference/resources/models/methods/list) | List installed, supported aliases visible to this caller. |
| [POST /v1/completions](https://developers.openai.com/api/reference/resources/completions/methods/create) | Accept one plain string prompt. Return text or incremental text events. |
| [POST /v1/chat/completions](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) | Accept text messages with supported roles. Return an assistant message or ordered content deltas. |
| Local model operations | `POST /imports?alias=…`, `GET /models`, `DELETE /models/{alias}` and `POST /models/{alias}/stop` under the local prefix. |
| Local runtime operations | `GET /status`, `GET /metrics`, `GET /requests/{id}` and `POST /requests/{id}/cancel` under the local prefix. Status includes liveness and readiness. |

### Request and response rules

Require `model`. Support `stream`, `max_tokens`, `temperature`, `top_p`, `stop`, `seed` and `logit_bias` as qualified by the engine. Document `top_k` as an extension. Reject unsupported settings, extra choices or modalities before generation. Return `X-Request-ID` in headers. Include a `barista` receipt in each successful result or its final streaming event.

For cancellation before headers, first-party clients supply a fresh random request ID. Bind it to the authenticated caller and reject duplicates within a bounded retention window. The server assigns IDs for other clients. Report active IDs only to their owner or an operator.

For streaming, flush server-sent events as committed text becomes available. Preserve valid UTF-8 and stop boundaries. End success with a finish reason, usage, receipt and `[DONE]`. On failure after headers, emit a typed error if writable and terminate without a success marker. A client treats an incomplete stream as failed.

Use 400 for invalid settings or context, 401/403 for access failures, 404 for unknown names, 409 for a draining revision, 413 for oversized input, 429 for queue or temporary KV pressure and 503 for unavailable execution. Use 500 for unexpected failures. Return a stable code, message and request ID.

## 7. Operating limits and reproducibility

### Startup and discovery

Start with a private `.barista` directory under the user’s home. Store immutable files by digest, separate from `catalog.json` and the staging area. On first launch, create owner-readable credentials. Publish the effective loopback endpoint and instance ID in a local discovery file only after the store and adapter are ready.

The CLI reads the endpoint and selects the required credential for each operation. Applications receive an inference credential and a base URL ending in `/v1`. The process can be healthy with an empty catalog. An unavailable adapter or uncertain release makes it unready.

### Memory and backpressure

Set an explicit host budget, a safety reserve and bounds on queue count, queued bytes, request size, output bytes, import size and simultaneous connections. Validate those values at startup. Bound the collected response for non-streaming clients as well as the streaming buffer. Limit stalls with read, queue, execution and write deadlines.

For a proposed execution, count the peak of model loading and steady execution, plus live service buffers and headroom. Charge mapped weights, KV and scratch once using consistent engine estimates. Reserve before loading and reconcile with observed use. If the peak cannot fit, decline the request. The engine has the final decision on KV admission.

### Local access and recovery

Bind to loopback. Use separate inference and operator credentials stored with owner-only access. Reject unexpected host headers and browser origins. Keep secrets out of arguments and logs. Limit each request ID to its caller and operators. Apply the [OWASP REST guidance](https://cheatsheetseries.owasp.org/cheatsheets/REST_Security_Cheat_Sheet.html) in endpoint tests. Remote listening stays disabled for the first release.

On shutdown, stop admissions, expire queued requests and give active work a bounded grace period before requesting cancellation. Release on the owner thread. If cleanup remains uncertain, fail closed and report the need for restart. After restart, recover the catalog only. Clients decide whether to retry lost requests.

### What a result records

The engine supplies the contract version, numeric mode, kernel bundle hash, effective sampler settings, seed and execution details needed for replay. Barista adds its own build, engine build, model digest, template revision and effective request settings. Keep request IDs and timings distinct from numerical identity. The caller retains the original input.

Publish queue time, model load, first token, decode rate, delivery time, cancellations, refusals and memory use. Separate startup from warm requests. Use bounded metric labels. Do not retain prompts, output text or unbounded per-request histories by default.

## 8. First integration with the existing engine

The [engine README](https://github.com/ljramones/ExpressoInference/blob/f4bb9d4826a7387d37b1446885ecc2282fe18636/README.md) documents the Maven artifact `org.dynamisengine:expresso-inference` and a 0.2.0 release. The inspected source revision also contains later work. Pin a verified bundle and record the exact deployed build. Keep engine classes behind the adapter.

### The first real request

| Step | Adapter behaviour to prove against the pinned build |
|---|---|
| Open | On the owner thread, open the immutable GGUF with `LlamaModel.open` using a fixed capacity and mode. Evaluate `openGrowing` separately for a bounded KV ceiling. |
| Prepare | Create a new `session()`. For plain text, use `model.tokenizer()` and the same special-token policy as the direct reference. For chat, require a qualified renderer. |
| Reserve | On a fresh session with 4,096 prompt tokens and 128 requested outputs, require at least 4,224 positions. Use `admit(4224)` where qualified. A 4,096-position model cannot take this request. |
| Generate | For the first preview, invoke `session.generate` once. Compare raw token IDs before hiding an end token from displayed text. Record the engine’s count separately from visible characters. |
| Release | Close the session on the owner thread. Check `kvUsage()` against the idle baseline. Keep the model open until stop, switch, shutdown or idle expiry. |

### When an engine operation is missing

If a build lacks public inspection or memory estimation, restrict the preview to the exact qualified digest and a measured, conservative launch profile. Reject other imports on that build. Record the missing operation against ExpressoInference and qualify it before widening support.

### What counts as live output

Call a token committed only after the engine has accepted it for this request. A speculative candidate must never reach a client. Publish text when the detokenizer has a valid segment and the engine can rule out a pending stop sequence. ExpressoInference owns the ahead step and discards it on cancellation. Barista receives only committed output.

The scripted adapter can simulate streaming for client tests. The release test requires committed deltas from the real engine and verifies cancellation before natural completion. Sending a completed array in small pieces fails this test.
