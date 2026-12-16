# Barista phase roadmap

*Delivery proposal 0.1, 14 December 2026. Cross-project dependencies updated 16 December 2026.*

[Approved concept](../concepts/Barista-Concept.md) and [architecture](../architecture/Barista-Architecture.md)

**The first release is a working CLI and local server.** Start with one real GGUF and prove a complete text request before generalizing. Ship chat, streaming and management at the command line. Begin the graphical application after the CLI release passes its tests.

## Delivery sequence

| Phase | Result a user can verify | Dependency |
|---|---|---|
| B0 | A clean build and a direct engine reference run. | Java 25 and a pinned engine build |
| B1 | An offline catalog that survives a restart. | B0 interfaces |
| B9 (admission) | Protected imports and a current decision for each intended use. | B1 catalog and Cupping S0–S4 evidence. Exercise S5.3–S5.4 before B4 qualification. |
| B2 | A real text completion from a terminal, then a second request reusing the same model. | B1 and real engine |
| B3 | Live chat and text streaming, cancellation and reproducibility receipts. | B2, engine 5b-1 for streaming and cancellation, and engine 5b-2 with Phase 5 for chat rendering |
| B4 | **CLI and local server release 1.0.** Verified distribution, numerical equivalence and service performance. | B3 and the B9 admission checks for the release profile |
| B5 | Optional desktop UI for the same running service. | Released B4 |
| B6 | Verified downloads, updates and rollback. | B4 store and client |
| B7 | Concurrent requests and controlled prefix reuse. | B4 and qualified engine Phase 7 |
| B8 | Native and dedicated-host deployment options. | B4 plus relevant engine and platform support |

B0 through B4 form the first release. B9 identifies the admission work scheduled alongside B2 and B3 after B1. B5 is the next product milestone. B6 through B8 are independent extensions once their prerequisites hold. A delayed engine feature should hold only the work that requires it.

**Phase numbering.** B numbers belong to Barista. Engine phases retain their own numbering. No Barista milestone requires a change to the numerical contract, GPU kernels or Phase 3 performance targets.

## B0 and B1. Establish the service and catalog

### B0. Prove the boundary

**B0.1 Build.** Create the Maven reactor, wrapper and Java 25 checks. Add dependency tests and separate CPU-only and hardware test commands. Keep the real engine dependency in the adapter. Document how to install verified engine bundles and run the packaged client.

**B0.2 Inspect.** Record the chosen artifact coordinates, hashes, source revision and runtime requirements. Compare the actual public API with architecture section 2. For each operation record the symbol and its test, or an explicit gap and its owner. Do not infer a release API from the development branch.

**B0.3 Prove.** Run a direct, fixed-seed generation on the qualified M4 Max with the agreed Llama 3.1 8B Instruct Q4_K_M file. Capture input identity, token IDs, effective mode and close behaviour. Exercise owner-thread enforcement and a KV refusal. Build a scripted test engine that can delay release, fail a load and emit partial output.

**Exit.** A clean checkout builds without a GPU in test mode. A separate hardware report proves the direct reference run. The software tests can advance B1 while hardware evidence is pending. Record that distinction.

### B1. Run the service offline

**B1.1 Start.** Implement `serve`, local credentials, instance lock, readiness, graceful shutdown, client connection and `ps`. A second daemon using the same directory exits safely.

**B1.2 Install.** Implement `import`, `list` and `rm`. Add staged storage, engine inspection, catalog replacement, alias revisions, reference pins and startup recovery. Restrict real imports to qualified artifacts. Keep test fixtures out of the live catalog. If inspection is missing, use the qualified digest restriction in architecture section 8.

**Exit.** Import a supported file, restart with networking disabled except loopback and recover the same digest. Interrupt a replacement before and after publication. Each restart must expose a complete old or new catalog. Reject corrupted input, insufficient disk space, unauthorized updates and path traversal. A pinned revision survives an alias change.

### Evidence to preserve

Keep a small report per phase under `docs/gates/` with exact revisions, commands, pass and fail counts, skipped hardware cells, known limitations and remaining engine gaps. A hardware test that could not run remains open. Keep large captures outside Git and reference them by digest.

## B9. Protect model imports before B4

