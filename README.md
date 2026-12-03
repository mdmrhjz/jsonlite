# jsonlite

[![CI](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml/badge.svg)](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/mdmrhjz/jsonlite.svg)](https://jitpack.io/#mdmrhjz/jsonlite)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.0-7F52FF.svg?logo=kotlin)](https://kotlinlang.org)
[![KMP](https://img.shields.io/badge/Kotlin%20Multiplatform-commonMain-blue.svg)](https://kotlinlang.org/docs/multiplatform.html)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

A lightweight, **zero-dependency Kotlin Multiplatform** JSON toolkit for parsing, walking, streaming, querying, joining, aggregating, shaping, mutating, and structurally diffing schemaless JSON—built directly on standard Kotlin `Map` and `List` collections.

Designed for **Android, JVM, iOS, macOS, Linux, JS, and Wasm** with zero reflection, zero code generation, and zero `java.*` imports.

---

## Why `jsonlite`?

When you have a strict, static API contract, `kotlinx.serialization` is great. When you are inspecting messy third-party webhooks, joining and aggregating JSON payloads, streaming deeply nested trees, merging layered configs, redacting telemetry logs, writing test fixtures, or diffing dynamic JSON state, defining dozens of `@Serializable` data classes just gets in the way.

```kotlin
// Before (org.json / manual casting)
val root = JSONObject(rawJson)
val users = root.getJSONArray("users")
val names = (0 until users.length()).map { i ->
    users.getJSONObject(i).getString("first.name")
}

// After (jsonlite)
val names = parseJsonObject(rawJson).pick("""users[*]."first.name"""")
```

### When to use `jsonlite` vs. `kotlinx.serialization`

| Use Case | `jsonlite` | `kotlinx.serialization` |
| :--- | :---: | :---: |
| Schemaless / dynamic / evolving JSON | **Best fit** | Verbose (`JsonObject` wrappers) |
| Deep path queries, wildcards, slices (`[*]`, `[0..2]`) | **Built-in** | Manual traversal |
| Fused lazy streaming & tree walking (`stream`, `streamAll`, `walk`) | **Built-in** | Not included |
| SQL-like `query`, `innerJoin`/`leftJoin`, `groupBy`, `having` | **Built-in** | Not included |
| Structural diffing & atomic patching (`INDEX` / Myers `LCS` + `matchBy`) | **Built-in** | Not included |
| Layered config merging with deep-copy isolation | **Built-in** | Manual |
| Strictly typed DTOs & compile-time schema enforcement | Use `kotlinx.serialization` | **Best fit** |
| Zero-dependency / no compiler plugin required | **Yes** | Requires Gradle plugin |

---

## Core Features

- **Pure Kotlin Multiplatform (`commonMain`):** Zero external dependencies and zero `java.*` imports, tested across JVM, Linux Native, and Kotlin/JS (Node.js).
- **100% Iterative, Stack-Safe & Cycle-Safe Engine:** Parsing, serialization, `deepCopy`, `mergeWith`, `diff`, `walk`, `findAll`, and key normalization all run on explicit heap stacks—never throwing `StackOverflowError` on deep structures, rejecting circular references cleanly, and sharing a unified `4096` nesting-depth ceiling.
- **Fused Lazy Pipeline (`JsonStream`) & Zero-Copy Views:** Path projections (`depts[*].employees[*]`), recursive tree walks (`walk`, `findAllSeq`, `streamAll`), hash joins (`JoinedRowView` $O(1)$ overlays), filters, deduplication, pagination, grouping, and serialization fuse into a single pull-based pipeline. Unsorted pipelines short-circuit immediately on `limit` / `firstOrNull` / `any`, and non-materializing terminals (`count`, `any`, `forEach`, `toJsonString`) perform zero `deepCopy()` calls.
- **Strict RFC 8259 Parser & Portable Serializer:** Accepts optional UTF-8 BOM, enforces valid number grammar, preserves `-0` and decimal underflows/overflows without silent loss, validates UTF-16 surrogate pairs (`strictSurrogates`), escapes lone surrogates on output, preserves `-0.0` even on Kotlin/JS, and streams `JsonStream` directly to JSON text.
- **Lossless `JsonNumber` Arithmetic:** Exact $O(N)$ numeric comparison (`compareTo`, `numericallyEquals`), drift-free `+`, `-`, and unary `-` arithmetic across integers, decimals, and scientific notation, plus cross-platform canonical handling of `NaN` and `±Infinity`.
- **Clean Autocomplete (`Map`/`List` Top-Level + Implicit DSL `JsonScope`):** Path and query extensions live directly on `Map<*, *>` and `List<*>` without polluting global `Any?` autocomplete. Every DSL receiver (`shape`, `query`, `stream`, `groupBy`, `where`, `select`, and `JsonStream` callbacks) automatically implements `JsonScope`, so `withJson { ... }` is only needed for untyped `Any?` values outside a DSL.
- **Expressive Path Engine (`pick`) & Strict Accessors:** Dot notation, negative indices (`[-1]`), wildcards (`[*]`), inclusive slices (`[0..2]`, `[-2..-1]`), multi-index lookups (`[0, 2]`), root-level lists (`[0].id`), and quoted/escaped keys (`hosts."192.168.1.1".port`). Typed `int()`/`long()` accessors never wrap or saturate.
- **SQL-Like Query, Join & Aggregation DSL (`query`, `stream`, `groupBy`, `groupQuery`, `groupStream`):** Composable `where`/`anyOf`/`allOf` filters, lazy $O(N+M)$ hash `innerJoin`/`leftJoin` (accepting lists, paths, or other `JsonStream`s, with alias collision checks and value-based numeric key matching), nulls-last `orderBy`/`orderByDesc`, `distinctBy`, `offset`/`limit`, `select` projections, `having`, and zero-allocation overflow-checked aggregates (`sumInt`, `sumLong`, `sumDouble`, `sumExact`, `avgOf`, `minOf`, `maxOf`, `collect`).
- **Concise Builder DSL (`shape`) & Atomic Mutation (`putAt`, `removeAt`, `mergeWith`, `deepCopy`):** `shape` supports `to`, `toIfNotNull`, and automatic `JsonStream` materialization; `putAt` validates the entire path before mutating (strict container conflict checks, negative-index underflow checks, and list-padding caps); `deepCopy` deeply clones maps, lists, streams, sets/iterables, `Array<*>`, and all Kotlin primitive arrays so mutations never alias back.
- **Linear-Space Myers LCS Diff & All-or-Nothing `applyDiff`:** Compares numbers by mathematical value, aligns large lists in $O(N+M)$ space at any edit distance with optional `matchBy` object identity, and stages `applyDiff` on a working copy so failed patches leave documents completely untouched.

---

## Installation

### Gradle (via JitPack)

1. Add JitPack to your `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

2. Add the dependency to your `build.gradle.kts`:

**JVM / Android:**
```kotlin
dependencies {
    implementation("com.github.mdmrhjz:jsonlite:v0.6.0")
}
```

**Kotlin Multiplatform (`commonMain`):**
```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("com.github.mdmrhjz:jsonlite:v0.6.0")
        }
    }
}
```

---

## Quick Start

### 1. Parse & Query (`pick`)

```kotlin
val doc = parseJsonObject(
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
val allRoles  = doc.findAll("roles")                          // [["admin", "dev"], ["ops"]]
```

### 2. Navigating Untyped `Any?` Values (`withJson` / `JsonScope`)

Path and query extensions are top-level on `Map<*, *>` and `List<*>` so global `Any?` autocomplete stays clean. Inside any DSL (`shape`, `query`, `stream`, `groupBy`, `select`), `JsonScope` is already inherited automatically. Outside a DSL, opt in with `withJson { ... }`:

```kotlin
val raw: Any? = parseJsonAny("""[{"user": {"name": "Ada"}}]""")

val name = withJson {
    raw.str("[0].user.name") // "Ada"
}
```

### 3. SQL-Like Query, Join & Group-By (`query`, `groupBy`)

```kotlin
val report = db.groupBy("orders", { it.str("customer.tier") ?: "unknown" }) {
    innerJoin(
        doc = db,
        rightPath = "customers",
        onLeft = { it.int("customerId") },
        onRight = { it.int("id") },
        asKey = "customer"
    )
    where { it.str("status") == "paid" }
    having { it.count >= 2 }
    orderByDesc { it.sumExact("amount") }
    select {
        "tier" to group.key
        "orders" to group.count
        "revenue" to group.sumExact("amount") // Lossless JsonNumber sum
    }
}
```

### 4. Fused Lazy Streaming & Tree Walking (`stream`, `streamAll`, `groupStream`, `walk`)

Use `stream`, `streamAll`, `groupStream`, and `walk` when you want lazy, pull-based execution that short-circuits on `limit`/`firstOrNull` and avoids intermediate allocations:

```kotlin
// Lazy stream-to-stream join + groupBy — nothing runs until a terminal is called
val proCustomers = db.stream("customers") {
    where { it.str("tier") == "pro" }
}

val summaryStream = db.stream("orders") {
    where { it.str("status") == "paid" }
    innerJoin(proCustomers, { it.int("customerId") }, { it.int("id") }, "customer")
}.groupBy({ it.str("customer.name") ?: "unknown" }) {
    select {
        "name" to group.key
        "total" to group.sumExact("amount")
    }
}

// Stream straight to JSON text with zero intermediate List or deepCopy allocations
println(summaryStream.toJsonString(pretty = true))

// Lazy tree walk — paths are formatted only when `.path` is read
val firstError = doc.walk().firstOrNull { it.key == "level" && it.value == "error" }
println(firstError?.path)
```

### 5. Build, Mutate & Merge (`shape`, `putAt`, `mergeWith`)

`shape` implements `JsonScope` directly (so untyped `Any?` accessors work without `withJson`), supports `toIfNotNull`, and automatically materializes assigned `JsonStream`s:

```kotlin
val config = shape {
    "service" to "gateway"
    """routes."/api/v1.0".timeoutMs""" to 3000
    "routes['/api/v1.0'].methods[0]" to "GET"
    "routes['/api/v1.0'].methods[1]" to "POST"
}

config.putAt("tls.enabled", true)
config.removeAt("routes['/api/v1.0'].methods[0]")

// Deep-merged copy — mutating `finalConfig` never affects `config`
val finalConfig = config.mergeWith(
    shape { "tls.minVersion" to "1.3" }
)

println(finalConfig.toJsonString(pretty = true))
```

### 6. Structural Diff & Atomic Patch (`diff` / `applyDiff`)

```kotlin
val diffs = before.diff(
    after,
    listMode = ListDiffMode.LCS,
    matchBy = { it["id"] }
)

diffs.forEach { d ->
    println("[${d.kind}] ${d.path}: ${d.oldValue} -> ${d.newValue}")
}

// All-or-nothing in-place patch (staged on a working copy before commit)
val patched = before.deepCopy().applyDiff(diffs)
check(patched == after)
```

### 7. Exact Numeric Precision & Arithmetic (`NumberMode.EXACT`, `JsonNumber`)

```kotlin
val invoice = parseJsonObject(
    """{"subtotal": 19.95, "tax": 1.05, "txId": 999999999999999999999999999999}""",
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val total = invoice.num("subtotal")!! + invoice.num("tax")!! // JsonNumber("21.00")
val txId  = invoice.num("txId")                              // JsonNumber("999999999999999999999999999999")
println(invoice.toJsonString())                              // Exact lexical tokens preserved
```

> Looking for full-scale production recipes? See **[docs/EXAMPLES.md](docs/EXAMPLES.md)** for real-world walkthroughs covering e-commerce cart syncing, relational JSON reporting with joins and `groupBy`, polymorphic `withJson` payload handling, Kubernetes config drift, PII log redaction, webhook normalization, snapshot testing, fused lazy streaming, and recursive log triage.

---

## Path Syntax Reference

All path-accepting functions (`pick`, typed readers, `stream`, `putAt`, `removeAt`, `shape`, and `applyDiff`) share a single character-level lexer:

| Syntax | Example | Read (`pick` / `stream`) | Write (`putAt` / `removeAt`) |
| :--- | :--- | :---: | :---: |
| Unquoted key | `org.users[0].name` | Yes | Yes |
| Dot-quoted key | `hosts."192.168.1.1".port` | Yes | Yes |
| Bracket-quoted key | `hosts['192.168.1.1']["tag[0]"]` | Yes | Yes |
| Backslash-escaped key | `hosts.192\.168\.1\.1.port` | Yes | Yes |
| Empty string key | `"".secret` | Yes | Yes |
| Negative index | `users[-1].email` | Yes | Yes (throws on underflow) |
| Multi-dimensional array | `matrix[1][2]` | Yes | Yes |
| Wildcard fan-out | `depts[*].employees[*]` | Yes (lazy in `stream`) | — |
| Inclusive slice | `users[0..2].id`, `users[-2..-1]` | Yes (lazy in `stream`) | — |
| Multi-index | `users[0, 2, -1].id` | Yes (lazy in `stream`) | — |
| Root-level list | `[0].title` | Yes | — |

---

## Parser Options & Safety

```kotlin
val options = JsonParseOptions(
    maxDepth = 512,                     // Default 512; internally capped at 4096 (fully iterative)
    numberMode = NumberMode.STANDARD,   // STANDARD (Int/Long/Double + JsonNumber fallback) or EXACT (JsonNumber)
    strictSurrogates = true             // true = throw on unpaired \uD800..\uDFFF, false = emit \uFFFD
)
```

Syntax errors throw `JsonParseException(message, position)` with the exact zero-based character index where parsing failed.

---

## API Overview

| Function / Type | Description |
| :--- | :--- |
| `parseJsonObject(json, options)` | Iteratively parses a JSON object into a mutable `LinkedHashMap<String, Any?>` (`JMMap`). |
| `parseJsonAny(json, options)` | Iteratively parses any valid JSON root value (object, array, string, number, boolean, `null`). |
| `Any?.toJsonString(pretty, indent)` | Iterative, cycle-safe JSON serializer supporting `JsonStream`, primitive arrays, lone-surrogate escaping, and `JsonNumber`. |
| `JsonNumber` | Lossless KMP number token with exact `compareTo`, `numericallyEquals`, `+`, `-`, and unary `-`. |
| `Map<*, *>.pick(path)` / `List<*>.pick(path)` | Evaluates a read path supporting wildcards, slices, negative indices, and quoted keys. |
| `str` / `int` / `long` / `dbl` / `num` / `bool` / `objs` | Strict, non-wrapping, null-safe typed path extractors on `Map<*, *>` and `List<*>`. |
| `walk()` / `findAllSeq(key)` / `findAll(key)` | Iterative, cycle-safe lazy tree walk (`Sequence<JsonNode>` with on-demand `.path`) and recursive key search. |
| `stream(path)` / `List<*>.jsonStream()` / `streamAll(key)` | Opens a lazy, fused `JsonStream` over paths, root lists, or recursive tree searches. |
| `JsonStream` | Reusable lazy pipeline supporting `.query`, `.groupBy`, `.where`, `.distinctBy`, `.offset`, `.limit`, `.select`, and terminals (`toList`, `asSequence`, `firstOrNull`, `count`, `any`, `forEach`, `toJsonString`). |
| `withJson { ... }` / `JsonScope` | Opt-in scope exposing `pick`, typed getters, `walk`, `findAll`, `stream`, `query`, and `groupBy` on nullable `Any?` (inherited automatically inside every DSL). |
| `query(path) { ... }` / `List<*>.query { ... }` | Row-level SQL-like query DSL with `innerJoin`, `leftJoin`, `where`/`anyOf`/`allOf`, `orderBy`, `distinctBy`, `offset`/`limit`, and `select`. |
| `groupBy(path, key) { ... }` / `groupStream(...)` / `List<*>.groupQuery(key) { ... }` | Group-by & aggregation DSL with `having`, `sumInt`, `sumLong`, `sumDouble`, `sumExact`, `avgOf`, `minOf`, `maxOf`, and `collect`. |
| `shape { ... }` | Path-based DSL (`JsonScope`) for constructing nested JSON objects and arrays (`to`, `toIfNotNull`, and automatic `JsonStream` materialization). |
| `JMMap.putAt(path, value)` / `removeAt(path)` | Atomic in-place mutation with container conflict checks and list-padding limits. |
| `JMap.mergeWith(override)` / `Any?.deepCopy()` | Iterative, cycle-safe deep merge and deep clone (including streams, arrays, and sets) with full isolation. |
| `JMap.diff(other, listMode, matchBy)` | Iterative structural diffing (`INDEX` or linear-space Myers `LCS` with `matchBy` and value-based numeric equality). |
| `JMMap.applyDiff(diffs)` | All-or-nothing in-place patch application to reproduce the target JSON structure. |

---

## Architecture

The entire library consists of 15 small, focused `commonMain` files under `jsonlite/`:

- `JsonTypes.kt` — `JMap`, `JMMap`, `MAX_TRAVERSAL_DEPTH`, `NumberMode`, `JsonParseOptions`, `JsonParseException`
- `JsonScope.kt` — `JsonScope` interface (inherited by all DSL receivers) and `withJson { ... }` helper for nullable `Any?` receivers
- `JsonNumber.kt` — `JsonNumber`, RFC 8259 validator, exact decimal arithmetic, and iterative canonical numeric equality
- `JsonPath.kt` — Character-level path lexer, key quoting/escaping, and index resolution
- `JsonParser.kt` — Zero-dependency RFC 8259 iterative heap-stack parser with UTF-8 BOM and surrogate validation
- `JsonSerializer.kt` — Iterative, cycle-safe serializer with direct `JsonStream` streaming, primitive arrays, and lone-surrogate escaping
- `JsonWalk.kt` — Lazy iterative `walk(): Sequence<JsonNode>`, `findAllSeq(key)`, `findAll(key)`, and object unpacking for `streamAll`
- `JsonQuery.kt` — `Map`/`List` `pick`, strict typed readers, and lazy `evalObjSequence` path streaming
- `JsonBuilder.kt` — `shape { ... }` DSL (`ShapeBuilder : JsonScope`)
- `JsonMutate.kt` — Iterative `deepCopy` (maps, lists, streams, sets, arrays), atomic `putAt`, `removeAt`, and iterative `mergeWith`
- `JsonQueryScopes.kt` — `FilterScope : JsonScope`, `RelationalScope`, zero-copy `JoinedRowView` overlays, lazy streaming hash joins, and nulls-last comparators
- `JsonStream.kt` — First-class lazy `JsonStream` pipeline and `stream` / `jsonStream` / `streamAll` entry points
- `JsonQueryBuilder.kt` — Row-level `query`, `QueryBuilder`, and `ProjectionScope : JsonScope`
- `JsonGroupQuery.kt` — `groupBy`, `groupQuery`, `groupStream`, `QueryGroup` zero-allocation overflow-safe aggregates, `GroupQueryBuilder`, and `GroupProjectionScope : JsonScope`
- `JsonDiff.kt` — Iterative `diff` (`INDEX` & linear-space Myers `LCS` with `matchBy`) and all-or-nothing `applyDiff`

---

## License

MIT