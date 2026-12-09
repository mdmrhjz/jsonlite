[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · **Joins & Streams** · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)

# Lazy Streams, Hash Joins & Tree Walking

`jsonlite` deliberately avoids wrapping Kotlin's standard library (`filter`, `map`, `groupBy`, `sortedBy`, `take`, `firstOrNull`). Instead, it provides live read-only views and streaming output that plug straight into Kotlin's native `Sequence` pipelines.

---

## 1. Live Object, Scalar-List & Dictionary Views (`objs`, `*List`, `*Map`)

```kotlin
// Array of objects -> lazy Sequence pipeline
val activeNames = doc.objs("users").asSequence()
    .filter { it.bool("active") == true }
    .mapNotNull { it.str("name") }
    .take(10)
    .toList()

// Mixed numeric array -> lazy Sequence of exact JsonNumbers
val total = doc.numList("prices").asSequence().sum()

// Keyed dictionaries -> lazy Map.asSequence() + O(1) sibling lookups
val quotas = doc.objMap("quotas")
val envVars = doc.objMap("services").asSequence()
    .flatMap { (name, svc) ->
        val maxRps = quotas[name]?.int("maxRps")
        svc.strMap("env").asSequence().map { (k, v) -> "$name($maxRps): $k=$v" }
    }
    .take(5)
    .toList()
```

- **Backed directly by the source container:** `objs(path)` (`FilteredObjList`), `*List(path)` (`FilteredValueList`), and `*Map(path)` (`FilteredValueMap`) read straight from the underlying `List` or `Map` without copying.
- **Lazy indexing & $O(1)$ lookups:** Sequential iteration streams directly over the backing container in $O(N)$ (even for non-`RandomAccess` lists); `*Map` `get`/`containsKey` run in $O(1)$, `isEmpty()` short-circuits on the first match, and `size` is computed lazily once only if requested.
- **Live view contract:** Safe to initialize concurrently; do not mutate the underlying list or map while iterating, indexing, or sizing the returned view.

---

## 2. Fluent Hash Joins (`innerJoin`, `leftJoin`)

Joins are available on both **`Sequence<JMap>`** (lazy) and **`Iterable<JMap>`** (eager, isolated).

| Mode                         | Receiver         | Return Type      | Memory & Isolation                                                                     |
|:-----------------------------|:-----------------|:-----------------|:---------------------------------------------------------------------------------------|
| **Lazy** *(recommended)*     | `Sequence<JMap>` | `Sequence<JMap>` | Wraps each match in an $O(1)$ read-only `JoinedRowView` overlay; indexes right lazily. |
| **Eager isolated**           | `Iterable<JMap>` | `List<JMMap>`    | Deep-copies every output row so mutating results never aliases source documents.       |

### Path Shorthands vs. `JsonScope` Lambdas

```kotlin
// 1. Lazy pipeline (short-circuits after 3 matches and streams straight to JSON)
val top3Json = db.objs("orders").asSequence()
    .filter { it.str("status") == "paid" }
    .innerJoin(
        right = db.objs("customers").asSequence(),
        leftPath = "customerId",
        rightPath = "id",
        asKey = "customer"
    )
    .take(3)
    .toJsonString()

// 2. Eager anti-join using leftJoin + standard Kotlin filter
val orphanOrderIds = db.objs("orders")
    .leftJoin(db.objs("customers"), leftPath = "customerId", rightPath = "id", asKey = "customer")
    .filter { it["customer"] == null }
    .mapNotNull { it.int("id") }

// 3. Custom JsonScope key extractors (e.g., case-insensitive or composite keys)
val matched = leftRows.asSequence().innerJoin(
    right = rightRows.asSequence(),
    onLeft = { it.str("email")?.lowercase() },
    onRight = { it.str("contact.email")?.lowercase() },
    asKey = "account"
)
```

### Join Semantics

- **SQL `NULL != NULL`:** Rows with a `null` join key never match (dropped in `innerJoin`, emitted with `asKey -> null` in `leftJoin`).
- **Numeric value matching:** Keys compare canonically, so `1`, `1L`, `1.0`, and `JsonNumber("1.00")` join seamlessly.
- **1-to-many fan-out:** Multiple matches on the right expand into one emitted row per match (1-to-1 keys store the right `JMap` directly in the index without allocating a bucket `ArrayList`).
- **Alias safety:** Empty `asKey` or an `asKey` colliding with an existing key in any left row throws `IllegalArgumentException`.

---

## 3. Lazy Tree Walking & Recursive Search (`walk`, `findAllSeq`, `findAll`)

```kotlin
// Find the first error node and format its path on demand (no path strings built for skipped nodes)
val firstError = dump.walk().firstOrNull { it.key == "level" && it.value == "error" }
println(firstError?.path) // e.g., services."auth.v2".logs[1].level

// Lazy recursive key lookup — stops immediately when downstream stops pulling
val firstMsg = dump.findAllSeq("msg").firstOrNull()

// Eager recursive key lookup
val allPorts = dump.findAll("port").mapNotNull(Json::int)
```

- **Live iteration:** `walk()` and `findAllSeq()` traverse containers live without snapshotting (`walk()` skips `null` map keys). Materialize via `.toList()` (or use `findAll`) before mutating the document.
- **Safe at any depth:** Both are iterative with cycle detection and the shared `4096` depth limit.

---

## 4. Streaming Output (`writeJsonTo`, `Json.writeTo`, `toJsonString`)

- Calling `.toJsonString()` on a `Sequence<JMap>` writes elements straight into a `StringBuilder` without allocating an intermediate `List` or deep-copying rows.
- For large payloads, stream directly into any `Appendable` (`Writer`, file buffer, HTTP stream, or `StringBuilder`) without buffering a full JSON `String`:

```kotlin
db.objs("orders").asSequence()
    .filter { it.str("status") == "paid" }
    .writeJsonTo(writer)

Json.writeTo(anyPayload, writer, pretty = true)
```

---

[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · **Joins & Streams** · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)
