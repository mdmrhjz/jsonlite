# jsonlite

[![CI](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml/badge.svg)](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/mdmrhjz/jsonlite.svg)](https://jitpack.io/#mdmrhjz/jsonlite)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.0-7F52FF.svg?logo=kotlin)](https://kotlinlang.org)
[![KMP](https://img.shields.io/badge/Kotlin%20Multiplatform-commonMain-blue.svg)](https://kotlinlang.org/docs/multiplatform.html)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

A lean, **zero-dependency Kotlin Multiplatform** JSON toolkit for parsing, navigating, joining, shaping, mutating, and structurally diffing schemaless JSON—built directly on standard Kotlin `Map`, `List`, and `Sequence` collections.

Designed for **Android, JVM, iOS, macOS, Linux, JS, and Wasm** with zero reflection, zero code generation, and zero boilerplate.

---

## Why `jsonlite`?

When an API has a fixed, static contract, `kotlinx.serialization` is the right tool. When you are inspecting third-party webhooks, merging layered configs, redacting telemetry logs, joining dynamic JSON arrays, writing test fixtures, or diffing runtime state, maintaining dozens of `@Serializable` data classes gets in the way.

`jsonlite` owns the JSON-specific problems Kotlin's standard library does not solve—RFC 8259 parsing, path navigation, deep mutation, exact decimal math, joins, and Myers LCS diffing—and hands plain `Map`, `List`, and `Sequence` straight back to Kotlin's own `filter`, `map`, `groupBy`, `sortedBy`, and `take`.

```kotlin
// Before (manual JSONObject / casting)
val root = JSONObject(rawJson)
val users = root.getJSONArray("users")
val names = (0 until users.length()).map { i ->
    users.getJSONObject(i).getString("first.name")
}

// After (jsonlite)
val names = Json.parseObject(rawJson).pick("""users[*]."first.name"""")
```

### When to Use `jsonlite` vs. `kotlinx.serialization`

| Use Case                                                                 |         `jsonlite`          |     `kotlinx.serialization`     |
|:-------------------------------------------------------------------------|:---------------------------:|:-------------------------------:|
| Schemaless, dynamic, or evolving JSON                                    |        **Best fit**         | Verbose (`JsonObject` wrappers) |
| Deep paths, quoted keys, wildcards & slices (`[*]`, `[0..2]`)            |        **Built-in**         |        Manual traversal         |
| Native lazy `Sequence` extraction, tree walks & joins                    |        **Built-in**         |          Not included           |
| Structural diffing & atomic patching (`INDEX` / Myers `LCS` + `matchBy`) |        **Built-in**         |          Not included           |
| Layered config merging with isolated deep copies                         |        **Built-in**         |             Manual              |
| Strictly typed DTOs & compile-time schema enforcement                    | Use `kotlinx.serialization` |          **Best fit**           |
| Zero dependencies / no compiler plugin required                          |           **Yes**           |     Requires Gradle plugin      |

> See **[docs/COMPARISON.md](docs/COMPARISON.md)** for side-by-side code against Pure Kotlin, `kotlinx.serialization`, and Jackson.

---

## Highlights

- **Pure KMP `commonMain`:** Zero external dependencies, zero `java.*` imports, verified on JVM, Linux Native, and Kotlin/JS.
- **Stack-Safe & Cycle-Safe:** Every engine (parse, stringify, `deepCopy`, `mergeWith`, `diff`, `walk`, `Json.equals`, `Json.key`) is 100% iterative with cycle detection and a unified `4096` depth ceiling.
- **Zero Autocomplete Pollution:** Top-level extensions attach strictly to JSON types (`JMap`, `JMMap`, `List<JMap>`, `Sequence<JMap>`), universal `Any?` helpers live under `Json.*`, and `withJson { ... }` unlocks opt-in `Any?` accessors.
- **Expressive Paths & Strict Readers:** Quoted/escaped keys, negative indices, slices, and wildcards paired with non-wrapping `int()`/`long()`, `obj()`, `list()`, and zero-copy `objs()`.
- **Lazy `Sequence` Pipelines & Exact Math:** Zero-copy `innerJoin`/`leftJoin`, lazy DFS `walk()`, direct `Sequence.toJsonString()` streaming, and lossless `JsonNumber` decimal arithmetic (`sumExact`).
- **Atomic Mutation & Myers LCS Diff:** Pre-validated `putAt`, deep override `mergeWith`, linear-space Myers `LCS` `diff` with `matchBy`, and all-or-nothing `applyDiff`.

---

## Installation

Add JitPack to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Add the dependency in `build.gradle.kts`:

```kotlin
// JVM / Android
dependencies {
    implementation("com.github.mdmrhjz.jsonlite:jsonlite:v0.8.3")
}

// Kotlin Multiplatform (commonMain)
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("com.github.mdmrhjz.jsonlite:jsonlite:v0.8.3")
        }
    }
}
```

---

## 60-Second Tour

```kotlin
// 1. Parse & query (dot, quoted, indexed, wildcard, slice)
val doc = Json.parseObject(
    """
    {
      "hosts": { "192.168.1.1": { "port": 8080 } },
      "users": [
        { "id": 1, "first.name": "Ada",   "active": true },
        { "id": 2, "first.name": "Grace", "active": true }
      ]
    }
    """.trimIndent()
)

val host  = doc.obj("hosts['192.168.1.1']")           // {port=8080} (JMap?)
val port  = host?.int("port")                         // 8080
val names = doc.pick("""users[*]."first.name"""")     // ["Ada", "Grace"]

// 2. Build, mutate & deep-merge with isolation
val config = shape {
    "service" to "gateway"
    "tls.minVersion" to "1.2"
}
val prod = config.mergeWith(
    override = shape { "tls.minVersion" to "1.3"; "tls.debug" to null },
    ignoreNulls = true
)

// 3. Linear-space Myers LCS diff & atomic in-place patch
val diffs = config.diff(prod, listMode = ListDiffMode.LCS, matchBy = { it["id"] })
val patched = config.deepCopy().applyDiff(diffs)
check(patched == prod)

// 4. Lazy zero-copy streams, exact decimal totals & streaming JSON output
val topUsersJson = doc.objs("users").asSequence()
    .filter { it.bool("active") == true }
    .take(5)
    .toJsonString()

val invoice = Json.parseObject(
    """{"items": [{"price": 19.95}, {"price": 0.05}]}""",
    JsonParseOptions(numberMode = NumberMode.EXACT)
)
val total = invoice.objs("items").sumExact("price")   // JsonNumber("20.00")
check(total.numericallyEquals(JsonNumber("20")))      // true
```

---

## Documentation

Every topic has a dedicated guide under `docs/`:

| Guide                                                          | What's Inside                                                                                         |
|:---------------------------------------------------------------|:------------------------------------------------------------------------------------------------------|
| **[Path Syntax & Readers](docs/PATH_SYNTAX.md)**               | Full path syntax table, `""` vs. `"\"\""` matrix, `obj` vs. `objs`, root lists, and write paths.      |
| **[Numbers & Equality](docs/NUMBERS_AND_EQUALITY.md)**         | `STANDARD` vs. `EXACT`, `JsonNumber` (`==` vs. `numericallyEquals`), `sumExact`, `Json.key`, `Float`. |
| **[Mutation, Merging & Diffing](docs/MUTATION_AND_DIFF.md)**   | `shape`, atomic `putAt`/`removeAt`, `deepCopy`, `mergeWith`, Myers `LCS` `diff`, and `applyDiff`.     |
| **[Joins, Streams & Tree Walking](docs/JOINS_AND_STREAMS.md)** | Lazy `Sequence` joins (`JoinedRowView`), eager joins, `objs().asSequence()`, `walk()`, `findAllSeq`.  |
| **[API Reference & Architecture](docs/API_REFERENCE.md)**      | Complete API table, `Json` vs. `withJson`, `JsonParseOptions`, safety limits, and 12-file layout.     |
| **[Production Examples](docs/EXAMPLES.md)**                    | 10 end-to-end recipes (cart sync, analytics, K8s drift, PII redaction, typed domain boundaries).      |
| **[Library Comparison](docs/COMPARISON.md)**                   | Side-by-side comparison vs. Pure Kotlin, `kotlinx.serialization`, and Jackson.                        |

---

## License

MIT