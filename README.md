# jsonlite

[![CI](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml/badge.svg)](https://github.com/mdmrhjz/jsonlite/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/mdmrhjz/jsonlite.svg)](https://jitpack.io/#mdmrhjz/jsonlite)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.0-7F52FF.svg?logo=kotlin)](https://kotlinlang.org)
[![KMP](https://img.shields.io/badge/Kotlin%20Multiplatform-commonMain-blue.svg)](https://kotlinlang.org/docs/multiplatform.html)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

A lightweight, **zero-dependency Kotlin Multiplatform** JSON toolkit for parsing, querying, shaping, mutating, and structurally diffing schemaless JSON—built directly on standard Kotlin `Map` and `List` collections.

Designed for **Android, JVM, iOS, macOS, Linux, JS, and Wasm** with zero reflection, zero code generation, and zero `java.*` imports.

---

## Why `jsonlite`?

When you have a strict, static API contract, `kotlinx.serialization` is great. When you are inspecting messy third-party webhooks, merging layered configs, redacting telemetry logs, writing test fixtures, or diffing dynamic JSON state, defining dozens of `@Serializable` data classes just gets in the way.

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
| Structural diffing & patching (`INDEX` / `LCS` + `matchBy`) | **Built-in** | Not included |
| Layered config merging with deep-copy isolation | **Built-in** | Manual |
| Strictly typed DTOs & compile-time schema enforcement | Use `kotlinx.serialization` | **Best fit** |
| Zero-dependency / no compiler plugin required | **Yes** | Requires Gradle plugin |

---

## Core Features

- **Pure Kotlin Multiplatform (`commonMain`):** Zero external dependencies and zero `java.*` imports.
- **Strict RFC 8259 Parser:** Enforces valid number grammar, rejects unescaped control characters, guards against stack overflows (`maxDepth`), and validates UTF-16 surrogate pairs (`strictSurrogates`).
- **Lossless Numeric Precision:** Automatically preserves integers larger than `Long.MAX_VALUE` and overflowing decimals as `JsonNumber`, with an opt-in `NumberMode.EXACT` mode for financial/ledger data.
- **Expressive Path Engine (`pick`):** Supports dot notation, negative indices (`[-1]`), wildcards (`[*]`), inclusive slices (`[0..2]`, `[-2..-1]`), multi-index lookups (`[0, 2]`), root-level lists (`[0].id`), and keys containing dots, brackets, or quotes.
- **Concise Builder DSL (`shape`):** Construct deeply nested objects, arrays, and quoted keys in a few readable lines.
- **Safe Mutation & Deep Merging (`putAt`, `removeAt`, `mergeWith`, `deepCopy`):** Auto-creates missing containers, throws `IndexOutOfBoundsException` on negative index underflow, and deep-copies on merge so mutations never leak.
- **Structural Diff & Patch (`diff` / `applyDiff`):** Compare JSON trees index-by-index or via **Longest Common Subsequence (`ListDiffMode.LCS`)** with custom object identity matching (`matchBy`), then apply patches in place to reproduce the target state.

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
    implementation("com.github.mdmrhjz:jsonlite:v0.3.0")
}
```

**Kotlin Multiplatform (`commonMain`):**
```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("com.github.mdmrhjz:jsonlite:v0.3.0")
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

val firstUser = doc.str("""users[0]."first.name"""")       // "Ada"
val lastUser  = doc.str("users[-1]['first.name']")         // "Grace"
val allNames  = doc.pick("""users[*]."first.name"""")      // ["Ada", "Grace"]
val sliced    = doc.pick("users[0..1].id")                 // [1, 2]
val port      = doc.int("""hosts."192.168.1.1".port""")    // 8080
val tag       = doc.str("""hosts['192.168.1.1']["tag[0]"]""") // "primary"
val allRoles  = doc.findAll("roles")                       // [["admin", "dev"], ["ops"]]
```

### 2. Build, Mutate & Merge (`shape`, `putAt`, `mergeWith`)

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

### 3. Structural Diff & Patch (`diff` / `applyDiff`)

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

### 4. Exact Numeric Precision (`NumberMode.EXACT`)

```kotlin
val invoice = parseJsonObject(
    """{"amount": 19.95, "txId": 999999999999999999999999999999}""",
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val amount: JsonNumber? = invoice.num("amount") // JsonNumber("19.95")
val txId: JsonNumber?   = invoice.num("txId")   // JsonNumber("999999999999999999999999999999")
println(invoice.toJsonString())                 // Exact lexical tokens preserved
```

> Looking for full-scale production recipes? See **[docs/EXAMPLES.md](docs/EXAMPLES.md)** for real-world walkthroughs covering Kubernetes config drift, e-commerce cart syncing, PII log redaction, feature flag rollouts, and webhook normalization.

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
    numberMode = NumberMode.STANDARD,   // STANDARD (Int/Long/Double) or EXACT (JsonNumber)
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
| `Any?.toJsonString(pretty, indent)` | Serializes maps, lists, Kotlin primitive arrays, `JsonNumber`, and scalars to JSON. |
| `Any?.pick(path)` | Evaluates a read path supporting wildcards, slices, negative indices, and quoted keys. |
| `str` / `int` / `long` / `dbl` / `num` / `bool` / `objs` | Typed null-safe path extractors. |
| `Any?.findAll(key)` | Recursively collects all values matching `key` across the entire tree. |
| `shape { ... }` | Path-based DSL for constructing nested JSON objects and arrays. |
| `JMMap.putAt(path, value)` / `removeAt(path)` | Mutates nested values in place, auto-creating intermediate containers. |
| `JMap.mergeWith(override)` / `deepCopy()` | Deep-merges or deep-clones JSON trees with full copy isolation. |
| `JMap.diff(other, listMode, matchBy)` | Computes structural differences (`ListDiffMode.INDEX` or `ListDiffMode.LCS`). |
| `JMMap.applyDiff(diffs)` | Applies `MapDiff` operations in place to reproduce the target JSON structure. |

---

## Architecture

The entire library consists of 8 small, focused files under `jsonlite/`:

- `JsonTypes.kt` — `JMap`, `JMMap`, `JsonNumber`, `JsonParseOptions`, `JsonParseException`
- `JsonPath.kt` — Character-level path lexer, key quoting/escaping, and index resolution
- `JsonParser.kt` — Zero-dependency RFC 8259 recursive-descent parser
- `JsonSerializer.kt` — Compact/pretty serializer with primitive array and finite-float support
- `JsonQuery.kt` — `pick`, typed readers, and recursive `findAll`
- `JsonMutate.kt` — `deepCopy`, `putAt`, `removeAt`, and `mergeWith`
- `JsonBuilder.kt` — `shape { ... }` DSL
- `JsonDiff.kt` — `diff` (`INDEX` & `LCS` with `matchBy`) and `applyDiff`

---

## License

MIT