# jsonlite Conformance Suite

External RFC 8259 / RFC 3629 conformance verification for `jsonlite`, isolated in its own test-only
Gradle submodule so the library's `src/` tree remains 100% first-party Apache-2.0 code and no test
fixtures are ever packaged into published artifacts.

## Suites Included

- **Nicolas Seriot's `JSONTestSuite`** (`src/test/resources/jsontestsuite/`)
- Upstream: https://github.com/nst/JSONTestSuite ([MIT License](src/test/resources/jsontestsuite/LICENSE))
  - Covers all `test_parsing/` (`y_*`, `n_*`, `i_*`) and `test_transform/` vectors across both
    `JsonParser` (`String`) and `Utf8JsonParser` (`ByteArray`), plus `JsonSerializer` /
    `Utf8JsonSerializer` round-trip parity and `allowDuplicateKeys = false` strictness.

## Running

```bash
./gradlew :conformance:test
```
