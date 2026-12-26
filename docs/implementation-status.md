# Barista implementation status

**B9 admission is implemented on the development branch. Production qualification is pending.** The 14 December B0–B4 baseline passed 23 software tests per profile. The next integrated milestone is a protected import followed by a packaged raw-text completion matching direct engine output. [B9 evidence and prerequisites](gates/B9.md)

The 16 December B9 checkpoint `ec80302` passed 32 tests in each build profile and three synthetic Q6 scorer tests. The packaged ZIP and host-dependent gaps are in the [verification record](gates/verification.md).

Barista B9 has received the pinned Cupping S5 scanner and supporting evidence. The isolated prototype is fully accounted for in the B9 history. [Handoff receipt and replay](gates/verification.md#cupping-s5-handoff-received--16-december-2026)

The 14 December implementation baseline is `d58250415f1d886f96b80e6696f6a8d46d3478ad` on local branch `implementation/b0-b4`. Both clean build profiles passed 23 tests. The highest demonstrated result is the packaged CLI, verified real engine binding and tokenizer, plus catalog, coordinator and HTTP handler behaviour under software tests. See the [verification record](gates/verification.md) and [Q1–Q6 gate table](gates/B4.md).

## Run the build

```sh
./mvnw clean verify
./mvnw -Pengine clean verify
python3 scripts/package.py
bin/barista --help
```

The engine build requires the [verified runtime bundles](engine-compatibility.md). For B9, install the pinned Cupping candidate as described in the B9 record and use the same Maven repository for both profiles. The [CLI reference](cli.md) includes commands, limits and an application request.

The B9 release profile requires the qualified scanner worker and protected model snapshot. For the original B0–B2 preview use the separate `implementation/b0-b4` branch.

## Next qualification run

Run B0–B2 against ExpressoInference **0.2.0** on the approved M4 Max only in a gap between the engine’s timing windows. Choose a gap that covers the full selected run. The runner takes the shared GPU benchmark lock without waiting and holds it through direct generation and the packaged service checks. An available lock alone does not establish a gap in the engine schedule. B0–B2 speed figures are not comparable to engine Phase 3 results.

B0 direct generation can run without a listener. B1/B2 require binding to `127.0.0.1`. Run the packaged checks outside the sandbox or with loopback permission granted. The runner checks binding before acquiring the GPU lock for a packaged run.

```sh
GGUF="$HOME/actions-runner/fixtures/models/Meta-Llama-3.1-8B-Instruct-Q4_K_M.gguf"
python3 scripts/qualify-engine.py "$GGUF" \
  --package target/barista-0.1.0-SNAPSHOT.zip
```

Capture direct fixed-seed IDs, owner-thread rejection, fixed-context refusal, post-close page use and peak footprint. The command writes a measured profile only after the direct check. It then runs the packaged B1/B2 sequence against a disposable store. The separate B4 numerical gate uses `--fixtures "$FIXTURES"` for the four frozen comparisons. A socket-only transport test can run independently:

```sh
./mvnw -pl server -am -Dtest=LoopbackIT -Dsurefire.failIfNoSpecifiedTests=false test
```

## B3 engine dependencies

| Engine milestone | Barista qualification still open |
| --- | --- |
| 5b-1 · streaming and cancellation | Qualify committed incremental text, cancellation, the engine receipt, and model inspection and memory estimation. On cancellation, ExpressoInference stops at the next step boundary, discards the ahead step and confirms release. Barista signals the request and waits for that confirmation before reusing capacity. |
| 5b-2 · chat | With engine Phase 5, qualify the engine’s model-template rendering and exact tokenization. Compare direct, CLI and HTTP chat results. Streamed chat also uses the delivery contract from 5b-1. |

The available engine 0.2.0 release returns complete token arrays. The tagged artifact also lacks the development branch’s typed KV admission interface. The smallest upstream requests and recheck commands are in the [engine compatibility table](engine-compatibility.md).

Larry Mitchell approved the registered Q6 criterion on 16 December 2026. Each depth (4K and 32K) needs a median paired served/direct decode throughput ratio ≥ 0.98. The campaign awaits a qualified incremental EI path. The three aligned roadmaps govern ownership. Barista implements B9 admission and recovery. Cupping supplies the scanner and supporting qualification evidence. EI owns engine execution, rendering and confirmed release. See the [Barista roadmap](roadmap/Barista-Roadmap.md) and [B4 gate record](gates/B4.md).

## Local checkout

The Barista worktrees use two local branches. `implementation/b0-b4` preserves the blocking-engine preview. `implementation/b9-admission` includes the protected import work. Both histories are in `Barista-implementation.bundle` beside the workspace README. Restore the current B9 tree with `git clone -b implementation/b9-admission Barista-implementation.bundle ../Barista-b9`.
