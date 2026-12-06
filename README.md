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

### When to use `jsonlite` vs. `kotlinx.serialization`

| Use Case                                                                 |         `jsonlite`          |     `kotlinx.serialization`     |
|:-------------------------------------------------------------------------|:---------------------------:|:-------------------------------:|
| Schemaless, dynamic, or evolving JSON                                    |        **Best fit**         | Verbose (`JsonObject` wrappers) |
| Deep paths, quoted keys, wildcards & slices (`[*]`, `[0..2]`)            |        **Built-in**         |        Manual traversal         |
| Native lazy `Sequence` extraction, tree walks & joins                    |        **Built-in**         |          Not included           |
| Structural diffing & atomic patching (`INDEX` / Myers `LCS` + `matchBy`) |        **Built-in**         |          Not included           |
| Layered config merging with isolated deep copies                         |        **Built-in**         |             Manual              |
| Strictly typed DTOs & compile-time schema enforcement                    | Use `kotlinx.serialization` |          **Best fit**           |
| Zero dependencies / no compiler plugin required                          |           **Yes**           |     Requires Gradle plugin      |

> Want to see side-by-side code? See **[docs/COMPARISON.md](docs/COMPARISON.md)** comparing pure Kotlin (`org.json`), `kotlinx.serialization`, Jackson, and `jsonlite` across deep path extraction, exact financial math, lazy joins, config merging, and Myers LCS diffing.

---

## Core Capabilities

- **Pure Kotlin Multiplatform (`commonMain`):** Zero external dependencies and zero `java.*` imports; verified across JVM, Linux Native, and Kotlin/JS (Node.js).
- **100% Iterative, Stack-Safe & Cycle-Safe:** Parsing, serialization, `deepCopy`, `mergeWith`, `diff`, `walk`, `findAll`, `Json.equals`, and `Json.key` all run on explicit heap stacks with reference-identity (`===`) cycle checks and a unified `4096` nesting-depth ceiling.
- **Strict RFC 8259 Parser & Portable Serializer:** Accepts an optional leading UTF-8 BOM, enforces RFC 8259 number grammar, uses a per-parse 2-way set-associative key cache and bit-exact zero-allocation integer/`Double` fast paths, falls back to `JsonNumber` on `>64-bit` integers, `-0`, overflow, or underflow (use `NumberMode.EXACT` for currency or >15-digit decimals), validates UTF-16 surrogate pairs (`strictSurrogates`), escapes lone surrogates on output, preserves `-0.0` on Kotlin/JS, and streams `Sequence<JMap>` directly to JSON text.
- **Zero Autocomplete Pollution:** Universal `Any?` helpers live cleanly under the `Json` namespace (`Json.parseObject`, `Json.parseAny`, `Json.stringify`, `Json.copy`, `Json.equals`, `Json.key`). Top-level extensions attach strictly to JSON types (`JMap`, `JMMap`, `List<JMap>`, `Sequence<JMap>`), while `withJson { ... }` provides opt-in `Any?` accessors when needed.
- **Expressive Paths & Zero-Alloc Fast Paths:** Dot notation, quoted/escaped keys (`hosts."192.168.1.1".port`), negative indices (`[-1]`), wildcards (`[*]`), inclusive slices (`[0..2]`), and multi-index selections (`[0, 2]`), backed by $O(1)$ simple-key lookups, single-pass nested path walking, and zero-intermediate-list projections. Typed `int()` and `long()` readers never silently wrap or saturate.
- **Native Kotlin `Sequence` Laziness & Fluent Joins:** `objs(...).asSequence()`, `walk()`, `findAllSeq()`, and `Sequence<JMap>.innerJoin` / `leftJoin` compose directly with Kotlin's `filter`, `map`, `take`, and `firstOrNull`. Joins use $O(1)$ zero-copy overlays, build right-side hash indexes on demand, enforce `NULL != NULL`, match numeric keys by value, and reject alias collisions.
- **Lossless `JsonNumber` Arithmetic:** Exact $O(N)$ comparison (`compareTo`, `numericallyEquals`), drift-free `+`, `-`, unary `-`, and `sumExact` / `sumExactOf` / `sum()` helpers across integers, decimals, and scientific notation.
- **Concise Shaping, Deep Override Merge & Atomic Mutation:** `shape(deepCopy = false) { ... }` inherits `JsonScope` automatically and supports `to` / `toIfNotNull`; `mergeWith(override, ignoreNulls = false, deepCopy = true)` performs iterative deep override merges with optional null-skipping and shallow branch cloning; `putAt` validates the entire path before mutating (container conflict checks, negative-index underflow guards, list-padding caps); `deepCopy` / `Json.copy` deeply clone maps, lists, sets, sequences, and object/primitive arrays.
- **Linear-Space Myers LCS Diff & All-or-Nothing `applyDiff`:** Compares numbers by mathematical value, aligns large lists in $O(N+M)$ memory at any edit distance with optional `matchBy` identity matching, and stages `applyDiff` on a full `deepCopy` ($O(\text{document})$) so failed patches leave documents completely untouched.

