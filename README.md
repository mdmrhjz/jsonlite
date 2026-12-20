# jsonlite

[![CI](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml/badge.svg)](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.mdmrhjz/jsonlite.svg)](https://central.sonatype.com/artifact/io.github.mdmrhjz/jsonlite)
[![JitPack](https://jitpack.io/v/mdmrhjz/jsonlite.svg)](https://jitpack.io/#mdmrhjz/jsonlite)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.0-7F52FF.svg?logo=kotlin)](https://kotlinlang.org)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

**Zero-dependency Kotlin Multiplatform JSON toolkit** built directly on standard `Map`, `List`, and `Sequence`.

Parse, query, reshape, merge, stream, join, and diff schemaless JSON across **JVM, Android, iOS, macOS, Linux, Windows, JS, and Wasm** — with no reflection, code generation, or `@Serializable` boilerplate.

```kotlin
val doc = Json.parseObject(
    """{"hosts": {"10.0.0.1": {"port": 8080}}, "users": [{"id": 1, "name": "Ada", "active": true}]}"""
)

val port  = doc.int("""hosts."10.0.0.1".port""")          // 8080
val names = doc.objList("users")
    .filter { it.bool("active") == true }
    .mapNotNull { it.str("name") }                        // ["Ada"]

val updated = doc.mergeWith(buildJsonObject { "hosts['10.0.0.1'].port" set 8443 })
val diffs   = doc.diff(updated, ListDiffMode.LCS) { it["id"] }
val bytes   = updated.toJsonBytes(JsonSerializeOptions(sortKeys = true))
```

---

## Install

`jsonlite` is published on Maven Central with zero transitive dependencies.

```kotlin
// Kotlin Multiplatform (commonMain)
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("io.github.mdmrhjz:jsonlite:0.11.1")
        }
    }
}

// JVM / Android
dependencies {
    implementation("io.github.mdmrhjz:jsonlite:0.11.1")
}
```

<details>
<summary>Using JitPack instead</summary>

Add JitPack to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Then depend on:

```kotlin
implementation("com.github.mdmrhjz.jsonlite:jsonlite:v0.11.1")
```

</details>

---

## Core Building Blocks

`jsonlite` parses JSON into plain Kotlin collections (`JMap = Map<String, Any?>`, `JMMap = MutableMap<String, Any?>`) and pairs JSON-specific operations with Kotlin's own standard library.

| Area                     | Key APIs                                                                                          | What It Does                                                                                                                               |
|:-------------------------|:--------------------------------------------------------------------------------------------------|:-------------------------------------------------------------------------------------------------------------------------------------------|
| **Parse & Write**        | `Json.parseObject`, `parseArray`, `parseLines`, `toJsonString`, `toJsonBytes`, `writeJsonBytesTo` | Strict RFC 8259 parsing from `String`, UTF-8 `ByteArray`, or slices; direct UTF-8 byte & 4 KB streaming output via `JsonSerializeOptions`. |
| **Paths & Views**        | `str`..`obj`, `containsPath`, `*List`, `*Map`, `JsonPath.compile` / `of`                          | Quoted/escaped keys, negative indices, slices, wildcards, and live read-only typed `List`/`Map` views with zero casting.                   |
| **Mutate & Diff**        | `buildJsonObject`, `putAt`, `removeAt`, `deepCopy`, `mergeWith`, `diff`, `applyDiff`              | Flat path builder, atomic pre-validated mutations, isolated deep merging, and linear-space Myers `LCS` diff/patch.                         |
| **Streams & Exact Math** | `NumberMode.EXACT`, `JsonNumber`, `sumExact`, `Json.equals`, `Json.key`, `innerJoin`, `walk`      | Lossless KMP decimal arithmetic, canonical numeric equality, lazy `Sequence` hash joins, and iterative tree walking.                       |

All engines are **stack-safe and cycle-safe** (hybrid shallow/iterative with a unified `4096` nesting ceiling) and keep IDE autocomplete clean by scoping extensions strictly to JSON types (`JMap`, `JMMap`, `List<JMap>`, `Sequence<JMap>`), `Json.*`, and opt-in `withJson { ... }`.

---

## When to Use `jsonlite`

- **Use `jsonlite`** for webhooks, layered configs, telemetry logs, BFF payload shaping, snapshot testing, or any dynamic/evolving JSON where maintaining DTO classes gets in the way.
- **Use `kotlinx.serialization`** when you have a fixed, static API schema and want compile-time typed data classes.

Both work cleanly side by side in the same project. See **[Recipes & Comparison](docs/recipes.md)** for real-world examples and side-by-side comparisons.

---

## Conformance & Quality

- **RFC 8259 / RFC 3629 Conformance:** Verified 100% against Nicolas Seriot's [`JSONTestSuite`](conformance/README.md) (`y_*`, `n_*`, `i_*`, and `test_transform/`) across both `String` and UTF-8 `ByteArray` parsers (`./gradlew :conformance:allTests`, with HTML reports via `./gradlew :conformance:generateReport`).
- **Cross-Target Test Suite:** Tested in CI on JVM, Native (`linuxX64`, `mingwX64`, `macosArm64`, `iosSimulatorArm64`, plus `iosArm64` link check), Kotlin/JS (Node), and WasmJS (Node), including numeric power-of-10 sweeps and seeded fuzzers.

![jsonlite Conformance Report (Pruned)](conformance/assets/parsing-pruned.png)

---

## Documentation

| Guide                                                     | Covers                                                                                                        |
|:----------------------------------------------------------|:--------------------------------------------------------------------------------------------------------------|
| **[Getting Started](docs/getting-started.md)**            | 5-minute walkthrough and "Which API should I use?" cheat sheet.                                               |
| **[Paths & Queries](docs/paths.md)**                      | Path syntax, typed readers, live `*List`/`*Map` views, and compiled `JsonPath`.                               |
| **[Mutation, Merging & Diff](docs/mutation-and-diff.md)** | `buildJsonObject`, atomic `putAt`/`removeAt`, `deepCopy`, `mergeWith`, Myers `LCS` `diff`, and `applyDiff`.   |
| **[Streams, NDJSON & Joins](docs/streams-and-joins.md)**  | Lazy `Sequence` pipelines, `innerJoin`/`leftJoin`, `walk()`, NDJSON, and 4 KB UTF-8 sinks.                    |
| **[Numbers & Equality](docs/numbers-and-equality.md)**    | `STANDARD` vs. `EXACT`, `JsonNumber`, `sumExact`, `Json.equals`, and `Json.key`.                              |
| **[Recipes & Comparison](docs/recipes.md)**               | End-to-end recipes and side-by-side comparison vs. Pure Kotlin, `kotlinx.serialization`, and Jackson.         |
| **[API Reference](docs/reference.md)**                    | Complete API index, `JsonParseOptions`, `JsonSerializeOptions`, safety limits, and `commonMain` architecture. |

---

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
