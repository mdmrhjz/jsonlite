[README](../README.md) · [Getting Started](getting-started.md) · [Paths](paths.md) · [Mutation & Diff](mutation-and-diff.md) · **Streams & Joins** · [Numbers](numbers-and-equality.md) · [Recipes](recipes.md) · [Reference](reference.md)

# Streams, NDJSON, Joins & Tree Walking

`jsonlite` does not re-implement Kotlin's collection operators. Instead, it exposes live views, lazy joins, tree walks, and streaming UTF-8 / NDJSON I/O that compose directly with `Sequence`, `filter`, `map`, `groupBy`, and `take`.

---

## 1. Lazy Pipelines with Live Views (`*List`, `*Map`)

Live views read straight from the backing `List` or `Map` without copying. Chain `.asSequence()` to short-circuit early on large payloads:

```kotlin
val topActiveNames = doc.objList("users").asSequence()
    .filter { it.bool("active") == true }
    .mapNotNull { it.str("name") }
    .take(10)
    .toList()

val total = doc.numList("prices").asSequence().sum()

// Lazy nested dictionary traversal with O(1) sibling lookups
val quotas = doc.objMap("quotas")
val preview = doc.objMap("services").asSequence()
    .flatMap { (name, svc) ->
        val maxRps = quotas[name]?.int("maxRps")
        svc.strMap("env").asSequence().map { (k, v) -> "$name($maxRps): $k=$v" }
    }
    .take(5)
    .toList()
```

---

## 2. Hash Joins (`innerJoin`, `leftJoin`)

Joins work on both **`Sequence<JMap>`** (lazy) and **`Iterable<JMap>`** (eager, deep-copied):

| Receiver                         | Return Type      | Behavior                                                                                                     |
|:---------------------------------|:-----------------|:-------------------------------------------------------------------------------------------------------------|
| `Sequence<JMap>` *(recommended)* | `Sequence<JMap>` | Wraps matches in `O(1)` read-only `JoinedRowView` overlays; builds the right-side index lazily on iteration. |
| `Iterable<JMap>`                 | `List<JMMap>`    | Deep-copies every output row so mutating results never aliases source documents.                             |

```kotlin
// 1. Lazy join + short-circuit + direct JSON streaming (no intermediate List or deepCopy)
val top3Json = db.objList("orders").asSequence()
    .filter { it.str("status") == "paid" }
    .innerJoin(
        right = db.objList("customers").asSequence(),
        leftPath = "customerId",      // supports nested paths like "meta.customerId" too
        rightPath = "id",
        asKey = "customer"
    )
    .take(3)
    .toJsonString()

// 2. Eager anti-join using leftJoin + stdlib filter
val orphanIds = db.objList("orders")
    .leftJoin(db.objList("customers"), leftPath = "customerId", rightPath = "id", asKey = "customer")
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

**Join semantics:**
- **SQL `NULL != NULL`:** Rows with a `null` key never match (dropped in `innerJoin`; emitted as `asKey -> null` in `leftJoin`).
- **Numeric value matching:** `1`, `1L`, `1.0`, and `JsonNumber("1.00")` match canonically.
- **1-to-many fan-out:** Multiple matches on the right emit one row per match (1-to-1 keys avoid bucket list allocation).
- **Alias safety:** Empty `asKey` or an `asKey` already present in a left row throws `IllegalArgumentException`.

---

## 3. Lazy Tree Walking & Recursive Search (`walk`, `findAllSeq`, `findAll`)

```kotlin
// Lazy iterative DFS — formats `.path` on demand only for nodes you inspect
val firstError = dump.walk().firstOrNull { it.key == "level" && it.value == "error" }
println(firstError?.path) // e.g., services."auth.v2".logs[1].level

// Lazy recursive key search (stops immediately when downstream stops pulling)
val firstMsg = dump.findAllSeq("msg").firstOrNull()

// Eager recursive search + strict scalar conversion
val allPorts = dump.findAll("port").mapNotNull(Json::int)
```

Both `walk()` and `findAllSeq()` are iterative, cycle-safe, and live (no snapshotting). Materialize via `.toList()` before mutating the document.

---

## 4. Direct UTF-8 Bytes & Constant-Memory 4 KB Sinks

Every serializer accepts `JsonSerializeOptions` (`pretty`, `indent`, `sortKeys`, `strictTypes`; zero overhead for defaults via `JsonSerializeOptions.DEFAULT`):

```kotlin
val sorted = JsonSerializeOptions(sortKeys = true)

// Direct UTF-8 ByteArray (no intermediate String or JVM UTF-16 buffer inflation)
val utf8: ByteArray = doc.toJsonBytes(sorted)

// Constant-memory 4 KB chunk streaming to any sink (OutputStream, okio, kotlinx-io, Ktor)
doc.writeJsonBytesTo(sorted) { bytes, offset, length ->
    outputStream.write(bytes, offset, length)
}

// Stream directly to any Appendable (Writer, StringBuilder, file buffer)
db.objList("orders").asSequence()
    .filter { it.str("status") == "paid" }
    .writeJsonTo(writer)
```

> **Buffer ownership (`writeJsonBytesTo` / `writeJsonLinesBytesTo`):** The `ByteArray` passed to `out(bytes, offset, length)` is a single reused 4 KB scratch buffer. Consume or copy `bytes[offset until offset + length]` synchronously and never retain a reference to `bytes`.

---

## 5. NDJSON / JSON Lines

Parse and stream newline-delimited JSON logs and exports lazily across `Sequence<String>`, `String`, UTF-8 `ByteArray`, or pooled-buffer `(bytes, offset, length)` slices:

```kotlin
// Lazy Sequence parsing: skips RFC 8259 blank lines (and optional BOM on line 1)
val firstTenErrors = Json.parseObjectLines(logBytes)
    .filter { it.str("level") == "ERROR" }
    .take(10)
    .toList()

// Compact NDJSON output separated by '\n' (no trailing newline)
val text: String     = firstTenErrors.toJsonLines(JsonSerializeOptions(sortKeys = true))
val bytes: ByteArray = firstTenErrors.asSequence().toJsonLinesBytes()
firstTenErrors.asSequence().writeJsonLinesTo(writer)
firstTenErrors.asSequence().writeJsonLinesBytesTo { chunk, off, len ->
    outputStream.write(chunk, off, len) // constant 4 KB memory for multi-GB streams
}
```

- Use `Json.parseLines` / `Json.stringifyLines*` / `Json.writeLines*` for arbitrary JSON values per line, and `Json.parseObjectLines` / `toJsonLines*` / `writeJsonLines*` when every record is a JSON object. NDJSON writers always emit compact single-line records (`options.pretty` and `options.indent` are ignored while `sortKeys` and `strictTypes` are honored).
- Parse errors include the 1-based line number (counting blank lines, e.g., `Line 1500: ...`) while preserving `JsonParseException.position` as the zero-based character (`String`) or byte (`ByteArray`) column within that line.