---

## Installation

### Gradle (via JitPack)

1. Add JitPack to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

2. Add the dependency in `build.gradle.kts`:

**JVM / Android:**
```kotlin
dependencies {
    implementation("com.github.mdmrhjz:jsonlite:v0.8.3")
}
```

**Kotlin Multiplatform (`commonMain`):**
```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("com.github.mdmrhjz:jsonlite:v0.8.3")
        }
    }
}
```

---

## Quick Start

### 1. Parse & Navigate (`Json.parseObject`, `pick`, Typed Readers)

```kotlin
val doc = Json.parseObject(
    """
    {
      "hosts": {
        "192.168.1.1": { "port": 8080, "tag[0]": "primary" }
      },
      "users": [
        { "id": 1, "first.name": "Ada",   "roles": ["admin", "dev"] },
        { "id": 2, "first.name": "Grace", "roles": ["ops"] }
      ]
    }
    """.trimIndent()
)

val firstUser = doc.str("""users[0]."first.name"""")          // "Ada"
val lastUser  = doc.str("users[-1]['first.name']")            // "Grace"
val allNames  = doc.pick("""users[*]."first.name"""")         // ["Ada", "Grace"]
val sliced    = doc.pick("users[0..1].id")                    // [1, 2]
val port      = doc.int("""hosts."192.168.1.1".port""")       // 8080
val tag       = doc.str("""hosts['192.168.1.1']["tag[0]"]""") // "primary"
val firstHost = doc.obj("hosts['192.168.1.1']")               // {port=8080, tag[0]="primary"}
val userRoles = doc.list("users[0].roles")                    // ["admin", "dev"]
val allRoles  = doc.findAll("roles")                          // [["admin", "dev"], ["ops"]]
```

*(Top-level `parseJsonObject` and `parseJsonAny` remain available as direct aliases to `Json.parseObject` and `Json.parseAny`.)*

### 2. Untyped `Any?` Values (`Json` Namespace & `withJson`)

Because top-level extensions stay strictly on `JMap` / `JMMap` / `List<JMap>` / `Sequence<JMap>`, your IDE autocomplete on ordinary Kotlin types stays clean. Use `Json.*` for universal operations and `withJson { ... }` when navigating untyped `Any?` or root-level arrays:

```kotlin
val raw: Any? = Json.parseAny("""[{"user": {"name": "Ada"}}]""")

val name = withJson { raw.str("[0].user.name") } // "Ada"
val copy = Json.copy(raw)
val json = Json.stringify(copy)
```

### 3. Idiomatic Filtering, Grouping, Lazy Sequences & Joins

Combine `objs`, fluent `innerJoin` / `leftJoin`, and `sumExact` directly with Kotlin's standard collection and `Sequence` functions:

```kotlin
// Eager join + Kotlin stdlib groupBy + lossless sumExact
val revenueByTier = db.objs("orders")
    .filter { it.str("status") == "paid" }
    .innerJoin(db.objs("customers"), leftPath = "customerId", rightPath = "id", asKey = "customer")
    .groupBy { it.str("customer.tier") ?: "unknown" }
    .map { (tier, rows) ->
        shape {
            "tier" to tier
            "orders" to rows.size
            "revenue" to rows.sumExact("amount")
        }
    }
    .sortedByDescending { it.num("revenue") }

// Lazy zero-copy pipeline: short-circuits at 3 matches and streams directly to JSON
val top3Json = db.objs("users").asSequence()
    .innerJoin(db.objs("profiles").asSequence(), leftPath = "id", rightPath = "userId", asKey = "profile")
    .filter { it.bool("active") == true }
    .take(3)
    .toJsonString()
```

