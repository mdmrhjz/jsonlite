[README](../README.md) · **Getting Started** · [Paths](paths.md) · [Mutation & Diff](mutation-and-diff.md) · [Streams & Joins](streams-and-joins.md) · [Numbers](numbers-and-equality.md) · [Recipes](recipes.md) · [Reference](reference.md)

# Getting Started

This guide walks through the five core tasks in `jsonlite` in five minutes.

---

## 1. Parse JSON

Choose the parser that matches your expected root type. Every parser accepts a `String`, a UTF-8 `ByteArray`, or a pooled-buffer `(bytes, offset, length)` slice.

```kotlin
// Top-level object -> JMMap (MutableMap<String, Any?>)
val doc = Json.parseObject("""{"service": "checkout", "port": 8080}""")

// Non-throwing variant -> JMMap? (returns null on malformed JSON or non-object root)
val maybeDoc = Json.parseObjectOrNull(untrustedBytes)

// Top-level array -> MutableList<Any?>
val list = Json.parseArray("""[{"id": 1}, {"id": 2}]""")

// Any valid JSON value (object, array, string, number, boolean, or null)
val anyValue: Any? = Json.parseAny(rawPayload)
```

Need exact financial decimals or strict duplicate-key rejection? Pass `JsonParseOptions`:

```kotlin
val strict = JsonParseOptions(
    numberMode = NumberMode.EXACT,   // keep decimals as lossless JsonNumber
    allowDuplicateKeys = false       // reject {"a":1,"a":2} with JsonParseException
)
val invoice = Json.parseObject(rawInvoice, strict)
```

---

## 2. Read Values & Typed Views

Top-level extensions attach directly to `JMap` (`Map<String, Any?>`). Typed readers are strict and null-safe — `int()` and `long()` never silently wrap or truncate.

```kotlin
val doc = Json.parseObject(
    """
    {
      "hosts": { "10.0.0.1": { "port": 8443, "tls": true } },
      "tags": ["edge", "prod"],
      "items": [
        { "sku": "A1", "price": 19.95, "active": true },
        { "sku": "B2", "price": 0.05,  "active": false }
      ]
    }
    """.trimIndent(),
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

// Single-value path readers
val port: Int?     = doc.int("""hosts."10.0.0.1".port""")    // 8443
val hasTls: Boolean = doc.containsPath("""hosts."10.0.0.1".tls""") // true (even if value is null)
val host: JMap?    = doc.obj("hosts['10.0.0.1']")            // nested object without casting

// Live typed views — plug directly into Kotlin stdlib & Sequence
val tags: List<String> = doc.strList("tags")                 // ["edge", "prod"]
val hostMap: Map<String, JMap> = doc.objMap("hosts")         // O(1) dictionary lookup

val activeTotal = doc.objList("items").asSequence()
    .filter { it.bool("active") == true }
    .sumExact("price")                                       // JsonNumber("19.95")
```

For a **root array** or untyped **`Any?`**, wrap reads in `withJson { ... }`:

```kotlin
val items = Json.parseArray("""[{"id": 1, "name": "Ada"}, {"id": 2, "name": "Grace"}]""")

val firstName = withJson { items.str("[0].name") }           // "Ada"
val allNames  = withJson { items.objList().mapNotNull { it.str("name") } }
```

---

## 3. Build, Mutate & Merge

Use `buildJsonObject { ... }` (or `Json.buildObject { ... }`) to construct nested JSON with flat paths, `putAt`/`removeAt` for atomic in-place edits, and `mergeWith` to layer configs safely.

```kotlin
val base = buildJsonObject {
    "service" set "gateway"
    "tls.minVersion" set "1.2"
    "routes['/api/v1'].timeoutMs" set 3000
    "optionalTag" setIfNotNull null    // omitted automatically when null
}

// Deep override merge (isolated deepCopy = true by default; neither input is mutated)
val prod = base.mergeWith(
    override = buildJsonObject { "tls.minVersion" set "1.3"; "tls.debug" set null },
    ignoreNulls = true
)

// Atomic in-place path mutation (validates the full path before changing anything)
prod.putAt("routes['/api/v1'].retries", 3)
prod.removeAt("tls.debug")
```