The aligned roadmaps govern cross-repository ownership. Barista owns B9 implementation, including the admission adapter and its recovery tests. Assign one Barista session to edit it. Cupping supplies the S0 report contract and small labelled reports with expected consumer outcomes, qualifies the evidence in S1–S4 and delivers the pinned scanner at S5. S5.3 and S5.4 track this same Barista change. [Cupping roadmap](https://github.com/ljramones/Cupping/blob/main/docs/roadmap/Cupping-Roadmap.md)

1. **Stage and decide (S5.3).** Protect the staged bytes, retain the qualified-digest restriction, and validate the isolated worker’s report against the digest, required checks and intended use. Hold imports with missing required evidence and quarantine review findings. Only eligible bytes reach EI for independent validation. Atomically publish the alias, revision and admission receipt after inspection succeeds.
2. **Recover and reassess (S5.4).** Interrupt a replacement before and after publication, restart offline, and verify the previous or new revision and receipt agree. Reassess legacy entries and check current policy for the pinned revision before serving queued requests or reusing resident weights. Run the same cases through CLI and HTTP.
3. **Exercise the repacked-weight cache when available.** Test a valid hit, a stale kernel version and a damaged entry. EI must reject or rebuild invalid data. Revoke eligibility with a valid warm entry and verify Barista refuses use before loading. Cupping’s report identifies only the scanned GGUF bytes.

## B2 and B3. From text completion to chat

### B2. A usable terminal preview

**B2.1 Execute.** Implement the engine owner, a bounded first-in, first-out queue and a single execution slot. Use a fresh session per request. Add residency reuse, safe switching, idle expiry, drain, explicit `stop` and memory refusal. Store the model file independently of its residency.

**B2.2 Connect.** Support model listing and non-streaming text completions. Start `barista serve` in one terminal. In another, run `barista import ./model.gguf --as local-8b`. Pipe a short prompt twice to `barista run local-8b --raw --seed 401`. Inspect `ps` and stop the model.

**Exit.** Real token IDs match the direct reference. Two requests share one load and use separate sessions. Stop unloads without deleting the file. Under the scripted engine, run A, B, A across two model revisions without reordering. A delayed release must hold the next request. This preview may wait for a blocking generation call to return on disconnect.

### B3. Complete the Phase 5b service

**B3.1 Chat.** Use the qualified engine renderer and tokenizer. Add interactive turns and piped chat. Check exact context length, permitted parameters, stop sequences, usage and receipt fields. Run a third-party client against the published subset.

Use one GGUF with a reviewed default and an unreviewed named template. Cupping S2 inventories both and compares their exact bytes to reviewed references. Barista checks the requested use. EI 5b-2 must demonstrate explicit selection of the approved template under restricted renderer operations and return exact input IDs, their count, template digest and renderer version. Exercise a request for the unreviewed name and verify it cannot render. Withhold the affected capability if selection or restrictions cannot be verified, even when the prompt IDs match.

**B3.2 Stream.** Add incremental output for text and chat, bounded delivery, Ctrl-C, explicit cancellation and disconnect handling. Test cancellation while queued, during prefill, while decoding and on the last output. Verify behaviour when a stop string or UTF-8 character crosses token boundaries.

**B3.3 Transport proof.** Disconnect before the first byte during prefill. During decode, test both a disconnect and a reader that stalls after one event. Measure time from detected loss to engine acknowledgement. Exercise the deadline if the transport misses a disconnect. Keep reserved capacity unavailable until release is confirmed. Test explicitly cancelled requests separately from passive disconnects. With speculative decoding active, verify that a slow reader receives only committed output and that the next session waits for confirmed release.

**Exit.** Observe content before generation completes, then compare the reconstructed result against non-streaming and direct execution. A stalled client cannot block the owner. Demonstrate actual recovery of session pages after disconnect and safe admission of the next request. Block the milestone if the engine cannot observe cancellation while generation is running.

**Hardware qualification.** The implementation branch records 23 software tests passing in each build profile. Live inference, real transport and release acceptance remain open. Run B0–B2 on the approved M4 Max with EI 0.2.0, holding the shared GPU lock between engine timing windows. Enable loopback for B1/B2. Compare 0.3.0 as a separate candidate and change the adapter pin only after its compatibility checks pass. [Implementation status](https://github.com/ljramones/Barista/blob/implementation/b0-b4/docs/implementation-status.md)

Test B3 capabilities as their bundles arrive. EI 5b-1 follows Phase 4 and its serving prerequisites. It supplies committed delivery, cancellation, finish reason, replay evidence, inspection, discovery and confirmed release. Phase 5 can overlap Phase 4 and supplies chat with 5b-2. Closing B3 requires both. The engine’s projected dates do not set a B4 release date. [EI roadmap](https://github.com/ljramones/ExpressoInference/blob/main/docs/roadmap.md)

## B4. Qualify and ship the CLI

Publish a versioned JVM distribution with checksums, configuration reference, CLI help, HTTP examples, limits and a tested engine compatibility table. Exercise it outside the build tree on a clean host with the supported runtime. No UI toolkit, downloaded weights or build-time test engine belongs in this package.

### Release evidence

| Test | Pass condition |
|---|---|
| Q1. Installation | Install, import, restart offline, chat, list, stop and remove. A broken import preserves the previous alias and file. |
| Q2. Numerical contract | Run the engine’s four frozen logit captures through the adapter at 4K and 32K in default and fast exact modes. Zero byte differences. No public logit endpoint is required. |
| Q3. Client parity | Given identical prepared input, seed, effective settings and chunking, compare token IDs internally, text, finish reason and usage across direct, CLI and HTTP runs. Check streaming and complete results. |
| Q4. Isolation | Force cancellation races, writer stalls, overflow, load failure and delayed or failed close. Verify one final result per request and no early reuse, leaked pins or cross-session output. |
| Q5. Local controls | Test credentials, visibility, size limits, invalid options, bind address and log redaction. Reject operator calls made with an inference credential. |
| Q6. Performance | Pass when the median served/direct decode throughput ratio is ≥ 0.98 at 4K and ≥ 0.98 at 32K under the registered protocol. Retain raw paired observations. |

Use one pinned scanner candidate, Barista build and EI bundle for joint B4/S6 checks. Link the canonical scan report, Barista admission decision and EI generation receipt by digest or stable ID. Record all three builds, GGUF SHA-256, scanner rules and profile, tokenizer, selected template, renderer and policy versions. Reference the same evidence from both projects. Record separate decisions for standalone scanner distribution, service admission and EI compatibility. The scanner can qualify on CPU while a service or hardware check is open.

On compatible builds, run the direct reference, raw service comparison, streaming and cancellation, four frozen captures, then paired Q6. Record scan, import, startup and resident reuse costs separately. [B4 gate record](https://github.com/ljramones/Barista/blob/implementation/b0-b4/docs/gates/B4.md)

### Approved Q6 acceptance criterion

Larry Mitchell approved Q6 on 16 December 2026. For each matched pair, divide served decode throughput by direct decode throughput. Compute the median of those ratios separately at 4K and 32K. Both medians must reach 0.98. Interleave at least six unprofiled pairs per depth with the same build, model, settings, token counts and incremental engine path. Measure direct `generate` separately to expose any cost of switching to streaming.

Use a fixed-seed fixture that yields 128 tokens. Compare first-to-last text delivery at the incremental callback and the loopback reader. Require matching token IDs and text. Count tokens from the engine, never from event counts. Flag delayed or buffered streams against the engine timeline.

Report time to first token, end-to-end latency, queue wait, cold versus resident loads, client delivery rate and slow-run frequency alongside throughput. Keep slow runs in the primary result. The engine’s own speed targets stay separate.

## B5. Add the graphical client

Begin after the CLI and server release. The proposed first UI is a separately packaged JavaFX desktop application, initially qualified on the same Mac. It uses the shared Java client. A desktop client lets the project reuse authentication, stream parsing and cancellation, and keeps the server useful on a machine without a display.

| View | User actions | Server data |
|---|---|---|
| Models | Import a local file, inspect a revision, choose a model, unload or remove it. | Catalog, active pins, load and drain state |
| Chat | Start a conversation, stream output, stop generation, inspect settings and copy a receipt. | The same chat response and cancellation result used by the CLI |
| Activity | See the queue, active model, memory and observed rates. Cancel an authorized request. | Bounded status, request and metrics responses |

**B5.1 Connect.** Show service availability and version compatibility. If the server is down, explain how to start it. Use no direct access to the store or engine. Show the distinction between an installed and a resident model.

**B5.2 Interact.** Keep network calls off the UI thread. Preserve partial text on interruption, distinguish an interrupted response from success and avoid duplicate generation on reconnect. Support keyboard-only navigation and sensible focus after cancellation.

**Exit.** Start the service once. Import with the CLI, run from the UI, observe the same request in the CLI and cancel it there. Verify exactly one release. Close the UI, complete another CLI request and confirm that the service remains available. Compare a fixed-seed answer and receipt with B4’s fixtures.

## B6. Acquire and update models

Add `pull` for a pinned revision from a supported source. Show provenance, expected size and disk requirements. Verify a trusted digest before publication and reuse the B9 import transaction. Apply the same eligibility checks to downloaded, updated and rolled-back revisions. A failed or interrupted download must leave the old alias usable. Roll back by selecting the retained revision. Test offline reuse and updates during active generation.

## B7. Add concurrent execution

**Prerequisite.** ExpressoInference Phase 7 must qualify the relevant model, numerical mode and batching configuration. Keep serial execution available as the reference.

**B7.1 Admission.** Recheck eligibility for each pinned revision before service and keep scans outside batch execution. Barista chooses eligible requests, limits, deadlines and fairness. ExpressoInference chooses batch formation, device scheduling, KV allocation and numerical execution. Replace the single active slot with bounded admitted sessions while preserving the existing HTTP and client contracts.

**B7.2 Prefix reuse.** Begin with shared prefixes disabled. Enable only within an explicit isolation domain after proving identity of the model, mode, template, input token prefix, positions and engine execution policy. The engine owns page references and copy-on-write. A cancelled session cannot release a sibling’s pages.

**Exit.** Test mixed arrivals, unequal prompt sizes, mid-batch cancellation, memory pressure and a long request among short ones. Verify each session against its serial reference. Report aggregate throughput and per-client latency, including the single-active-request case. Disable unqualified combinations.

## B8. Expand distribution and deployment

**B8.1 Native packaging.** Coordinate with engine Phase 13. Compare Java 25, Java 25 with its AOT cache and GraalVM Native Image using the same models, kernels and shader packaging. Each project owns metadata for its own code. EI 13.6 packages Barista’s server with the engine. Barista owns final distribution and deployment qualification. Cupping S7 evaluates its native worker independently. Count a bundled JVM scanner as a JVM dependency when qualifying the native package.

**B8.2 Dedicated host.** Add an explicit remote serving profile with authenticated clients, encrypted transport, quotas and operator access kept local by default. Qualify containers only on backends that can actually reach a supported device. Retain the host-native Mac distribution.

**Exit.** Repeat B4 for each advertised combination. For native builds, also verify byte identity, no separately installed JVM, at least 98% of JVM decode and prefill, and measured startup and host memory reductions. Record unsupported targets. Confirm that remote inference credentials cannot import, delete or unload models.

## Cross-repository decisions

Barista owns the HTTP server, CLI and service policy. EI owns execution, tokenization and rendering. Before advertising a family from EI Phase 6 or Phases 10–12, compare its actual tensor types, templates and packaging with Cupping’s tested matrix. Extend required GGUF checks before enabling affected uses. Cupping S8 evaluates a second container format separately.

| Milestone | ExpressoInference supplies | Barista supplies |
|---|---|---|
| Engine 2b and 3 | Execution identity, timings, admission, refusals and usage. | Recorded capabilities, request metrics and receipt transport. |
| Engine 5 | Validated loading, template rendering and tokenization. | Installation, revision selection, chat validation and context errors. |
| Engine 5b-1 | Committed streaming output, cancellation and confirmed release, receipt, model inspection and memory estimates. | Text streaming, cancellation signalling, admission policy, receipt transport and service qualification. |
| Engine 5b-2 (with Phase 5) | Model-specific chat rendering. | Chat validation, CLI and HTTP chat parity, and streamed chat on the 5b-1 contract. |
| Engine 7 | Qualified batched execution and safe KV sharing. | Admission policy, fairness, isolation decisions and concurrent client tests. |
| Engine 13 | Native engine and dependency support, reference builds and qualification. | Native service and deployment qualification, including the service package in 13.6. |

### Qualification handoff

Maintain a capability table for the pinned artifact with each operation, version, public symbol, thread requirements, evidence, gap and owner. With the direct reference, record build commands, exact revisions, test results, hardware status and the smallest engine changes needed for B2 or B3. Keep weights, secrets and private prompts out of Git.
