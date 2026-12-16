# Barista implementation commission

**Assignment for the local Codex development session**  
**Repository** [ljramones/Barista](https://github.com/ljramones/Barista)  
**Scope** B0 through B4, CLI and local server  
**Product owner** Larry Mitchell

## 1. Take ownership of the build

You are the implementation lead for Barista. Build, test, document and package a working Java 25 server with ExpressoInference embedded in-process. Deliver a command-line client that uses the same service as local applications. Work through B0–B4 continuously, including integration, debugging and release qualification.

Begin implementation in this session. After a short initial assessment, make the first changes and run the build. Continue across phase boundaries without routine approval requests. Keep a running record that lets a successor resume at the next unfinished test if the session changes.

The development target is a local release candidate. Larry retains final acceptance, merge and publication decisions. Prepare local commits and release artifacts. Leave remote pushes, pull requests, tags, releases and deployment to separate authorization.

## 2. Read before changing code

1. Confirm the working directory, repository identity, current branch, HEAD and worktree status. Read applicable project instructions. Preserve the existing design documents, unrelated changes and local setup. Use a dedicated local implementation branch from the committed Barista baseline unless already on an appropriate working branch.
2. Read these three committed documents in full, in order.

   - `docs/Barista-Concept.md`
   - `docs/Barista-Architecture.md`
   - `docs/Barista-Roadmap.md`

   Resolve renamed copies under `docs/` if necessary. The Word files are review copies. Use the committed Markdown for implementation.
3. Treat the approved concept as the product boundary, the architecture as the implementation baseline and the roadmap as the phase and acceptance checklist. Record the baseline commit and any material differences from this commission. Follow Larry’s latest explicit decisions.
4. Inspect the available JDK, build tools, existing engine bundles, local ExpressoInference checkout, supported hardware, model configuration and reference fixtures. Use the actual installed public API as evidence. A method on a development branch may be absent from the installed artifact.

Report the starting revision, available dependencies and first implementation steps briefly. Proceed directly to B0. Resolve routine choices yourself and record significant decisions with their rationale.

## 3. Protect the project boundaries

**Barista owns** the CLI, client library, local HTTP service, model catalog, installation, residency policy, admission, queue, deadlines, cancellation requests, delivery, authentication, observability and distribution.

**ExpressoInference owns** weight interpretation, rendering, tokenization, sampling, stop handling, detokenization, numerical behaviour, memory allocation, KV pages, GPU scheduling and safe release. Bind to its public API through one adapter. Keep the engine independently embeddable.

Follow the aligned roadmaps for cross-repository ownership. Barista implements B9, including the admission adapter and recovery. Cupping supplies the scanner and supporting qualification evidence. Build the server in Barista and integrate the EI 5b-1 and 5b-2 capabilities as specified in the roadmap. Inspect sibling repositories read-only. Record any required upstream change with the smallest public contract and a failing or pending test. Leave changes to the engine roadmap, engine code, dependencies and frozen captures to the corresponding project owner.

For this commission, defer B5–B8. Keep the shared client usable by a later UI. Exclude GUI work, remote model downloads, batched execution, cross-request prefix sharing, native packaging, remote listeners and external routing integrations. Do not add alternate inference engines or a second inference implementation.

## 4. Execute the phases

### B0 — Build and verify the engine boundary

- Create the Java 25 Maven reactor and wrapper using the seven initial modules in architecture section 1. Enforce dependency boundaries. Keep engine and native dependencies out of the ordinary CLI classpath.
- Provide a repeatable software-only verification command and a separate, explicit real-engine qualification command. Pin dependencies. Document how to obtain and verify the required engine bundles.
- Produce `docs/engine-compatibility.md`. For each operation in architecture sections 2 and 8, record artifact version and digest, public symbol, thread requirements, test evidence, gap and owning project. Include inspection, memory estimation, admission, chat, incremental generation, cancellation, receipts and release.
- Build a test-only scripted engine with controllable output and faults. Keep it out of production packages. Never fall back to it at runtime. Production startup must fail clearly when the engine binding is absent.
- Establish a direct engine reference on the qualified M4 Max with the approved Llama 3.1 8B Instruct Q4_K_M GGUF. Verify a fixed seed, exact token IDs, owner-thread enforcement, KV refusal and cleanup. Preserve evidence of which build and model ran.

**Exit evidence.** Check in a minimal direct-generation example and its invocation. Demonstrate a clean software build and separately record the real-engine result. If hardware is occupied or unavailable, continue all independent work while the real-engine check stays open.

### B1 — Serve and manage local models

Implement `serve`, `ps`, `import`, `list` and `rm`. Prove daemon discovery, exclusive store ownership, separate inference and operator permissions, readiness, shutdown and offline restart. Keep the listener on loopback. Use isolated temporary stores in tests. Never remove the source GGUF or operate on the user’s real catalog during destructive tests.

Stream imports from the client. Enforce size and disk limits, verify content, publish immutable files by digest and atomically update the catalog. Pin accepted requests to a revision. Prove interrupted replacement, alias changes, corrupt files, disk exhaustion and delayed file reclamation. When inspection is missing, apply only the measured, exact-digest preview exception in architecture section 8.

**Exit evidence.** A supported import survives restart. A failed replacement preserves the prior revision. A second daemon cannot take over the store.

### B2 — Deliver the first real CLI inference

Prioritize a usable path through the packaged launcher, HTTP client, service, adapter and real engine. Implement `GET /v1/models`, non-streaming `POST /v1/completions`, `run --raw` and `stop`. Use one resident configuration, one active generation, a bounded FIFO queue and one fresh session per request.

The model-opening platform thread owns generation and closure. Keep network writes separate. Account for the full prompt and output budget. Keep the slot and memory reservation until safe release. Test delayed closure, failure, queue expiry, model switching and drain.

Use this acceptance sequence with a disposable configuration. Set `GGUF` to the verified model’s absolute path. Start `barista serve` in the foreground, then run the following in a second terminal.

```sh
barista import "$GGUF" --as local-8b
barista list
printf '%s' 'The largest planet is' | barista run local-8b --raw --seed 401
printf '%s' 'The largest planet is' | barista run local-8b --raw --seed 401
barista ps
barista stop local-8b
barista list
```

**Exit evidence.** Match both generations to the direct reference using identical input preparation and settings. Prove one model load, two independent sessions, confirmed cleanup and an installed model after unload. Preserve this runnable preview when later capabilities are unavailable.

### B3 — Complete chat, streaming and cancellation

Implement `POST /v1/chat/completions`, text and chat streaming, complete responses, interactive and piped chat, `cancel`, Ctrl-C, usage, reproducibility receipts, metrics and the remaining local operations in architecture sections 5–7. Document supported parameters and typed errors. Exercise an independent OpenAI-compatible client against loopback.

Prove live committed text arrives before generation finishes. Compare assembled text, token IDs, usage and finish reasons. Exercise UTF-8 and stop boundaries, queued cancellation, disconnect during prefill, mid-decode cancellation, a stalled reader and final-token races. Support cancellation while the owner is busy. Test the transport early and replace the HTTP adapter if necessary to bound stalled writers.

**Required two-client test.** A and B request the same unloaded revision. A disconnects during generation. B stays queued until A’s session release is confirmed. B then uses the same resident weights with fresh KV state. Verify no output crosses sessions, no double release occurs and a failed close prevents reuse. Record execution and delivery outcomes separately.

**Exit evidence.** Use real engine output for live streaming and cancellation qualification. Splitting a completed token array into events, cancelling only the HTTP writer or simulating release cannot pass B3.

### B4 — Package and qualify the release candidate

Build a clean, versioned JVM distribution with checksums, launcher, README, configuration and CLI references, examples, engine compatibility table and known limitations. Run it outside the source tree. Exclude credentials, model files, reference captures and scripted engine code.

Run every B4 gate in the committed roadmap against the candidate. Record each result separately.

| Gate | Required proof |
|---|---|
| Q1 | Clean installation, offline restart, both clients and recovery from a broken import. |
| Q2 | All four frozen captures at 4K and 32K in default and fast exact modes match byte for byte through the adapter. Keep raw logits internal. |
| Q3 | Direct, CLI, HTTP, streaming and complete results agree under matched inputs and effective settings. |
| Q4 | Cancellation, overload, faults and recovery preserve isolation, pins and single release. |
| Q5 | Local binding, credentials, authorization, request limits and redacted logs work under positive and negative tests. |
| Q6 | Matched real-engine and served performance, raw paired observations and the recorded assessment below. |

**Performance protocol.** Larry Mitchell approved the registered Q6 criterion on 16 December 2026. Both depths must achieve a median paired served/direct decode throughput ratio ≥ 0.98. Run at least six interleaved, unprofiled pairs per depth using the same incremental path and a fixed-seed 128-token fixture. Compute the median of the per-pair served rate divided by the matching direct rate, separately at each depth. Count engine tokens. Measure direct `generate()` separately. Report cold and warm behaviour, queue time, load time, first token, sustained delivery, tail latency and slow-run frequency. Retain slow runs in the primary results. Do not change the target after seeing results.

Respect the existing hardware benchmark lock and other engine work. Never interrupt an active timing campaign or alter machine-wide settings to obtain a run. Continue independent tests and return to hardware work when available.

## 5. Handle dependencies without stalling development

When an engine capability is absent, verify the gap against the pinned artifact and check for an already available qualified build. Record the affected test, observed behaviour, smallest upstream request and exact command to recheck. Provide a clear unsupported-capability response. Complete service-side implementation and tests using the isolated scripted adapter wherever possible.

If B2 passes, keep the preview usable while B3 is pending. Build and test the independent B4 packaging and qualification work. Never replace missing engine functionality with copied internals, guessed tokenization, fabricated receipts, changed reference data or silent substitutions.

Pause only the affected work for a genuine dependency, destructive action or decision outside this commission. Continue everything else. If nothing useful remains, report the precise blocker and a ready-to-run resumption command. Do not wait indefinitely for another project. Keep the main task within this session and leave a resumable checkpoint if a dependency outlasts it.

## 6. Leave a maintainable repository

- Make focused local commits at coherent milestones. Review diffs and run relevant tests before each checkpoint. Protect existing user work. Keep weights, secrets, private prompts, large traces and build products outside Git.
- Maintain `docs/gates/` with concise phase reports. Include the tested revision, dependencies, commands, test counts, failures, skipped checks, hardware status and evidence locations. Distinguish real-engine evidence from scripted tests.
- Maintain `docs/implementation-status.md` with the current phase, last verified revision, runnable commands, open engine dependencies and the next concrete task. Refresh it before a handoff. On resumption, reconcile it against the actual worktree and continue.
- Report meaningful milestones and blockers concisely. Do not stop at a plan, scaffold, initial compatibility report or successful mock run. Address failures and repeat affected checks.

## 7. Finish with a demonstration

Return the candidate revision, what works today, exact commands to build and run it, a real CLI and HTTP example where supported, the Q1–Q6 results, artifact location and checksums, remaining limitations and any decisions Larry needs to make.

Use **ready for owner review** only when the required evidence is complete. Otherwise state the highest demonstrated milestone and name every open qualification item. Keep release approval separate from implementation completion.

**Start now. Read the repository documents, verify the engine boundary and build Barista.**