---

## 4. Diff & Patch Atomically

Compare any two JSON objects, arrays, or values and apply the resulting diff all-or-nothing:

```kotlin
val diffs = base.diff(prod, listMode = ListDiffMode.LCS) { it.str("id") }

val patched = base.deepCopy().applyDiff(diffs)
check(patched == prod)
```

---

## 5. Write & Stream

Serialize to `String`, direct UTF-8 `ByteArray`, an `Appendable`, or a constant-memory 4 KB byte sink:

```kotlin
val prettySorted = JsonSerializeOptions(pretty = true, sortKeys = true)
val sorted       = JsonSerializeOptions(sortKeys = true)

val text: String     = prod.toJsonString(prettySorted)
val bytes: ByteArray = prod.toJsonBytes(sorted)

// Stream directly to an OutputStream / socket / file in fixed 4 KB UTF-8 chunks
prod.writeJsonBytesTo(sorted) { chunk, offset, length ->
    outputStream.write(chunk, offset, length)
}
```

---

## Quick API Picker

| Goal                                       | Use                                                                                 |
|:-------------------------------------------|:------------------------------------------------------------------------------------|
| Parse `{...}` / `[...]` / anything         | `Json.parseObject`, `Json.parseArray`, `Json.parseAny` (`*OrNull` for non-throwing) |
| Stream NDJSON logs                         | `Json.parseObjectLines(lines)` / `toJsonLines()` / `writeJsonLinesBytesTo`          |
| Read a single field                        | `doc.str("a.b[0]")`, `int`, `long`, `dbl`, `num`, `bool`, `obj`, `list`             |
| Check missing vs. explicit `null`          | `doc.containsPath("a.b")` / `JsonPath.compile("a.b").exists(doc)`                   |
| Iterate array of objects or scalars        | `doc.objList("items")`, `doc.strList("tags")`, `doc.numList("prices")`              |
| Iterate keyed dictionary objects           | `doc.objMap("services")`, `doc.strMap("env")`, `doc.numMap("costs")`                |
| Build path from untrusted/dynamic key      | `JsonPath.of("hosts", ip, "port")` / `JsonPath.quote(key)`                          |
| Reuse a complex path in a loop             | `JsonPath.compile("""hosts."10.0.0.1".port""")`                                     |
| Build or reshape an object                 | `buildJsonObject(deepCopy = true) { "a.b" set value }`                              |
| Edit or merge safely                       | `putAt`, `removeAt`, `deepCopy()`, `mergeWith(override, ignoreNulls)`               |
| Diff & patch lists with moves/inserts      | `before.diff(after, ListDiffMode.LCS) { it["id"] }` + `applyDiff(diffs)`            |
| Join two JSON arrays                       | `leftSeq.innerJoin(rightSeq, "cid", "id", asKey = "cust")` (`leftJoin` for outer)   |
| Exact decimal totals                       | `NumberMode.EXACT` + `sumExact("amount")` / `numList("prices").sum()`               |
| Group/compare mixed numbers (`1` == `1.0`) | `Json.equals(a, b)` / `rows.groupBy { Json.key(it["id"]) }`                         |

---

## Where to Go Next

- **[Paths & Queries](paths.md)** — full path syntax, live views, and compiled `JsonPath`
- **[Mutation, Merging & Diff](mutation-and-diff.md)** — atomic writes, `mergeWith`, and Myers `LCS` diffing
- **[Streams, NDJSON & Joins](streams-and-joins.md)** — lazy `Sequence` pipelines, hash joins, and 4 KB sinks
- **[Numbers & Equality](numbers-and-equality.md)** — lossless `JsonNumber` arithmetic and canonical equality
- **[Recipes & Comparison](recipes.md)** — complete production patterns
