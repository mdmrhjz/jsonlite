# jsonlite Conformance Suite

Cross-platform **RFC 8259** (JSON) and **RFC 3629** (UTF-8) conformance suite for `jsonlite`, powered by Nicolas Seriot's [`JSONTestSuite`](https://github.com/nst/JSONTestSuite).

This suite is isolated in a dedicated test-only Kotlin Multiplatform module (`:conformance`) so the published library ships with zero third-party test assets and stays 100% first-party Apache-2.0 code.

---

## Quick Start

Run from the repository root:

```bash
# Run all conformance tests on every target supported by your host OS
./gradlew :conformance:allTests

# Run specific targets only (e.g., JVM and JS)
./gradlew :conformance:jvmTest :conformance:jsNodeTest

# Generate an HTML conformance report
./gradlew :conformance:generateReport
```

Open the generated report at:

```text
conformance/build/reports/jsontestsuite/parsing.html
```

---

## Conformance Results

All **340 fixtures** (`318` parsing + `22` transform) pass identically across JVM, Native (`linuxX64`, `mingwX64`, `macosArm64`, `iosSimulatorArm64`, plus `iosArm64` link check), Kotlin/JS (Node), and Kotlin/WasmJS (Node):

| Category             | Fixtures | Result                                   | Verified Contract                                                                                                                                                                                                                                        |
|----------------------|:--------:|------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `y_*` (Must Accept)  |    95    | **95 / 95 passed**                       | Accepted by `Utf8JsonParser` (`ByteArray` + non-zero-offset slices) and `JsonParser` (`String`) in both `NumberMode.STANDARD` and `EXACT`, with byte-exact serializer round-trip parity (`stringify` == `stringifyToBytes` == 4 KB `writeBytesTo` sink). |
| `n_*` (Must Reject)  |   188    | **188 / 188 rejected**                   | Every invalid document fails cleanly with `JsonParseException` (valid offset, zero crashes). All `176` UTF-8-valid `n_*` files also verify `JsonParser` (`String`).                                                                                      |
| `i_*` (Impl-Defined) |    35    | **12 accepted, 23 rejected (0 crashes)** | Huge numbers, 500-deep arrays (`<= 512` default `maxDepth`), and UTF-8 BOM empty objects succeed. Malformed UTF-8/UTF-16 byte sequences and lone UTF-16 surrogates reject strictly by default (lone surrogates succeed with `strictSurrogates = false`). |
| `test_transform/`    |    22    | **22 / 22 passed**                       | Verifies exact numeric preservation, non-destructive NFC/NFD object keys, duplicate-key handling (`allowDuplicateKeys = true` vs `false`), escaped NULs, and invalid surrogate codepoints.                                                               |

### Report Preview

![jsonlite Conformance Report (Pruned)](assets/parsing-pruned.png)

Run `./gradlew :conformance:generateReport` to generate the full interactive 318-fixture HTML report locally.

---

## Report Options

```bash
# Default report (ByteArray and String columns)
./gradlew :conformance:generateReport

# Include all 4 parser modes (adds lenientSurrogates and noDuplicateKeys columns)
./gradlew :conformance:generateReport -PreportAll=true

# Write report files to a custom directory
./gradlew :conformance:generateReport -PreportOut=/path/to/output
```

The report task outputs `parsing.html`, `parsing_pruned.html`, `style.css`, and `logs.txt`.

---

## Architecture

1. **Fixtures (`jsontestsuite/`):** Raw `.json` vectors from `test_parsing/` and `test_transform/`.
2. **Fixture Generator (`GenerateJsonTestSuiteFixtures.kt`):** Runs automatically before `commonTest` compilation to embed the fixtures into Kotlin source under `build/generated/`, allowing JS, WasmJS, and Native targets to execute the exact same byte vectors without filesystem APIs.
3. **Cross-Platform Tests (`JsonTestSuiteConformanceTest.kt`):** Pure `commonTest` suite verifying both parsers, numeric modes, strict options, and serializer round-trip parity across every enabled KMP target.
4. **HTML Report Generator (`ConformanceReportGenerator.kt`):** Standalone JVM task that evaluates `test_parsing/` and produces the HTML conformance report.

---

## Directory Layout

All paths are centralized at the top of [`build.gradle.kts`](build.gradle.kts):

```text
conformance/
├── build.gradle.kts                            # KMP build, centralized paths & task wiring
├── README.md
├── assets/
│   └── parsing-pruned.png                      # Pruned HTML report preview
├── jsontestsuite/                              # Upstream Nicolas Seriot JSONTestSuite (MIT)
│   ├── LICENSE
│   ├── test_parsing/
│   └── test_transform/
└── src/
    ├── commonTest/kotlin/jsonlite/
    │   └── JsonTestSuiteConformanceTest.kt     # Pure KMP conformance tests
    └── jvmMain/kotlin/jsonlite/
        ├── GenerateJsonTestSuiteFixtures.kt    # Build-time fixture generator
        └── ConformanceReportGenerator.kt       # HTML report generator
```

---

## License & Attribution

- Conformance test harness and generators: Apache-2.0 (same as `jsonlite`).
- `jsontestsuite/` fixtures: [Nicolas Seriot's `JSONTestSuite`](https://github.com/nst/JSONTestSuite), licensed under the [MIT License](jsontestsuite/LICENSE).
