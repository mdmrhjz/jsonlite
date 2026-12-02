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
| Structural diffing & patching (`INDEX` / Myers `LCS` + `matchBy`) | **Built-in** | Not included |
| Layered config merging with deep-copy isolation | **Built-in** | Manual |
| Strictly typed DTOs & compile-time schema enforcement | Use `kotlinx.serialization` | **Best fit** |
| Zero-dependency / no compiler plugin required | **Yes** | Requires Gradle plugin |

---

## Core Features

- **Pure Kotlin Multiplatform (`commonMain`):** Zero external dependencies and zero `java.*` imports.
- **Strict RFC 8259 Parser & Iterative Serializer:** Accepts optional UTF-8 BOM, enforces valid number grammar, preserves `-0` and decimal underflows/overflows without silent loss, validates UTF-16 surrogate pairs (`strictSurrogates`), escapes lone surrogates on output, and uses iterative heap-stack traversal with cycle detection and nesting depth guards (`maxDepth`).
- **Lossless `JsonNumber` Arithmetic:** Exact O(N) numeric comparison (`compareTo`, `numericallyEquals`) and drift-free `+`, `-`, and unary `-` arithmetic across integers, decimals, and scientific notation—with built-in OOM guards.
- **Expressive Path Engine (`pick`) & Strict Accessors:** Dot notation, negative indices (`[-1]`), wildcards (`[*]`), inclusive slices (`[0..2]`, `[-2..-1]`), multi-index lookups (`[0, 2]`), root-level lists (`[0].id`), and quoted/escaped keys (`hosts."192.168.1.1".port`). Typed `int()`/`long()` accessors never silently wrap or saturate.
- **SQL-Like Query, Join & Aggregation DSL (`query`, `groupBy`, `groupQuery`):** Composable `where`/`anyOf`/`allOf` filters, O(N+M) hash `innerJoin`/`leftJoin` (with alias collision checks and value-based numeric key matching), nulls-last `orderBy`/`orderByDesc`, `distinctBy`, `offset`/`limit`, `select` projections, `having`, and overflow-checked aggregates (`sumInt`, `sumLong`, `sumDouble`, `sumExact`, `avgOf`, `minOf`, `maxOf`, `collect`).
- **Concise Builder DSL (`shape`) & Atomic Mutation (`putAt`, `removeAt`, `mergeWith`, `deepCopy`):** `putAt` validates the entire path before mutating (strict container conflict checks, negative-index underflow checks, and list-padding caps); `deepCopy` and `mergeWith` are iterative, cycle-safe, and fully isolated.
- **Structural Diff & Patch (`diff` / `applyDiff`):** Compares numbers by mathematical value, supports `ListDiffMode.INDEX` and Myers-accelerated `ListDiffMode.LCS` (with optional `matchBy` identity matching for lists of objects), and applies patches in place to reproduce the target state.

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
    implementation("com.github.mdmrhjz:jsonlite:v0.4.0")
}
```

**Kotlin Multiplatform (`commonMain`):**
```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("com.github.mdmrhjz:jsonlite:v0.4.0")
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

### 2. SQL-Like Query, Join & Group-By (`query`, `groupBy`)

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

### 3. Build, Mutate & Merge (`shape`, `putAt`, `mergeWith`)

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

### 4. Structural Diff & Patch (`diff` / `applyDiff`)

```kotlin
val diffs = before.diff(
    after,
    listMode = ListDiffMode.LCS,
    matchBy = { it["id"] }
)

diffs.forEach { d ->
    println("[${d.kind}] ${d.path}: ${d.oldValue} -> ${d.newValue}")
}

val patched = before.deepCopy().applyDiff(diffs)
check(patched == after)
```

### 5. Exact Numeric Precision & Arithmetic (`NumberMode.EXACT`, `JsonNumber`)

```kotlin
val invoice = parseJsonObject(
    """{"subtotal": 19.95, "tax": 1.05, "txId": 999999999999999999999999999999}""",
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val total = invoice.num("subtotal")!! + invoice.num("tax")!! // JsonNumber("21.00")
val txId  = invoice.num("txId")                              // JsonNumber("999999999999999999999999999999")
println(invoice.toJsonString())                              // Exact lexical tokens preserved
```

