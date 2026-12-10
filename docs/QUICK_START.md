[README](../README.md) · **Quick Start** · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)

# Quick Start & API Picker

Get productive with `jsonlite` in two minutes—and know which API to reach for on sight.

---

## Which API Should I Reach For?

| What You Have / Need                    | Reach For                                                              | Why                                                                                                                                     |
|:----------------------------------------|:-----------------------------------------------------------------------|:----------------------------------------------------------------------------------------------------------------------------------------|
| **Top-level JSON object (`{ ... }`)**   | `Json.parseObject(raw)` / `parseObjectOrNull(raw)`                     | Accepts `String`, UTF-8 `ByteArray`, or `(bytes, offset, length)` slice; returns `JMMap` with direct top-level extensions.              |
| **Top-level JSON array (`[ ... ]`)**    | `Json.parseArray(raw)` / `parseArrayOrNull(raw)` + `withJson { ... }`  | Accepts `String`, UTF-8 `ByteArray`, or slice; `withJson` unlocks `objs()`, `[0].id`, `*List()`, and `*Map()` cleanly.                  |
| **Unknown / polymorphic root**          | `Json.parseAny(raw)` + `withJson { ... }`                              | Accepts objects, arrays, strings, numbers, booleans, or `null` safely.                                                                  |
| **NDJSON / JSON Lines logs & streams**  | `Json.parseObjectLines(lines)` / `toJsonLines()` / `writeJsonLinesTo`  | Lazy `Sequence` line parser (skips blanks, reports 1-based line numbers on error) and streaming NDJSON writers.                         |
| **Normal telemetry / API numbers**      | `NumberMode.STANDARD` *(default)*                                      | Parses `Int` / `Long` / `Double` (still keeps huge `>64-bit` ints, `-0`, and overflow/underflow lossless as `JsonNumber`).              |
| **Money / exact decimals / ledgers**    | `JsonParseOptions(numberMode = NumberMode.EXACT)`                      | Keeps every decimal and exponent as lossless `JsonNumber`; pair with `num()`, `numList()`, and `sumExact()`.                            |
| **One-off path read / existence check** | `doc.str("a.b[0].c")` / `doc.int(...)` / `doc.containsPath("a.b")`     | Unquoted paths walk in a single zero-allocation pass; `containsPath` distinguishes missing keys from explicit `null`.                   |
| **Dynamic runtime path / tight loop**   | `JsonPath.of("hosts", ip, "port")` / `JsonPath.compile(...)`           | Safely quotes runtime keys (`JsonPath.quote` / `of`) and pre-compiles paths once for reads, `exists`, `putAt`, `removeAt`, `shape`.     |
| **Array of objects or typed scalars**   | `doc.objs("items")` / `doc.strList("tags")` / `doc.numList("prices")`  | Live read-only `List` views—chain `.asSequence()` to stream and short-circuit without copying.                                          |
| **Keyed dictionary objects**            | `doc.objMap("services")` / `doc.strMap("env")` / `doc.numMap("costs")` | Live read-only `Map<String, V>` views with $O(1)$ lookup and zero `as? JMap` casting.                                                   |
| **Joining two JSON arrays**             | `seq.innerJoin(...)` *(lazy)* vs. `list.innerJoin(...)` *(eager)*      | `Sequence` joins use zero-copy `JoinedRowView` overlays (great with `.take(n)`); `Iterable` joins deep-copy rows for safe mutation.     |
| **Building or reshaping an object**     | `shape(deepCopy = true) { "a.b" to value }`                            | Flat path assignments with `toIfNotNull` and built-in `JsonScope`; set `deepCopy = true` when copying from existing docs.               |
| **Diffing arrays with inserts/moves**   | `before.diff(after, ListDiffMode.LCS) { it["id"] }`                    | Linear-space Myers LCS emits minimal `INSERTED` / `REMOVED` ops and field-level changes; commit atomically via `applyDiff(diffs)`.      |
| **String, UTF-8 bytes, or streaming**   | `toJsonString()` / `toJsonBytes()` / `writeJsonBytesTo { ... }`        | `toJsonBytes()` builds UTF-8 directly; `writeJsonBytesTo` & `writeJsonLinesBytesTo` stream in fixed 4 KB chunks (`sortKeys` supported). |
| **Comparing or grouping mixed numbers** | `Json.equals(a, b)` / `groupBy { Json.key(it["id"]) }`                 | Matches `1`, `1L`, `1.0`, and `JsonNumber("1.00")` by value while keeping `"1"` distinct.                                               |

---

## 1. Parse & Read Safely

```kotlin
val doc = Json.parseObject(
    """
    {
      "service": "checkout",
      "hosts": { "10.0.0.1": { "port": 8443 } },
      "items": [
        { "sku": "A1", "price": 19.95, "active": true },
        { "sku": "B2", "price": 0.05,  "active": true }
      ]
    }
    """.trimIndent(),
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val port  = doc.int("""hosts."10.0.0.1".port""")         // 8443
val total = doc.objs("items").asSequence()
    .filter { it.bool("active") == true }
    .sumExact("price")                                   // JsonNumber("20.00")
```

---

## 2. Build, Mutate & Merge Without Aliasing

```kotlin
val base = shape {
    "service" to "gateway"
    "tls.minVersion" to "1.2"
    "routes['/api/v1'].timeoutMs" to 3000
}

val prod = base.mergeWith(
    override = shape { "tls.minVersion" to "1.3"; "tls.debug" to null },
    ignoreNulls = true // keeps existing keys when override has null; deepCopy = true by default
)

prod.putAt("routes['/api/v1'].retries", 3) // pre-validated atomic write
```

---

## 3. Diff, Patch & Stream

```kotlin
val diffs = base.diff(prod, listMode = ListDiffMode.LCS, matchBy = { it["id"] })
val synced = base.deepCopy().applyDiff(diffs) // all-or-nothing atomic patch
check(synced == prod)

// Stream directly to an Appendable without buffering an intermediate String
val out = StringBuilder(256)
synced.writeJsonTo(out, pretty = true)
```

---

## Next Steps

- **[Path Syntax & Readers](PATH_SYNTAX.md)** — wildcards, slices, quoted keys, `""` matrix, and `JsonPath.compile`
- **[Numbers & Equality](NUMBERS_AND_EQUALITY.md)** — `STANDARD` vs. `EXACT`, `JsonNumber`, `Json.equals`, and `Json.key`
- **[Mutation, Merging & Diffing](MUTATION_AND_DIFF.md)** — `shape`, atomic `putAt`/`removeAt`, `mergeWith`, Myers `LCS` diff, and `applyDiff`
- **[Joins, Streams & Tree Walking](JOINS_AND_STREAMS.md)** — lazy `Sequence` joins, `walk()`, `findAllSeq()`, and streaming output
- **[Production Examples](EXAMPLES.md)** — 11 end-to-end recipes

---

[README](../README.md) · **Quick Start** · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)
