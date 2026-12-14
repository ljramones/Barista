# Barista

*Product concept and architecture, draft 0.1*

Barista is a standalone Java 25 server for running language models on a workstation or a dedicated host. A developer can install a model once, try it in a terminal and use the same running model from an application. An operator can see what is loaded, limit memory use and stop a model without losing the installation.

**Barista decides which work to admit and which models to keep available. ExpressoInference executes that work and decides when the underlying resources are safe to reuse.**

## From a local model to a running service

A developer has a local GGUF file and wants a chat endpoint that works offline. They start Barista in one terminal and use its command-line client in another. These proposed commands illustrate the first release.

| Action | Command |
|---|---|
| Start the local server | `barista serve` |
| Install a model under a short name | `barista import ./model.gguf --as local-8b` |
| Start an interactive conversation | `barista run local-8b` |
| List installed models | `barista list` |
| Inspect models currently in memory | `barista ps` |
| Unload a model after active work ends | `barista stop local-8b` |

The first request loads the model. The CLI and HTTP clients reuse those weights while keeping their conversations separate. A developer who wants direct control can still embed ExpressoInference in a Java application without starting Barista.

## Product scope

Barista has its own repository, releases, configuration and command-line interface. The proposed first deployment runs one server process with ExpressoInference embedded as a Java library. Calls to the engine stay in process. The engine has no dependency on Barista.

The proposed first release runs on one host and keeps one model resident at a time. Operators can install several models. Later, a pull command can download a pinned revision from a model repository such as Hugging Face. Concurrent sessions and multiple resident models depend on engine support.

## Who owns each decision?

Barista owns the service a client sees. ExpressoInference owns the computation, including the model-specific rules needed to reproduce it. When both participate in a task, the public engine interface defines the handoff.

| Concern | Barista | ExpressoInference |
|---|---|---|
| Model identity | Maintains aliases, versions, digests and the local catalog. Pins a revision for each accepted request. | Inspects the artifact, verifies format support and reports model limits. |
| Loading and eviction | Chooses what to load, keep warm, drain or evict. Protects active and queued references. | Maps weights, creates pipelines, returns an opaque model handle and releases device resources. |
| Memory | Sets the host budget, reserves capacity for admitted work and queues or declines excess demand. | Estimates weight, workspace and context costs. Allocates memory and reports actual use or failure. |
| Chat input | Validates messages and options. Selects a permitted, versioned template and applies service defaults. | Renders the selected template, tokenizes the result and validates the exact context length. |
| Scheduling | Chooses the next eligible request, enforces queue limits and tracks deadlines. | Chooses an execution order, chunking and batching that preserve the numerical contract. |
| Session state | Controls ownership, expiry and permission to reuse a session or prefix. | Owns the physical key/value (KV) cache, cache positions, page references and safe reclamation. |
| Generation | Passes resolved settings, streams text, handles slow clients and requests cancellation. | Executes prefill, decoding, sampling, stop rules and detokenization. Reports completion and usage. |
| Diagnostics | Measures queueing, loading, delivery and end-to-end latency. Reports errors to clients. | Reports execution timings, token counts, memory use and typed failure reasons. |

**A practical boundary test.** Changing a queue limit belongs in Barista. Changing a matrix kernel belongs in ExpressoInference or its dependencies. If Barista needs to inspect a GPU buffer to make a decision, the engine should expose the missing information through its public interface.

**Reproducibility.** Barista can issue a record of the model digest, template revision, engine build, numerical mode, seed and effective settings. ExpressoInference supplies the chunking and position details needed for replay. The caller must retain the original input. A request ID alone cannot reproduce an answer.

## The service and engine interfaces

### What clients can rely on

The first HTTP interface targets a documented subset of the OpenAI API. Existing clients can change their base URL to reach Barista. Compatibility applies only to the fields, streaming behaviour and errors covered by the published tests.