> Looking for full-scale production recipes? See **[docs/EXAMPLES.md](docs/EXAMPLES.md)** for real-world walkthroughs covering e-commerce cart syncing, relational JSON reporting with joins and `groupBy`, Kubernetes config drift, PII log redaction, webhook normalization, and snapshot testing.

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
    maxDepth = 512,                     // Prevents StackOverflowError on hostile payloads
    numberMode = NumberMode.STANDARD,   // STANDARD (Int/Long/Double + JsonNumber fallback) or EXACT (JsonNumber)
    strictSurrogates = true             // true = throw on unpaired \uD800..\uDFFF, false = emit \uFFFD
)
```

Syntax errors throw `JsonParseException(message, position)` with the exact zero-based character index where parsing failed.

---

## API Overview

| Function / Type | Description |
| :--- | :--- |
| `parseJsonObject(json, options)` | Parses a JSON object into a mutable `LinkedHashMap<String, Any?>` (`JMMap`). |
| `parseJsonAny(json, options)` | Parses any valid JSON root value (object, array, string, number, boolean, `null`). |
| `Any?.toJsonString(pretty, indent)` | Iterative, cycle-safe JSON serializer supporting primitive arrays and `JsonNumber`. |
| `JsonNumber` | Lossless KMP number token with exact `compareTo`, `numericallyEquals`, `+`, `-`, and unary `-`. |
| `Any?.pick(path)` | Evaluates a read path supporting wildcards, slices, negative indices, and quoted keys. |
| `str` / `int` / `long` / `dbl` / `num` / `bool` / `objs` | Strict, non-wrapping, null-safe typed path extractors. |
| `Any?.findAll(key)` | Recursively collects all values matching `key` across the entire tree. |
| `Any?.query(path) { ... }` / `List<*>.query { ... }` | Row-level SQL-like query DSL with `innerJoin`, `leftJoin`, `where`/`anyOf`/`allOf`, `orderBy`, `distinctBy`, `offset`/`limit`, and `select`. |
| `Any?.groupBy(path, key) { ... }` / `List<*>.groupQuery(key) { ... }` | Group-by & aggregation DSL with `having`, `sumInt`, `sumLong`, `sumDouble`, `sumExact`, `avgOf`, `minOf`, `maxOf`, and `collect`. |
| `shape { ... }` | Path-based DSL for constructing nested JSON objects and arrays. |
| `JMMap.putAt(path, value)` / `removeAt(path)` | Atomic in-place mutation with container conflict checks and padding limits. |
| `JMap.mergeWith(override)` / `deepCopy()` | Iterative, cycle-safe deep merge and deep clone with full isolation. |
| `JMap.diff(other, listMode, matchBy)` | Structural diffing (`INDEX` or Myers `LCS` with `matchBy` and value-based numeric equality). |
| `JMMap.applyDiff(diffs)` | Applies `MapDiff` operations in place to reproduce the target JSON structure. |

---

## Architecture

The entire library consists of 12 small, focused `commonMain` files under `jsonlite/`:

- `JsonTypes.kt` — `JMap`, `JMMap`, `NumberMode`, `JsonParseOptions`, `JsonParseException`
- `JsonNumber.kt` — `JsonNumber`, RFC 8259 validator, exact decimal arithmetic, and canonical numeric equality
- `JsonPath.kt` — Character-level path lexer, key quoting/escaping, and index resolution
- `JsonParser.kt` — Zero-dependency RFC 8259 recursive-descent parser with UTF-8 BOM and surrogate validation
- `JsonSerializer.kt` — Iterative, cycle-safe serializer with primitive array and lone-surrogate escaping
- `JsonQuery.kt` — `pick`, strict typed readers, and recursive `findAll`
- `JsonQueryScopes.kt` — Shared `FilterScope` (`where`/`anyOf`/`allOf`), `RelationalScope` (`innerJoin`/`leftJoin`), and nulls-last comparators
- `JsonQueryBuilder.kt` — Row-level `query`, `QueryBuilder`, and `ProjectionScope`
- `JsonGroupQuery.kt` — `groupBy`, `groupQuery`, `QueryGroup` aggregates, `GroupQueryBuilder`, and `GroupProjectionScope`
- `JsonMutate.kt` — Iterative `deepCopy`, atomic `putAt`, `removeAt`, and `mergeWith`
- `JsonBuilder.kt` — `shape { ... }` DSL
- `JsonDiff.kt` — `diff` (`INDEX` & Myers `LCS` with `matchBy`) and `applyDiff`

---

## License

MIT