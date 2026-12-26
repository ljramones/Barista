# ExpressoInference compatibility

Barista targets `org.dynamisengine:expresso-inference:0.2.0` from release commit `fe41aefe9e303d367df2e91c5e293d2553ecc027`. The Maven bundle SHA-256 is `58dd2351743c6c587ae02c2ceaedac05f7fe6ecf55b6db0d6264fa9562e6b307`. The JAR SHA-256 is `1e703485cf0001939cbd1ec0ff14105327410433cddeffbe2a0dcb3d0b50454d`. The engine profile compiles against that release. The adapter checks the deployed JAR digest at startup.

Install the pinned runtime bundles using `.github/scripts/install-bundles.sh` **from the tagged engine release**, with `MAVEN_REPOSITORY` pointing at a local Maven repository. That script verifies the archives for dynamis-parent 1.0.1, Vectrix 5.0.0, DynamisGPU 2.1.0 and DynamisMLKernels 0.2.0. Verify the engine Maven zip against the digest above, unpack it and copy its `repository/` contents to the same Maven repository. Build with `./mvnw -Dmaven.repo.local="$MAVEN_REPOSITORY" -Pengine clean verify`. [Tagged runtime installer](https://github.com/ljramones/ExpressoInference/blob/fe41aefe9e303d367df2e91c5e293d2553ecc027/.github/scripts/install-bundles.sh) · [Engine release](https://github.com/ljramones/ExpressoInference/releases/tag/v0.2.0)

All entries below apply to the exact JAR above. Public symbols were inspected with `javap -public` and the real adapter was compiled against them. Recheck another release by inspecting `LlamaModel`, `LlamaModel$Session`, `LlamaModel$PendingQuestion` and `LlamaTokenizer` in package `org.dynamisengine.nn.inference.llama31metal` before enabling additional capabilities.

| Operation | Public symbol and thread | Evidence, remaining gate and owner |
| --- | --- | --- |
| Inspect and estimate | No public combined inspection or peak estimate for an unopened model | Barista verifies one exact digest. Import requires a measured launch profile. ExpressoInference owns broader inspection and conservative peak estimates. |
| Load | `LlamaModel.open(Path,int,NumericMode)` on the owner platform thread | The adapter selects DEFAULT with 4,224 positions. Hardware opening is a B0 gate. |
| Prepare raw input | `model.tokenizer().encode(text,true,false)`, on owner | The real release tokenizer round-tripped the B2 prompt and returned five tokens including BOS. Direct and served paths share BOS and literal special-token handling. The engine owns the tokenizer. |
| Prepare chat | No public metadata-driven chat renderer | ExpressoInference needs to render messages using the model template, report its revision and return exact input tokens. Barista rejects chat on 0.2.0. |
| Reserve | `capacity()` and fixed-capacity `Session.generate` preflight, on owner | Barista checks input plus output before generation. The released session lacks the development version’s `admit(int)` and typed page refusal. DirectReference exercises fixed-context overflow and unchanged position. Dynamic KV admission remains upstream. |
| Generate | `Session.generate(int[],int,double,long,int...)` on owner | Complete token array, temperature, seed and engine end-token handling. `LlamaTokenizer.decode` supplies final text. B2 requires served/direct parity on hardware. |
| Stream and stop | No public committed-text callback with stop-safe detokenization | ExpressoInference needs to emit committed segments before completion, including split UTF-8 and stop boundaries. B3 live delivery stays pending. |
| Cancel | `PendingQuestion.cancel()` concerns a queued question. No busy-generation cancellation signal | ExpressoInference needs an observable signal during prefill and decode, followed by safe release acknowledgement. Test with disconnect and stalled delivery. |
| Usage and replay | `Session.lastGeneration()`, returned IDs, `numericMode()`, `loadTimes()` | Barista can report effective preview settings and counts. A complete upstream receipt needs the contract, kernel identity, effective sampling and execution details. |
| Release | `Session.close()`, `LlamaModel.close()`, `kvUsage()` on owner | DirectReference checks idle page count and closure. Coordinator tests hold the slot during delayed close and fence execution on failure. Real release after cancellation remains open. |

The approved Llama 3.1 8B Instruct Q4_K_M SHA-256 is `667b0c1932bc6ffc593ed1d03f895bf2dc8dc6df21db3042284a6f4416b06a29`. Run `python3 scripts/qualify-engine.py "$GGUF"` on the qualified M4 Max during a gap between the engine’s timing windows. B0–B2 use engine 0.2.0. Treat their speed figures as Barista qualification observations, incomparable with engine Phase 3 results. It acquires the shared lock without waiting and records the direct result and measured profile under `target/qualification/`. Only a successful run writes a new profile. The 0.2.0 source checkout, the previously frozen captures and the upstream release reports provide comparison inputs. Barista’s phase evidence records its own runs.

The hardware command also accepts `--fixtures "$FIXTURES"` for the four immutable logit captures and `--package "$ZIP"` for the disposable server and CLI sequence. For B1/B2, run outside the sandbox or grant IPv4 loopback binding. `scripts/engine-jars.sha256` pins the seven release runtime JARs. `scripts/frozen-captures.sha256` pins the two token ledgers and 28 position files. Verify the CPU-only tokenizer separately with the engine build in place:

```sh
java --enable-native-access=ALL-UNNAMED -cp 'server/target/dependency/*' \
  scripts/qualification/TokenizerCheck.java "$GGUF"
```

B3 has two pending upstream dependencies. **Engine 5b-1** supplies streaming, cancellation, the receipt and model inspection and estimation. ExpressoInference stops at the next step boundary, discards the ahead step and confirms release. Barista signals cancellation and waits for the engine’s confirmation. **Engine 5b-2**, with engine Phase 5, supplies chat rendering. Qualify raw streaming and cancellation independently of chat, then use the engine renderer for chat parity. Barista owns the server and B9 admission. Cupping supplies the scanner and qualification evidence. Q6 uses the approved paired throughput criterion. [B4 gate record](gates/B4.md)

## EI 0.3.0 candidate comparison · 16 December 2026

Checked the downloaded 0.3.0 release JAR and Maven ZIP against the release manifest. The JAR SHA-256 is `6ce367cdda344d67ef647a7f284f27ee2dbe4d805befa06261ecb53ddea4b7ab`, and the ZIP SHA-256 is `ff627ec48c938608438b74a4187a6bd1a4fc5651fc35e4a0605a34bec5d9a84c`. The existing adapter, direct runner and frozen-capture runner compiled against the candidate and its runtime (ML Kernels 0.2.1, DynamisGPU 2.1.0 and Vectrix 5.0.0). On the approved GGUF, the candidate tokenizer round-tripped the B2 prompt with vocabulary size 128256 and IDs `[128000, 791, 7928, 11841, 374]`. [EI release](https://github.com/ljramones/ExpressoInference/releases/tag/v0.3.0)

The published session adds `admit(int)` and `lastReceipt()`. Its public `generate` overloads return complete token arrays. The 5b-1 committed stream and busy-generation cancellation and the 5b-2 renderer still require a later candidate. Repeat the CPU checks with `CANDIDATE_CP` pointing to the 0.3.0 release JAR and its runtime, and `CLASSES` to an empty output directory:

```sh
javac -cp "core/target/classes:$CANDIDATE_CP" -d "$CLASSES" \
  expresso/src/main/java/org/dynamisengine/barista/expresso/Binding.java \
  expresso/src/main/java/org/dynamisengine/barista/expresso/metal/*.java \
  scripts/qualification/TokenizerCheck.java scripts/qualification/FrozenCaptures.java
java --enable-native-access=ALL-UNNAMED -cp "$CLASSES:$CANDIDATE_CP" TokenizerCheck "$GGUF"
```

The 0.2.0 production pin stays in place pending direct and served hardware qualification. This candidate check collected no throughput or numerical parity observations.