> **Tip (Grouping Mixed Numbers):** Standard Kotlin `groupBy { it["id"] }` treats `1`, `1L`, `1.0`, and `JsonNumber("1.00")` as distinct keys. Wrap untyped numeric keys with `Json.key(...)`—e.g. `rows.groupBy { Json.key(it["id"]) }` or `rows.distinctBy { Json.key(it["id"]) }`—so numerically equal values group together across JVM, Native, JS, and Wasm.

### 4. Build, Mutate & Merge (`shape`, `putAt`, `removeAt`, `mergeWith`)

`shape` inherits `JsonScope` automatically (no `withJson` needed inside), supports `toIfNotNull`, and accepts `deepCopy = true` when reshaping existing documents:

```kotlin
val config = shape {
    "service" to "gateway"
    """routes."/api/v1.0".timeoutMs""" to 3000
    "routes['/api/v1.0'].methods[0]" to "GET"
    "routes['/api/v1.0'].methods[1]" to "POST"
}

config.putAt("tls.enabled", true)
config.removeAt("routes['/api/v1.0'].methods[0]")

// Deep override merge (not RFC 7396: explicit nulls overwrite by default, never delete keys)
val finalConfig = config.mergeWith(
    override = shape {
        "tls.minVersion" to "1.3"
        "tls.enabled" to null // skipped when ignoreNulls = true
    },
    ignoreNulls = true, // skips null map entries at every depth; list nulls stay intact
    deepCopy = true     // default true for isolation; set false to shallow-clone only merged branches
)

println(finalConfig.toJsonString(pretty = true))
```

> **Note (`shape` `to` shadowing):** Inside `shape { ... }`, `ShapeBuilder.to` shadows Kotlin's `kotlin.to` (`Pair`). Use `Pair("a", 1)` explicitly if you need a `Pair` inside a `shape` block (otherwise `listOf("a" to 1)` writes `"a": 1` onto the root object and yields `List<Unit>`).

### 5. Structural Diff & Atomic Patch (`diff`, `applyDiff`)

```kotlin
val diffs = before.diff(
    after,
    listMode = ListDiffMode.LCS,
    matchBy = { it["id"] }
)

diffs.forEach { d ->
    println("[${d.kind}] ${d.path}: ${d.oldValue} -> ${d.newValue}")
}

// All-or-nothing in-place patch (staged on a full deepCopy before commit)
val patched = before.deepCopy().applyDiff(diffs)
check(patched == after)
```

> **Note (`applyDiff` staging & references):** Staging on a full `deepCopy` guarantees atomicity at $O(\text{document})$ cost. While the top-level receiver stays the same map instance, committing replaces every nested map and list inside it—so previously saved child references (e.g., `val profile = doc["profile"]`) will still point to the old unpatched objects.

### 6. Exact Decimal Arithmetic (`NumberMode.EXACT`, `JsonNumber`)

```kotlin
val invoice = Json.parseObject(
    """{"subtotal": 19.95, "tax": 1.05, "txId": 999999999999999999999999999999}""",
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val total = invoice.num("subtotal")!! + invoice.num("tax")!! // JsonNumber("21.00")
val txId  = invoice.num("txId")                              // JsonNumber("999999999999999999999999999999")
check(total.numericallyEquals(JsonNumber("21")))             // true (numeric equality)
println(invoice.toJsonString())                              // Exact lexical tokens preserved
```

> **Numeric Notes:**
> - **`==` vs. `numericallyEquals`:** `JsonNumber` equality (`==`) is lexical (`JsonNumber("21.00") != JsonNumber("21")`) to guarantee lossless round-tripping, and `+` / `-` / `sumExact` preserve decimal scale (trailing zeros). Compare computed totals by value with `numericallyEquals(...)` or `Json.equals(...)`, and group/deduplicate with `Json.key(...)`.
> - **Safety limit:** Exact addition/subtraction (`+`, `-`, `sumExact`) enforce a 100,000-digit expansion cap (throwing `IllegalArgumentException` on extreme exponents like `1e999999999 + 1` to prevent OOM).
> - **Prefer `Double` or `JsonNumber` over `Float`:** JSON has no 32-bit float type, and `Float` formatting/erasure differs between JVM/Native and Kotlin/JS (`Float.toString()` vs. widened binary32 `Double` values in `Json.equals`).

> Looking for production-ready recipes? See **[docs/EXAMPLES.md](docs/EXAMPLES.md)** for full walkthroughs covering e-commerce cart syncing, relational JSON rollups, polymorphic API responses, Kubernetes config drift, PII log redaction, webhook normalization, snapshot testing, lazy high-throughput pipelines, short-circuiting log triage, and mapping typed domain classes at the boundaries.