| Proposed operation | Behaviour |
|---|---|
| [GET /v1/models](https://developers.openai.com/api/reference/resources/models/methods/list) | Lists installed, supported models visible to the caller. A model need not be in memory to appear here. |
| [POST /v1/chat/completions](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) | Accepts a text conversation and a model name. Returns a complete response or streams text deltas as server-sent events. |
| Local administration | Installs and removes revisions, lists resident models and controls loading, draining and eviction. |
| Health and metrics | Distinguishes a live process from one ready to serve. Reports queue depth, model state, memory, throughput and cancellations. |

For the initial chat interface, clients send the conversation history with each request. The CLI retains its own history for the conversation. Barista releases the request’s engine session when work finishes. Durable conversation storage is outside the first release.

### What Barista needs from ExpressoInference

Barista depends on four groups of operations. ExpressoInference defines the Java signatures and keeps device-specific types private.

| Operation | Handoff |
|---|---|
| Inspect and estimate | Supply a verified local artifact and desired execution settings. Return supported features, context limits and a memory estimate. |
| Load and prepare | Open the selected revision and prepare the messages. Return opaque handles, the exact prompt length and the resolved execution settings. |
| Generate and cancel | Return incremental output and a cancellable request handle. Report one final outcome with token counts and a finish reason. |
| Release and unload | Close a request or model handle. Acknowledge when outstanding work no longer holds its resources. |

Barista checks the engine version and capabilities at startup. It rejects unsupported options before streaming and never silently substitutes a different model, numerical mode or backend.

## Two clients, one model and a disconnect

Two clients request the same unloaded model. The first disconnects partway through a response. The second is waiting. Barista has to protect the second client’s request while the engine finishes work for the first.

### 1. Resolve and admit

Barista checks access, resolves both requests to the same immutable model revision and assigns each a request ID. It checks queue capacity and the engine’s memory estimate. A bounded queue prevents a burst of requests from exhausting host memory.

### 2. Load once

Barista starts one load and lets both requests wait for its result. ExpressoInference opens the weights and reports actual memory use. Barista checks the budget again before starting generation. A failed load returns a clear error to both callers and releases the reservation after cleanup.

### 3. Start the first request

The first release admits one active generation at a time. The engine prepares the prompt and checks that the prompt and output budget fit the context. Barista streams the response through a bounded outbound buffer. A client that falls behind the configured limit triggers cancellation.

### 4. Handle the disconnect

Barista stops delivery and sends a cancellation request. ExpressoInference stops at a safe execution boundary and reports the outcome. Barista keeps the execution slot and memory reservation until the engine acknowledges release. If completion races with cancellation, Barista records one terminal outcome and releases the reservation once.

### 5. Serve the second client

The second request uses the resident weights with a fresh session. The first client’s KV state is inaccessible. Once all work ends, the configured idle policy determines how long Barista keeps the model resident. Unloading leaves the installed file available for the next request.

### Exceptions that affect other requests

**A model is replaced while work is queued.** A new alias target applies to later requests. Barista keeps the old revision available until all requests pinned to it finish or cancel.

**An operator stops a busy model.** Barista blocks new admissions for that model, completes already accepted work and asks the engine to unload. A queued request that expires leaves the queue without starting inference.

**Generation fails after text has reached the client.** Barista ends the stream with a failure indication and records the partial delivery. It never retries a partially delivered answer automatically. If the engine cannot confirm cleanup, Barista withholds the affected capacity.

## Delivery and qualification

### What ships first

The first release should let a developer run a verified local GGUF model, chat from the CLI and use the same service from an existing HTTP client. A loopback listener is the default. Remote access requires explicit configuration, authenticated clients and protected transport. Administrative operations remain local by default.

Barista stages each import, computes a content digest and checks engine compatibility before publishing the catalog entry. For downloads, Barista will check those bytes against an expected digest from a trusted source. Prompt and response text stay out of default logs.

### How we verify the boundary

| Test | Evidence for acceptance |
|---|---|
| Offline installation | Import a supported GGUF, restart offline and generate through both clients. An interrupted import leaves the previous catalog intact. |
| Numerical equivalence | Run the four frozen 4K and 32K captures through the server’s engine adapter in default and fast exact modes. Compare raw logits byte for byte against the direct engine reference. |
| Client equivalence | For identical prepared inputs, seed, chunking, stop rules and engine settings, verify token IDs internally and reconstructed text across streaming and complete responses. |
| Resource ownership | Cancel a running request, expire a queued one and drain a busy model. Verify one release per handle, no reused live memory and no cross-request state leakage. |
| Service overhead | Compare direct and served runs on the same machine. Report startup, model load, queue wait, time to first token, sustained decode and tail latency separately. |

### How the projects evolve

**Phase 5b** is the proposed handoff. ExpressoInference supplies the public execution interface and reference tests. Barista owns the server, client and HTTP compatibility suite. The engine remains usable on its own.

**Phase 7** can expose batching and shared-prefix execution behind capability checks. Barista decides who may share input state. The engine proves that reuse preserves isolation and the promised numerical behaviour.

**Phase 13** can add a GraalVM native distribution alongside the JVM build. Both packages must pass the same service and numerical tests. The initial Java release can ship independently.
