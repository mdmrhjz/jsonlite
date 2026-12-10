[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · **Mutation & Diff** · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)

# Shaping, Mutation, Merging & Structural Diff

All copying, merging, and diffing engines use hybrid shallow recursion (`< 64`) with explicit heap-stack fallback, reference-identity (`===`) cycle detection, and a `4096` nesting-depth ceiling.

---

## 1. Path-Based Builder (`shape`)

`shape(deepCopy = false) { ... }` creates a `JMMap` (`LinkedHashMap<String, Any?>`) using flat path assignments. `ShapeBuilder` implements `JsonScope`, so `Any?` accessors (`str`, `int`, `obj`, `list`, `objs`, `*List`, `*Map`) work inside `shape` without wrapping in `withJson`.

```kotlin
val timeoutPath = JsonPath.compile("routes['/api/v1.0'].timeoutMs")

val event = shape(deepCopy = true) {
    "id" to rawAny.str("event.id")
    timeoutPath to 3000                                      // compiled JsonPath works in shape, putAt & removeAt
    "routes['/api/v1.0'].methods[0]" to "GET"
    "optionalCoupon" toIfNotNull rawAny.str("discount.code") // omitted when null
}
```

- **`deepCopy` default (`false`):** Defaults to `false` when constructing fresh objects. Set `deepCopy = true` when copying subtrees out of an existing document so mutating the new object never aliases the source.
- **`to` shadowing caveat:** Inside `shape { ... }`, `ShapeBuilder.to` shadows `kotlin.to` (`Pair`). Writing `listOf("a" to 1)` writes `"a": 1` onto the root object and produces `List<Unit>`. Use `Pair("a", 1)` explicitly whenever you need a `Pair` inside a `shape` block.

---

## 2. Atomic Path Mutation (`putAt`, `removeAt`)

`putAt` validates the **entire path** before mutating any container—if any error occurs, the document stays completely untouched:

```kotlin
val doc = shape { "tags[0]" to "edge"; "tags[1]" to "tls" }
doc.putAt("tags[-1]", "mtls")        // overwrites "tls"
doc.putAt("meta.retries", 3)         // auto-creates missing intermediate maps (String or compiled JsonPath)
doc.removeAt("tags[0]")              // removes "edge"; missing paths are a safe no-op (String or JsonPath)

// Root-array mutation parity on MutableList<JMMap>
val nodes = mutableListOf(shape { "id" to "n1"; "port" to 8080 })
nodes.putAt("[0].port", 8443)         // updates nested field
nodes.putAt("[1]", shape { "id" to "n2"; "port" to 443 }) // appends at size (rejects non-maps & null gaps)
nodes.removeAt("[-1]")               // removes last element
```

- **Strict container conflict checks:** Traversing through an existing non-null scalar or incompatible container (e.g., `putAt("a.b", 1)` when `a` is `5` or a `List`) throws `IllegalStateException` without modifying the document. Explicit `null` values count as absent and can be replaced by a new container.
- **Nested read-only container promotion:** If a read-only `listOf(...)` or `mapOf(...)` was placed inside a mutable `JMMap` (e.g., via `shape(deepCopy = false)`), `putAt` and `removeAt` transparently promote that nested container to a mutable copy on write instead of failing with `UnsupportedOperationException`.
- **Negative-index underflow:** Negative indices below `-list.size` throw `IndexOutOfBoundsException`.
- **List-padding cap:** Positive out-of-range indices pad with `null` up to a safety limit of `100,000` elements (`IllegalArgumentException` beyond that).

---

## 3. Isolated Cloning (`deepCopy`, `Json.copy`)

- `JMap.deepCopy()` returns a mutable `JMMap`, `List<JMap>.deepCopy()` returns a `MutableList<JMMap>`, and `Json.copy(any)` clones arbitrary values deeply into fresh mutable `LinkedHashMap`s and `ArrayList`s (along with sets, sequences, object arrays, and primitive arrays).
- **Shared siblings vs. cycles:** Reusing the same list or map in two sibling fields is allowed and produces two independent copies; ancestor self-references throw `IllegalArgumentException`.

---

## 4. Deep Override Merging (`mergeWith`)

```kotlin
val finalConfig = baseConfig.mergeWith(
    override = prodOverride,
    ignoreNulls = true, // default false
    deepCopy = true     // default true
)
```

