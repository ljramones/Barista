# Barista implementation status

**B0 hardware qualification is pending.** The seven-module Java 25 implementation has reached a packaged development snapshot. The independent B1–B3 software checks pass. B2 real inference, B3 real streaming and B4 release acceptance are open.

The last verified implementation is `f025b329f59e804ea5995d09c78366dc891ea289` on local branch `implementation/b0-b4`. A fresh checkout passed 23 tests in each build profile. The highest demonstrated result is the packaged CLI, verified real engine binding and tokenizer, plus catalog, coordinator and HTTP handler behaviour under software tests. See the [verification record](gates/verification.md) and [Q1–Q6 gate table](gates/B4.md).

## Run the build

```sh
./mvnw clean verify
./mvnw -Pengine clean verify
python3 scripts/package.py
bin/barista --help
```

The engine build requires the [verified runtime bundles](engine-compatibility.md). On the development host, add `-o -Dmaven.repo.local=/private/tmp/barista-m2` to each Maven command to use the prepared offline cache. The [CLI reference](cli.md) includes commands, limits and an application request.

## Next qualification run

Run on the approved M4 Max with loopback available. The hardware tool honors the existing GPU lock and exits immediately when another campaign owns it.

```sh
GGUF="$HOME/actions-runner/fixtures/models/Meta-Llama-3.1-8B-Instruct-Q4_K_M.gguf"
FIXTURES="$HOME/actions-runner/fixtures/expresso"
python3 scripts/qualify-engine.py "$GGUF" --fixtures "$FIXTURES" \
  --package target/barista-0.1.0-SNAPSHOT.zip
```

Capture direct fixed-seed IDs, owner-thread rejection, fixed-context refusal, post-close page use and peak footprint. The command writes a measured profile only after the direct check. It then runs four frozen comparisons and the packaged B1/B2 sequence against a disposable store. A socket-only transport test can run independently:

```sh
./mvnw -pl server -am -Dtest=LoopbackIT -Dsurefire.failIfNoSpecifiedTests=false test
```

The available engine 0.2.0 release returns complete token arrays. B3 awaits qualified model-template rendering, committed incremental output with stop-safe detokenization, cancellation observable during prefill/decode, safe release and a complete replay receipt. Broader imports require model inspection and a peak-memory estimate. The tagged artifact also lacks the development branch’s typed KV admission interface. The smallest upstream requests and recheck commands are in the [engine compatibility table](engine-compatibility.md).

The 98% Q6 performance target remains proposed. The Phase 5b ownership handoff remains a cross-project decision. The engine checkout and frozen captures remain under their owners’ control. Final acceptance, merge and publication belong to the product owner.

## Local checkout

The workspace contains the implementation files. Its managed filesystem does not permit creation of the root Git metadata. The implementation commits live in the local worktree at `/private/tmp/barista-implementation`. A self-contained Git bundle is saved beside this workspace’s README as `Barista-implementation.bundle`. To restore a checkout with the branch history, run `git clone -b implementation/b0-b4 Barista-implementation.bundle ../Barista-implementation`. The remote repository remains at the committed documentation baseline from the start of this commission.