---

## Path Syntax Reference

All path-accepting APIs (`pick`, typed readers, `list`, `obj`, `objs`, `putAt`, `removeAt`, `shape`, and `applyDiff`) share a single character-level lexer:

| Syntax                        | Example                                | Read (`pick` / `objs`) | Write (`putAt` / `removeAt`) |
|:------------------------------|:---------------------------------------|:----------------------:|:----------------------------:|
| Simple key ($O(1)$ fast path) | `name`                                 |          Yes           |             Yes              |
| Nested unquoted key           | `org.users[0].name`                    |          Yes           |             Yes              |
| Dot-quoted key                | `hosts."192.168.1.1".port`             |          Yes           |             Yes              |
| Bracket-quoted key            | `hosts['192.168.1.1']["tag[0]"]`       |          Yes           |             Yes              |
| Backslash-escaped key         | `hosts.192\.168\.1\.1.port`            |          Yes           |             Yes              |
| Empty string key              | `"".secret`, `''`                      |          Yes           |             Yes              |
| Negative index                | `users[-1].email`                      |          Yes           |  Yes (throws on underflow)   |
| Multi-dimensional array       | `matrix[1][2]`                         |          Yes           |             Yes              |
| Wildcard projection           | `users[*].name`                        |  Yes (preserves nest)  |              —               |
| Inclusive slice               | `users[0..2].id`, `users[-2..-1]`      |          Yes           |              —               |
| Multi-index                   | `users[0, 2, -1].id`                   |          Yes           |              —               |
| Root-level list               | `objs("")` or `[0].title` (`withJson`) |          Yes           |              —               |

> **Note:** `objs("")` is the **only** method where `""` means *"this root list"* (when called on a `List`); every other read method (`pick("")`, `obj("")`, `list("")`, `str("")`, etc.) returns `null` for `""`. To read a literal `""` map key, quote it (`"\"\""` or `"''"`). To flatten nested arrays, chain Kotlin's `.flatMap` (`doc.objs("depts").asSequence().flatMap { it.objs("employees").asSequence() }`).
>
> See **[docs/PATH_SYNTAX.md](docs/PATH_SYNTAX.md)** for a complete visual walkthrough on root objects, root lists, nested arrays, and mutation paths.

---

## Parser Options & Safety

```kotlin
val options = JsonParseOptions(
    maxDepth = 512,                     // Default 512; internally capped at 4096 (fully iterative)
    numberMode = NumberMode.STANDARD,   // STANDARD: Int/Long/Double (rounds >15-17 sig-digit decimals; JsonNumber on >64-bit int, -0, overflow/underflow)
                                        // EXACT: all decimal & scientific tokens stay lossless JsonNumber
    strictSurrogates = true             // true = throw on unpaired \uD800..\uDFFF, false = emit \uFFFD
)
```

Malformed inputs throw `JsonParseException(message, position)` with the exact zero-based character index where parsing failed.

---

## API Overview