- **Deep override merge (not RFC 7396):** Nested maps present in both inputs merge iteratively; lists and scalars from `override` replace base values. When `ignoreNulls = false` (default), explicit `null` entries in `override` write `null` rather than deleting keys.
- **`ignoreNulls = true`:** Skips every `null` map entry in `override` at every map nesting depth (preserving existing base keys and stripping `null` fields from newly introduced nested maps), while leaving `null` elements inside lists untouched.
- **`deepCopy = true` vs. `false`:** Defaults to `true` (unlike `shape`) because merging combines two existing documents and isolates the result from both. Set `deepCopy = false` to shallow-clone only the root and merged/filtered branches while sharing untouched subtrees by reference (neither input is ever mutated).

---

## 5. Structural Diffing (`JsonDiff`)

Diffing works symmetrically across JSON objects, root arrays, and arbitrary values:

```kotlin
// 1. JSON objects (matchBy provides JsonScope automatically)
val diffs: List<JsonDiff> = before.diff(
    after,
    listMode = ListDiffMode.LCS, // default ListDiffMode.INDEX
    matchBy = { it.str("id") }   // optional identity key for objects inside lists
)

// 2. Root arrays of objects (emits real paths like "[0].port", "[2]")
val nodeDiffs: List<JsonDiff> = beforeNodes.diff(afterNodes, ListDiffMode.LCS) { it.str("id") }

// 3. Any two JSON values (scalar arrays, mixed roots, incompatible root types -> path == "")
val tagDiffs: List<JsonDiff> = Json.diff(oldTags, newTags, ListDiffMode.LCS)
```

- **`ListDiffMode.INDEX`:** Compares lists index-by-index (`ADDED`, `REMOVED`, `CHANGED`).
- **`ListDiffMode.LCS`:** Uses linear-space ($O(N+M)$ memory) Myers divide-and-conquer LCS to emit minimal `REMOVED` and `INSERTED` ops at any edit distance. Passing `matchBy` aligns moved/shifted objects by business key (e.g., `id`, `sku`) so changes inside them emit fine-grained field diffs instead of whole-element replacements.
- **Special keys & numbers:** Keys with dots, brackets, quotes, or backslashes are quoted automatically in `JsonDiff.path` so `applyDiff` round-trips losslessly. Numbers compare by mathematical value (`1 == 1L == 1.0 == JsonNumber("1.00")`).
- **No-reflection boundary:** Non-`Map`/`List` objects (such as Kotlin `data class` values placed directly in a map) are compared as opaque leaves via `==`. Map domain classes to `JMap` at boundaries for field-level diffs—see **[Example #10](EXAMPLES.md#10-working-with-typed-domain-classes-at-the-boundaries-obj--extension-mappers)**.

---

## 6. Atomic Patching (`applyDiff`, `Json.applyDiff`)

```kotlin
// 1. In-place atomic patch on JMMap
val patchedObj: JMMap = before.deepCopy().applyDiff(diffs)
check(patchedObj == after)

// 2. In-place atomic patch on MutableList<JMMap> (rejects non-map root writes & null-padding gaps)
val patchedNodes: MutableList<JMMap> = beforeNodes.deepCopy().applyDiff(nodeDiffs)
check(patchedNodes == afterNodes)

// 3. Pure copy patch on any JSON value (objects, scalar/mixed root arrays, or root "" replacement)
val patchedTags: Any? = Json.applyDiff(oldTags, tagDiffs)
check(Json.equals(patchedTags, newTags))
```

- **All-or-nothing atomicity:** Every path is parsed upfront, and all operations are staged on a full `deepCopy` (`O(document)` time and memory). If any operation fails (invalid syntax, container conflict, missing/non-list `INSERTED` parent, out-of-bounds index, or padding cap), an exception is thrown and the original target stays completely untouched.
- **Negative `INSERTED` index rule:** `DiffKind.INSERTED` resolves negative indices against the **post-insertion** length (`size + 1 + idx`), so `items[-1]` appends to the end (even on `[]`) and `items[-2]` inserts immediately before the last element. After any `INSERTED`, `ADDED`, or `CHANGED` op succeeds, `doc.pick(diff.path)` returns `diff.newValue`. Intermediate segments (e.g., `groups[-1]` in `groups[-1].items[-1]`) and all normal reads/writes continue using existing-element indexing (`size + idx`).
- **Order per depth (shallowest first):** Map removals + descending list removals → non-negative `INSERTED` ops in ascending index order, then negative `INSERTED` ops in caller-supplied order → `ADDED` and `CHANGED` ops (writing deep-copied values).
- **Child-reference caveat:** While in-place `JMMap.applyDiff` and `MutableList<JMMap>.applyDiff` keep the top-level receiver reference identity, committing replaces nested containers inside it with new instances.

---

[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · **Mutation & Diff** · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)
