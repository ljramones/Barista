# Repository Guidelines

## Project Structure

Barista is a Java 25 service for running local GGUF models through ExpressoInference. Its Maven build contains seven modules:

- `cli/` handles terminal commands, `client/` calls the local HTTP service, and `protocol/` defines shared wire and discovery formats.
- `server/` owns HTTP handlers and authentication. `core/` coordinates requests and defines the engine interface. `store/` persists model revisions, and `expresso/` implements the engine adapter.

Place Java code under each module’s `src/main/java` and tests under `src/test/java`, mirroring the package path. Consult the Markdown design documents in `docs/architecture/` and `docs/roadmap/`. GGUF weights stay outside version control.

## Build and Run

Use JDK 25 and run the Maven wrapper from the repository root.

- `./mvnw clean verify` builds all modules and runs the software tests.
- `./mvnw -Pengine clean verify` also compiles the real adapter. Install the pinned engine artifacts in your local Maven repository first. See [engine compatibility](docs/engine-compatibility.md).
- `bin/barista serve` starts the loopback service after an engine build. Run `bin/barista ps` in a second terminal. For a disposable run, set `BARISTA_HOME` to the same temporary directory in both terminals.
- `python3 scripts/package.py` verifies the engine-build JARs and writes the distribution ZIP and checksum under `target/`.

## Coding Style

Use four spaces for Java indentation, UpperCamelCase for types, and lowerCamelCase for methods and variables. Follow the surrounding source formatting. Keep HTTP dependencies out of `core/` and engine-specific code in `expresso/`.

## Testing

Write JUnit Jupiter tests in classes ending in `Test`. Use temporary catalogs for storage tests and `ScriptedEngine` for deterministic server tests. To run a single module with its dependencies, use `./mvnw -pl store -am test`.

Run the socket integration test on a host that permits loopback binding:

```sh
./mvnw -pl server -am -Dtest=LoopbackIT -Dsurefire.failIfNoSpecifiedTests=false test
```

Record real-engine qualification results in the relevant phase report under `docs/gates/`.

## Commits and Pull Requests

Use short imperative commit subjects, such as “Persist model revisions and serialize inference on the engine owner.” For B0–B4 work, prepare commits locally and obtain the project owner’s authorization before pushing or opening a pull request. In the review description, identify the affected module or phase, describe the behavior change, and list verification commands and results.
