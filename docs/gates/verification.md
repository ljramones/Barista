# Local verification · 14 December 2026

Tested implementation revision `f025b329f59e804ea5995d09c78366dc891ea289`, based on Barista `9ace244adc6a4076c7fd262e1eb0c22012f61a43`. Both builds ran in a fresh local clone with Temurin 25.0.4 and the pinned Maven 3.9.4 wrapper. The isolated Maven cache held the verified 0.2.0 engine and its release runtime. All commands ran locally.

| Check | Result |
| --- | --- |
| `./mvnw -o -Dmaven.repo.local=/private/tmp/barista-m2 clean verify` | 23 tests passed, 0 failures, 0 errors, 0 skipped |
| Same command with `-Pengine` | 23 tests passed, 0 failures, 0 errors, 0 skipped. Real adapter compiled and linked. Tests use the scripted engine for generation. |
| Test breakdown per build | Client stream parser 2, core dependency boundary 1, catalog and process crash recovery 4, request coordinator 9, HTTP handlers 7 |
| Runtime integrity | All 7 engine and runtime JARs matched the upstream release hashes. Both builds enforced module exclusions. Packaging checked the CLI classpath for engine and GUI classes. |
| Real tokenizer | Release JAR loaded the local checkpoint’s tokenizer, encoded the preview prompt as `[128000, 791, 7928, 11841, 374]` and decoded its literal text. No GPU generation took place. |
| Frozen fixture inventory | 2 input token ledgers and 28 frozen logit files matched their SHA-256 values. The adapter comparison runner compiled. Four numerical comparisons remain pending. |
| Packaging and discovery | `python3 scripts/package.py` produced the ZIP below. Its checksum verified. The extracted launcher printed the version and help. Against an empty disposable store, `ps` gave the startup instruction and exited 3. The real server created private credentials and reached bind. |
| Production software-only startup | `bin/barista serve` exited 3 and named the missing ExpressoInference binding. |
| Explicit socket test | 1 attempted, 1 error before transport assertions. `LoopbackIT` raised `java.net.SocketException: Operation not permitted` on bind. The separately launched packaged server also encountered the host’s bind denial. |
| Direct and matched service qualification | Explicitly invoked. The shared GPU benchmark lock was held on each check. The runner exited before opening the model. No Barista hardware cells passed or failed numerical comparison. |
| Q6 scoring code | Synthetic arithmetic checks verified a unit ratio and rejection of an incomplete pair set. No timing observations were collected. |

**Development ZIP** `target/barista-0.1.0-SNAPSHOT.zip`

**SHA-256** `a8adbcc9f7bdd2bd9525aa3e822ce630b7f80405b345a326aafb50f0dc7f2061`

The package was built from the tested revision. Documentation and evidence commits can follow it on the local branch. The generated ZIP and checksum are build products. The phase reports [B0](B0.md), [B1](B1.md), [B2](B2.md), [B3](B3.md) and [B4](B4.md) identify their remaining acceptance work. Raw Maven build and socket logs for this session were written under `/private/tmp/barista-verify.yRrjv3/`.
