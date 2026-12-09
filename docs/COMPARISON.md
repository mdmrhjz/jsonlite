[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · **Comparison**

# jsonlite vs. Pure Kotlin & Other JSON Libraries

`jsonlite` is built for **schemaless, dynamic, and evolving JSON**—webhooks, layered configs, telemetry pipelines, BFF payload shaping, test fixtures, and state diffing. If you have a fixed, static API contract, `@Serializable` DTOs in `kotlinx.serialization` or Jackson data-binding remain the best fit.

When you *don't* want to maintain dozens of intermediate data classes, here is how real-world tasks compare across pure Kotlin (`Map`/`List` casting), `kotlinx.serialization` (`JsonElement`), Jackson (`JsonNode`), and `jsonlite`.

---

## 1. Deep Path Extraction with Dotted Keys & Wildcards

**Task:** Given a payload with IP-keyed hosts and a list of users, extract `hosts["192.168.1.1"].port` as an `Int?` and collect every user's `"first.name"`.

### Pure Kotlin (Manual `Map`/`List` Casting)
```kotlin
val hosts = doc["hosts"] as? Map<*, *>
val host = hosts?.get("192.168.1.1") as? Map<*, *>
val port = (host?.get("port") as? Number)?.toInt()

val users = doc["users"] as? List<*> ?: emptyList<Any?>()
val names = users.mapNotNull { (it as? Map<*, *>)?.get("first.name") as? String }
```

### `kotlinx.serialization` (`JsonElement`)
```kotlin
val root = Json.parseToJsonElement(raw).jsonObject
val port = root["hosts"]?.jsonObject
    ?.get("192.168.1.1")?.jsonObject
    ?.get("port")?.jsonPrimitive?.intOrNull

val names = root["users"]?.jsonArray
    ?.mapNotNull { it.jsonObject["first.name"]?.jsonPrimitive?.contentOrNull }
    .orEmpty()
```

### Jackson (`JsonNode` — JVM Only)
```kotlin
val root = mapper.readTree(raw)
val port = root.path("hosts").path("192.168.1.1").path("port")
    .takeIf { it.isInt }?.asInt()

val names = root.path("users")
    .mapNotNull { it.path("first.name").takeIf { n -> n.isTextual }?.asText() }
```

### `jsonlite` (KMP `commonMain`)
```kotlin
val doc = Json.parseObject(raw)
val port = doc.int("""hosts."192.168.1.1".port""")
val names = doc.pick("""users[*]."first.name"""")
```

> **Why it matters:** One unified path syntax handles dotted keys, bracket-quoted keys, negative indices (`[-1]`), slices (`[0..2]`), and wildcards (`[*]`) with strict non-wrapping `int()`/`long()` readers.

---

## 2. Constructing & Reshaping Nested JSON

**Task:** Build a nested config object with a dotted annotation key, an array of methods, and an optional field that should be omitted when `null`.

### Pure Kotlin
```kotlin
val config = linkedMapOf<String, Any?>(
    "service" to "gateway",
    "routes" to linkedMapOf<String, Any?>(
        "/api/v1.0" to linkedMapOf<String, Any?>(
            "timeoutMs" to 3000,
            "methods" to mutableListOf("GET", "POST")
        )
    )
)
if (minTls != null) {
    config["tls"] = linkedMapOf<String, Any?>("minVersion" to minTls)
}
```

### `kotlinx.serialization` (`buildJsonObject`)
```kotlin
val config = buildJsonObject {
    put("service", "gateway")
    putJsonObject("routes") {
        putJsonObject("/api/v1.0") {
            put("timeoutMs", 3000)
            putJsonArray("methods") { add("GET"); add("POST") }
        }
    }
    if (minTls != null) {
        putJsonObject("tls") { put("minVersion", minTls) }
    }
}
```

### Jackson (`ObjectNode` — JVM Only)
```kotlin
val config = mapper.createObjectNode().apply {
    put("service", "gateway")
    putObject("routes").putObject("/api/v1.0").apply {
        put("timeoutMs", 3000)
        putArray("methods").add("GET").add("POST")
    }
    if (minTls != null) putObject("tls").put("minVersion", minTls)
}
```

### `jsonlite` (KMP `commonMain`)
```kotlin
val config = shape(deepCopy = true) {
    "service" to "gateway"
    """routes."/api/v1.0".timeoutMs""" to 3000
    "routes['/api/v1.0'].methods[0]" to "GET"
    "routes['/api/v1.0'].methods[1]" to "POST"
    "tls.minVersion" toIfNotNull minTls
}
```

> **Why it matters:** Flat path assignments eliminate nested builder pyramids, `toIfNotNull` skips absent values cleanly, and `shape(deepCopy = true)` isolates copied subtrees from source documents in one switch.

---

## 3. Deep-Merging Layered Configs (With Isolation)

**Task:** Merge a `prodOverride` config onto a `baseConfig` recursively so nested maps combine, lists/scalars replace, and mutating the result never mutates either input.

### Pure Kotlin
```kotlin
fun deepMerge(base: Map<String, Any?>, override: Map<String, Any?>): MutableMap<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    for ((k, v) in base) out[k] = deepCopy(v) // requires writing your own iterative deepCopy()
    for ((k, v) in override) {
        val existing = out[k]
        if (existing is Map<*, *> && v is Map<*, *>) {
            @Suppress("UNCHECKED_CAST")
            out[k] = deepMerge(existing as Map<String, Any?>, v as Map<String, Any?>)
        } else {
            out[k] = deepCopy(v)
        }
    }
    return out
}
val finalConfig = deepMerge(baseConfig, prodOverride)
```

### `kotlinx.serialization` / Jackson
Neither library ships a built-in recursive deep merge for `JsonObject` / `ObjectNode`—you must write and maintain your own recursive merge helper (plus cycle/depth guards).

### `jsonlite`
```kotlin
val finalConfig = baseConfig.mergeWith(prodOverride)

// Need to ignore null overrides (at every map level) or avoid copying untouched subtrees?
val patchedFast = baseConfig.mergeWith(prodOverride, ignoreNulls = true, deepCopy = false)
```

> **Why it matters:** `mergeWith` is an iterative, cycle-safe deep override merge (explicit `null`s overwrite by default—not RFC 7396 deletion—unless `ignoreNulls = true` is set) with full deep-copy isolation by default and a `deepCopy = false` escape hatch for large documents.

---

## 4. Exact Financial Math & Lossless 128-Bit Integers

**Task:** Parse exact decimal amounts (`19.95`, `0.05`) and a 30-digit transaction ID without `Double` drift, then sum paid order amounts.

### Pure Kotlin / `kotlinx.serialization` (KMP)
In KMP `commonMain`, there is no `java.math.BigDecimal`. `Double` produces `0.1 + 0.2 == 0.30000000000000004`, and `Long` overflows past `9223372036854775807`, forcing you to pull in an external multiplatform bignum dependency.

### Jackson (JVM Only)
```kotlin
// JVM-only: relies on java.math.BigDecimal
val mapper = ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
val root = mapper.readTree(raw)
val total = root.path("orders")
    .filter { it.path("status").asText() == "paid" }
    .fold(BigDecimal.ZERO) { acc, n -> acc.add(n.path("amount").decimalValue()) }
```

### `jsonlite` (KMP `commonMain`, Zero Dependencies)
```kotlin
val doc = Json.parseObject(raw, JsonParseOptions(numberMode = NumberMode.EXACT))
val total = doc.objs("orders").asSequence()
    .filter { it.str("status") == "paid" }
    .sumExact("amount") // JsonNumber("20.00") — exact across JVM, Native, JS, Wasm
```

---

## 5. Joining Two JSON Arrays

**Task:** Join `orders` with `customers` on `customerId == id` (matching `1`, `1L`, `1.0`, and `JsonNumber("1.00")` by value, ignoring `null` keys, and rejecting alias collisions), then take the first 5 active matches lazily.

### Pure Kotlin
```kotlin
val customersById = doc.objs("customers")
    .mapNotNull { c -> c.long("id")?.let { it to c } }
    .groupBy({ it.first }, { it.second })

val top5 = doc.objs("orders").asSequence()
    .flatMap { order ->
        val cid = order.long("customerId") ?: return@flatMap emptySequence()
        val matches = customersById[cid] ?: return@flatMap emptySequence()
        matches.asSequence().map { cust ->
            LinkedHashMap(order).apply { put("customer", cust) } // copies every row eagerly
        }
    }
    .filter { it.bool("active") == true }
    .take(5)
    .toList()
```

### `kotlinx.serialization` / Jackson
No built-in join support; requires manual indexing, `JsonElement`/`JsonNode` copying, and custom numeric equality handling.

### `jsonlite` (Fluent + Native Kotlin `Sequence`)
```kotlin
val top5 = doc.objs("orders").asSequence()
    .innerJoin(doc.objs("customers").asSequence(), leftPath = "customerId", rightPath = "id", asKey = "customer")
    .filter { it.bool("active") == true }
    .take(5)
    .toJsonString() // Streams JoinedRowView overlays directly to JSON
```

---

## 6. Structural Diffing & Atomic Patching

**Task:** Diff two JSON documents where a list item was inserted at index `0` and an existing item's field changed, emit minimal `INSERTED` / `REMOVED` / `CHANGED` ops, and patch the source document atomically.

### Pure Kotlin / `kotlinx.serialization` / Jackson
None of these include built-in structural diffing or LCS list alignment; you either compare raw strings (`assertEquals`), write a custom tree walker, or add a separate JSON Patch library (typically JVM-only).

### `jsonlite`
```kotlin
val diffs = before.diff(after, listMode = ListDiffMode.LCS, matchBy = { it["id"] })
val patched = before.deepCopy().applyDiff(diffs) // All-or-nothing atomic patch
check(patched == after)
```

---

## Feature & Ergonomics Summary

| Capability                                             | Pure Kotlin (`Map`/`List`) |  `kotlinx.serialization`   |   Jackson (`JsonNode`)    |  `jsonlite`  |
|:-------------------------------------------------------|:--------------------------:|:--------------------------:|:-------------------------:|:------------:|
| **Kotlin Multiplatform (`commonMain`)**                |            Yes             |            Yes             |         JVM only          |   **Yes**    |
| **Zero external dependencies / no plugin**             |            Yes             |  Gradle plugin + runtime   |       Multiple JARs       |   **Yes**    |
| **Uses plain `Map` / `List` / `Sequence`**             |            Yes             | No (`JsonObject` wrappers) | No (`JsonNode` wrappers)  |   **Yes**    |
| **Quoted/escaped path queries & wildcards**            |           Manual           |           Manual           |  Partial (JSON Pointer)   | **Built-in** |
| **Path-based builder (`shape`)**                       |           Manual           |     `buildJsonObject`      |       `ObjectNode`        | **Built-in** |
| **Iterative, cycle-safe `deepCopy` & `mergeWith`**     |           Manual           |           Manual           | Partial (`deepCopy` only) | **Built-in** |
| **KMP exact decimals (`JsonNumber`)**                  |             No             |             No             |   JVM `BigDecimal` only   | **Built-in** |
| **Lazy `Sequence` joins & tree `walk()`**              |           Manual           |             No             |            No             | **Built-in** |
| **Linear-space Myers LCS `diff` & atomic `applyDiff`** |           Manual           |             No             |     Separate library      | **Built-in** |
| **Static DTO codegen / schema validation**             |             No             |        **Best fit**        |       **Best fit**        | Out of scope |

---

[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · **Comparison**
