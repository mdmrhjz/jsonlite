# jsonlite

[![CI](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml/badge.svg)](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/mdmrhjz/jsonlite.svg)](https://jitpack.io/#mdmrhjz/jsonlite)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.0-7F52FF.svg?logo=kotlin)](https://kotlinlang.org)
[![KMP](https://img.shields.io/badge/Kotlin%20Multiplatform-commonMain-blue.svg)](https://kotlinlang.org/docs/multiplatform.html)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

A lightweight, **zero-dependency Kotlin Multiplatform** JSON toolkit for parsing, querying, joining, aggregating, shaping, mutating, and structurally diffing schemaless JSON—built directly on standard Kotlin `Map` and `List` collections.

Designed for **Android, JVM, iOS, macOS, Linux, JS, and Wasm** with zero reflection, zero code generation, and zero `java.*` imports.

---

## Why `jsonlite`?

When you have a strict, static API contract, `kotlinx.serialization` is great. When you are inspecting messy third-party webhooks, joining and aggregating JSON payloads, merging layered configs, redacting telemetry logs, writing test fixtures, or diffing dynamic JSON state, defining dozens of `@Serializable` data classes just gets in the way.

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
| SQL-like `query`, `innerJoin`/`leftJoin`, `groupBy`, `having` | **Built-in** | Not included |
| Structural diffing & atomic patching (`INDEX` / Myers `LCS` + `matchBy`) | **Built-in** | Not included |
| Layered config merging with deep-copy isolation | **Built-in** | Manual |
| Strictly typed DTOs & compile-time schema enforcement | Use `kotlinx.serialization` | **Best fit** |
| Zero-dependency / no compiler plugin required | **Yes** | Requires Gradle plugin |

---

## Core Features

- **Pure Kotlin Multiplatform (`commonMain`):** Zero external dependencies and zero `java.*` imports, tested across JVM, Linux Native, and Kotlin/JS (Node.js).
- **100% Iterative, Stack-Safe & Cycle-Safe Engine:** Parsing, serialization, `deepCopy`, `mergeWith`, `diff`, `findAll`, and key normalization all run on explicit heap stacks—never throwing `StackOverflowError` on deep structures, rejecting circular references cleanly, and sharing a unified `4096` nesting-depth ceiling.
- **Strict RFC 8259 Parser & Portable Serializer:** Accepts optional UTF-8 BOM, enforces valid number grammar, preserves `-0` and decimal underflows/overflows without silent loss, validates UTF-16 surrogate pairs (`strictSurrogates`), escapes lone surrogates on output, and preserves `-0.0` even on Kotlin/JS.
- **Lossless `JsonNumber` Arithmetic:** Exact $O(N)$ numeric comparison (`compareTo`, `numericallyEquals`), drift-free `+`, `-`, and unary `-` arithmetic across integers, decimals, and scientific notation, plus cross-platform canonical handling of `NaN` and `±Infinity`.
- **Clean Autocomplete (`Map`/`List` Top-Level + Opt-In `JsonScope`):** Path and query extensions live directly on `Map<*, *>` and `List<*>` without polluting global `Any?` autocomplete. Wrap untyped `Any?` values (such as `parseJsonAny` results) in `withJson { ... }` whenever needed.
- **Expressive Path Engine (`pick`) & Strict Accessors:** Dot notation, negative indices (`[-1]`), wildcards (`[*]`), inclusive slices (`[0..2]`, `[-2..-1]`), multi-index lookups (`[0, 2]`), root-level lists (`[0].id`), and quoted/escaped keys (`hosts."192.168.1.1".port`). Typed `int()`/`long()` accessors never wrap or saturate.
- **SQL-Like Query, Join & Aggregation DSL (`query`, `groupBy`, `groupQuery`):** Composable `where`/`anyOf`/`allOf` filters, $O(N+M)$ hash `innerJoin`/`leftJoin` (with alias collision checks and value-based numeric key matching), nulls-last `orderBy`/`orderByDesc`, `distinctBy`, `offset`/`limit`, `select` projections, `having`, and overflow-checked aggregates (`sumInt`, `sumLong`, `sumDouble`, `sumExact`, `avgOf`, `minOf`, `maxOf`, `collect`).
- **Concise Builder DSL (`shape`) & Atomic Mutation (`putAt`, `removeAt`, `mergeWith`, `deepCopy`):** `putAt` validates the entire path before mutating (strict container conflict checks, negative-index underflow checks, and list-padding caps); `deepCopy` deeply clones maps, lists, sets/iterables, `Array<*>`, and all Kotlin primitive arrays so mutations never alias back.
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
    implementation("com.github.mdmrhjz:jsonlite:v0.5.0")
}
```

**Kotlin Multiplatform (`commonMain`):**
```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("com.github.mdmrhjz:jsonlite:v0.5.0")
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

Path and query extensions are top-level on `Map<*, *>` and `List<*>` so global `Any?` autocomplete stays clean. When working with untyped `Any?` values (like `parseJsonAny` results), opt in with `withJson { ... }`:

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

### 4. Build, Mutate & Merge (`shape`, `putAt`, `mergeWith`)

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

### 5. Structural Diff & Atomic Patch (`diff` / `applyDiff`)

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

### 6. Exact Numeric Precision & Arithmetic (`NumberMode.EXACT`, `JsonNumber`)

```kotlin
val invoice = parseJsonObject(
    """{"subtotal": 19.95, "tax": 1.05, "txId": 999999999999999999999999999999}""",
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val total = invoice.num("subtotal")!! + invoice.num("tax")!! // JsonNumber("21.00")
val txId  = invoice.num("txId")                              // JsonNumber("999999999999999999999999999999")
println(invoice.toJsonString())                              // Exact lexical tokens preserved
```

> Looking for full-scale production recipes? See **[docs/EXAMPLES.md](docs/EXAMPLES.md)** for real-world walkthroughs covering e-commerce cart syncing, relational JSON reporting with joins and `groupBy`, polymorphic `withJson` payload handling, Kubernetes config drift, PII log redaction, webhook normalization, and snapshot testing.

---

## Path Syntax Reference

All path-accepting functions (`pick`, typed readers, `putAt`, `removeAt`, `shape`, and `applyDiff`) share a single character-level lexer:

| Syntax | Example | Read (`pick`) | Write (`putAt` / `removeAt`) |
| :--- | :--- | :---: | :---: |
| Unquoted key | `org.users[0].name` | Yes | Yes |
| Dot-quoted key | `hosts."192.168.1.1".port` | Yes | Yes |
| Bracket-quoted key | `hosts['192.168.1.1']["tag[0]"]` | Yes | Yes |
| Backslash-escaped key | `hosts.192\.168\.1\.1.port` | Yes | Yes |
| Empty string key | `"".secret` | Yes | Yes |
| Negative index | `users[-1].email` | Yes | Yes (throws on underflow) |
| Multi-dimensional array | `matrix[1][2]` | Yes | Yes |
| Wildcard fan-out | `users[*].name` | Yes | — |
| Inclusive slice | `users[0..2].id`, `users[-2..-1]` | Yes | — |
| Multi-index | `users[0, 2, -1].id` | Yes | — |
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
| `Any?.toJsonString(pretty, indent)` | Iterative, cycle-safe JSON serializer supporting primitive arrays, lone-surrogate escaping, and `JsonNumber`. |
| `JsonNumber` | Lossless KMP number token with exact `compareTo`, `numericallyEquals`, `+`, `-`, and unary `-`. |
| `Map<*, *>.pick(path)` / `List<*>.pick(path)` | Evaluates a read path supporting wildcards, slices, negative indices, and quoted keys. |
| `str` / `int` / `long` / `dbl` / `num` / `bool` / `objs` | Strict, non-wrapping, null-safe typed path extractors on `Map<*, *>` and `List<*>`. |
| `Map<*, *>.findAll(key)` / `List<*>.findAll(key)` | Iteratively collects all values matching `key` across the entire tree (cycle- and depth-safe). |
| `withJson { ... }` / `JsonScope` | Opt-in scope exposing `pick`, typed getters, `findAll`, `query`, and `groupBy` on nullable `Any?`. |
| `query(path) { ... }` / `List<*>.query { ... }` | Row-level SQL-like query DSL with `innerJoin`, `leftJoin`, `where`/`anyOf`/`allOf`, `orderBy`, `distinctBy`, `offset`/`limit`, and `select`. |
| `groupBy(path, key) { ... }` / `List<*>.groupQuery(key) { ... }` | Group-by & aggregation DSL with `having`, `sumInt`, `sumLong`, `sumDouble`, `sumExact`, `avgOf`, `minOf`, `maxOf`, and `collect`. |
| `shape { ... }` | Path-based DSL for constructing nested JSON objects and arrays. |
| `JMMap.putAt(path, value)` / `removeAt(path)` | Atomic in-place mutation with container conflict checks and list-padding limits. |
| `JMap.mergeWith(override)` / `Any?.deepCopy()` | Iterative, cycle-safe deep merge and deep clone (including arrays and sets) with full isolation. |
| `JMap.diff(other, listMode, matchBy)` | Iterative structural diffing (`INDEX` or linear-space Myers `LCS` with `matchBy` and value-based numeric equality). |
| `JMMap.applyDiff(diffs)` | All-or-nothing in-place patch application to reproduce the target JSON structure. |

---

## Architecture

The entire library consists of 13 small, focused `commonMain` files under `jsonlite/`:

- `JsonTypes.kt` — `JMap`, `JMMap`, `MAX_TRAVERSAL_DEPTH`, `NumberMode`, `JsonParseOptions`, `JsonParseException`
- `JsonNumber.kt` — `JsonNumber`, RFC 8259 validator, exact decimal arithmetic, and iterative canonical numeric equality
- `JsonPath.kt` — Character-level path lexer, key quoting/escaping, and index resolution
- `JsonParser.kt` — Zero-dependency RFC 8259 iterative heap-stack parser with UTF-8 BOM and surrogate validation
- `JsonSerializer.kt` — Iterative, cycle-safe serializer with primitive array and lone-surrogate escaping
- `JsonQuery.kt` — `Map`/`List` `pick`, strict typed readers, and iterative cycle-safe `findAll`
- `JsonScope.kt` — Opt-in `JsonScope` interface and `withJson { ... }` helper for nullable `Any?` receivers
- `JsonQueryScopes.kt` — Shared `FilterScope` (`where`/`anyOf`/`allOf`), `RelationalScope` (`innerJoin`/`leftJoin`), and nulls-last comparators
- `JsonQueryBuilder.kt` — Row-level `query`, `QueryBuilder`, and `ProjectionScope`
- `JsonGroupQuery.kt` — `groupBy`, `groupQuery`, `QueryGroup` overflow-safe aggregates, `GroupQueryBuilder`, and `GroupProjectionScope`
- `JsonMutate.kt` — Iterative `deepCopy` (maps, lists, sets, arrays), atomic `putAt`, `removeAt`, and iterative `mergeWith`
- `JsonBuilder.kt` — `shape { ... }` DSL
- `JsonDiff.kt` — Iterative `diff` (`INDEX` & linear-space Myers `LCS` with `matchBy`) and all-or-nothing `applyDiff`

---

## License

MIT