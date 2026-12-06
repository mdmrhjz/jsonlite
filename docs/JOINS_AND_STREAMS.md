[README](../README.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · **Joins & Streams** · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)

# Lazy Streams, Hash Joins & Tree Walking

`jsonlite` deliberately avoids wrapping Kotlin's standard library (`filter`, `map`, `groupBy`, `sortedBy`, `take`, `firstOrNull`). Instead, it provides zero-copy entry points that plug straight into Kotlin's native `Sequence` pipelines.

---

## 1. Zero-Copy Object Views (`objs` + `.asSequence()`)

```kotlin
val activeNames = doc.objs("users").asSequence()
    .filter { it.bool("active") == true }
    .mapNotNull { it.str("name") }
    .take(10)
    .toList()
```

- **Backed directly by the underlying `List`:** `objs(path)` returns a lightweight `FilteredObjList` view that skips non-map elements without copying the array.
- **Zero-allocation streaming:** Sequential iteration (`for`, `.asSequence()`) streams straight over the source list without building an index array. Indexed access (`size`, `get(i)`) computes an index table lazily once (and allocates nothing if every element is already a map).
- **Live view contract:** Safe to initialize concurrently; do not mutate the underlying list while iterating or indexing the returned view.

---

## 2. Fluent Hash Joins (`innerJoin`, `leftJoin`)

Joins are available on both **`Sequence<JMap>`** (lazy, zero-copy) and **`Iterable<JMap>`** (eager, isolated).

| Mode                               | Receiver         | Return Type      | Memory & Isolation                                                                             |
|:-----------------------------------|:-----------------|:-----------------|:-----------------------------------------------------------------------------------------------|
| **Lazy zero-copy** *(recommended)* | `Sequence<JMap>` | `Sequence<JMap>` | Wraps each match in an $O(1)$ read-only `JoinedRowView` overlay; builds right index on demand. |
| **Eager isolated**                 | `Iterable<JMap>` | `List<JMMap>`    | Deep-copies every output row so mutating results never aliases source documents.               |

### Path Shorthands vs. `JsonScope` Lambdas

```kotlin
// 1. Lazy zero-copy pipeline (short-circuits after 3 matches and streams straight to JSON)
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
- **Numeric value matching:** Keys compare via `Json.key(...)`, so `1`, `1L`, `1.0`, and `JsonNumber("1.00")` join seamlessly.
- **1-to-many fan-out:** Multiple matches on the right expand into one emitted row per match (1-to-1 keys store the right `JMap` directly in the hash index without allocating a bucket `ArrayList`).
- **Alias safety:** Empty `asKey` or an `asKey` colliding with an existing key in any left row throws `IllegalArgumentException`.

---

## 3. Lazy Tree Walking & Recursive Search (`walk`, `findAllSeq`, `findAll`)

```kotlin
// Find the first error node and format its path on demand (zero path strings built for skipped nodes)
val firstError = dump.walk().firstOrNull { it.key == "level" && it.value == "error" }
println(firstError?.path) // e.g., services."auth.v2".logs[1].level

// Lazy recursive key lookup — stops immediately when downstream stops pulling
val firstMsg = dump.findAllSeq("msg").firstOrNull()

// Eager recursive key lookup
val allPorts = dump.findAll("port")
```

- **Live iteration:** `walk()` and `findAllSeq()` traverse containers live without snapshotting. Materialize via `.toList()` (or use `findAll`) before mutating the document.
- **Safe at any depth:** Both are 100% iterative with cycle detection and the shared `4096` depth limit.

---

## 4. Streaming `Sequence<JMap>.toJsonString()`

Calling `.toJsonString()` on a `Sequence<JMap>` (including directly after `objs(...).asSequence().innerJoin(...).filter(...).take(n)`) streams elements straight into the output `StringBuilder` without allocating an intermediate `List` or deep-copying rows.

---

[README](../README.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · **Joins & Streams** · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)