| API                                                      | Receiver / Scope                                             | Description                                                                                                                |
|:---------------------------------------------------------|:-------------------------------------------------------------|:---------------------------------------------------------------------------------------------------------------------------|
| `Json.parseObject` / `Json.parseAny`                     | `Json` *(+ top-level aliases)*                               | Iterative RFC 8259 parsing with UTF-8 BOM, depth cap, and `NumberMode` control.                                            |
| `Json.stringify(value, pretty, indent)`                  | `Json`                                                       | Iterative, cycle-safe serialization for any `Any?` (including `Sequence`, primitive arrays, `JsonNumber`).                 |
| `Json.copy(value)`                                       | `Json`                                                       | Iterative, cycle-safe deep clone for any `Any?` (maps, lists, sets, sequences, object & primitive arrays).                 |
| `Json.equals(left, right)` / `Json.key(value)`           | `Json`                                                       | Value-based structural equality and canonical hashable key (`1 == 1L == 1.0 == JsonNumber("1.00")`, cross-platform `NaN`). |
| `pick(path)`                                             | `JMap`                                                       | Evaluates a read path supporting wildcards, slices, negative indices, and quoted keys.                                     |
| `str` / `int` / `long` / `dbl` / `num` / `bool` / `list` / `obj` | `JMap`                                               | Strict, non-wrapping, null-safe typed path extractors (`list` returns `List<Any?>?`, `obj` returns `JMap?`).               |
| `objs(path)`                                             | `JMap`                                                       | Zero-copy read-only `List<JMap>` view of objects in the array at `path` (safe to initialize concurrently; do not mutate the source list). |
| `walk()` / `findAllSeq(key)` / `findAll(key)`            | `JMap`                                                       | Iterative, cycle-safe live DFS tree walk (`JsonNode` with lazy `.path`) and recursive search (materialize `.toList()` before mutating). |
| `toJsonString(pretty, indent)`                           | `JMap`, `List<JMap>`, `Sequence<JMap>`                       | Direct JSON serialization (`Sequence<JMap>` streams without intermediate list or `deepCopy`).                              |
| `deepCopy()` / `mergeWith(override, ignoreNulls, deepCopy)` | `JMap` *(+ `List<JMap>.deepCopy`)*                        | Iterative, cycle-safe deep clone and deep override merge (`ignoreNulls = false`, `deepCopy = true` by default).            |
| `putAt(path, value)` / `removeAt(path)`                  | `JMMap`                                                      | Atomic in-place mutation with container conflict checks and list-padding limits.                                           |
| `diff(other, listMode, matchBy)` / `applyDiff(diffs)`    | `JMap` / `JMMap`                                             | Iterative structural diffing (`INDEX` or linear-space Myers `LCS`) and atomic `deepCopy`-staged patching.                  |
| `innerJoin(...)` / `leftJoin(...)`                       | `Sequence<JMap>`, `Iterable<JMap>`                           | Lazy zero-copy (`Sequence`) or eager isolated (`Iterable`) hash joins with path shorthands or `JsonScope` lambdas.         |
| `sumExact(path)` / `sumExactOf { ... }` / `sum()`        | `Iterable<JMap>`, `Sequence<JMap>`, `JsonNumber` collections | Lossless exact decimal summation with zero floating-point drift.                                                           |
| `shape(deepCopy = false) { ... }`                        | Top-level (`ShapeBuilder : JsonScope`)                       | Path-based builder DSL with `to`, `toIfNotNull`, optional deep-copy isolation, and implicit `JsonScope`.                   |
| `withJson { ... }` / `JsonScope`                         | Opt-in scope                                                 | Exposes `pick`, typed readers (`str`..`obj`), `objs`, `walk`, and `findAll`/`findAllSeq` on nullable `Any?`.               |

---

## Architecture

`jsonlite` consists of 12 single-responsibility `commonMain` files under `jsonlite/`:

- `JsonTypes.kt` — `JMap`, `JMMap`, `MAX_TRAVERSAL_DEPTH`, `NumberMode`, `JsonParseOptions`, `JsonParseException`, and `Json` namespace
- `JsonScope.kt` — Opt-in `JsonScope` interface and `withJson { ... }` helper for nullable `Any?` values
- `JsonNumber.kt` — `JsonNumber`, RFC 8259 validator, exact decimal arithmetic, `sumExact`/`sumExactOf`/`sum`, and iterative canonical equality/key normalization
- `JsonPath.kt` — Character-level path lexer, `isSimpleKey` fast path, key quoting/escaping, and index resolution
- `JsonParser.kt` — Iterative heap-stack RFC 8259 parser with 2-way key cache, exact zero-alloc integer/`Double` fast paths, UTF-8 BOM, and surrogate validation
- `JsonSerializer.kt` — Iterative, cycle-safe serializer with direct `Sequence` streaming, primitive arrays, and lone-surrogate escaping
- `JsonWalk.kt` — Lazy iterative `walk(): Sequence<JsonNode>`, `findAllSeq(key)`, and `findAll(key)`
- `JsonQuery.kt` — `JMap` path `pick`, strict typed readers (`str`..`obj`), and zero-copy `FilteredObjList`-backed `objs`
- `JsonJoin.kt` — Fluent `innerJoin` / `leftJoin` on `Sequence<JMap>` and `Iterable<JMap>` with zero-copy `JoinedRowView` overlays
- `JsonBuilder.kt` — `shape(deepCopy = false) { ... }` DSL (`ShapeBuilder : JsonScope`)
- `JsonMutate.kt` — Iterative `deepCopy` (maps, lists, sets, sequences, arrays), atomic `putAt`, `removeAt`, and iterative `mergeWith(override, ignoreNulls, deepCopy)`
- `JsonDiff.kt` — Iterative `diff` (`INDEX` & linear-space Myers `LCS` with `matchBy`) and all-or-nothing `applyDiff`

---

## License

MIT