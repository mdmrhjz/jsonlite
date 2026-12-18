[README](../README.md) · [Getting Started](getting-started.md) · [Paths](paths.md) · **Mutation & Diff** · [Streams & Joins](streams-and-joins.md) · [Numbers](numbers-and-equality.md) · [Recipes](recipes.md) · [Reference](reference.md)

# Mutation, Merging & Structural Diff

All copying, merging, and diffing engines use hybrid shallow/iterative traversal with cycle detection (`===`) and a unified `4096` nesting-depth ceiling.

---

## 1. Building JSON (`buildJsonObject`, `Json.buildObject`)

`buildJsonObject(deepCopy = false) { ... }` (also available as `Json.buildObject { ... }`) creates a `JMMap` (`LinkedHashMap<String, Any?>`) using flat path assignments instead of nested builder blocks. `JsonObjectBuilder` supports both infix `set` / `setIfNotNull` and regular `put` / `putIfNotNull`, and implements `JsonScope` so `Any?` readers work directly inside the block.

```kotlin
val timeoutPath = JsonPath.compile("routes['/api/v1.0'].timeoutMs")

val event = buildJsonObject(deepCopy = true) {
    "id" set rawAny.str("event.id")
    timeoutPath set 3000                                       // String or compiled JsonPath
    "routes['/api/v1.0'].methods[0]" set "GET"
    "optionalCoupon" setIfNotNull rawAny.str("discount.code")  // omitted when null
    put("active", true)                                        // regular method form also available
}
```

- **Isolation:** `deepCopy` defaults to `false` for fresh objects. Pass `deepCopy = true` when copying subtrees out of an existing document so later mutations never alias the source.

---

## 2. Atomic Path Mutation (`putAt`, `removeAt`)

`putAt` validates the **entire path upfront** before modifying anything — if any conflict, underflow, or padding-limit error occurs, the target remains untouched. Both `String` paths and compiled `JsonPath` instances are supported.

```kotlin
val doc = buildJsonObject { "tags[0]" set "edge"; "tags[1]" set "tls" }
doc.putAt("tags[-1]", "mtls")         // overwrites "tls"
doc.putAt("meta.retries", 3)          // auto-creates missing intermediate maps
doc.removeAt("tags[0]")               // removes "edge"; missing paths are a safe no-op

// Root-array mutation on MutableList<JMMap>
val nodes = mutableListOf(buildJsonObject { "id" set "n1"; "port" set 8080 })
nodes.putAt("[0].port", 8443)
nodes.putAt("[1]", buildJsonObject { "id" set "n2"; "port" set 443 }) // appends at size (rejects non-maps & null gaps)
nodes.removeAt("[-1]")
```

- **Conflict safety:** Writing through a non-null scalar or mismatched container (e.g., `putAt("a.b", 1)` when `a` is `5` or a `List`) throws `IllegalStateException` without partial writes. Explicit `null` counts as absent and can be replaced.
- **Read-only promotion:** Nested read-only `listOf(...)` / `mapOf(...)` placed inside a mutable document are transparently promoted to mutable copies on write.
- **Bounds:** Negative-index underflow throws `IndexOutOfBoundsException`; positive out-of-range indices pad with `null` up to `100,000` elements (`IllegalArgumentException` beyond that).

---

## 3. Cloning & Deep Merging (`deepCopy`, `mergeWith`)

```kotlin
val clone: JMMap = doc.deepCopy()             // also List<JMap>.deepCopy() and Json.copy(any)

val finalConfig = baseConfig.mergeWith(
    override = prodOverride,
    ignoreNulls = true, // default false
    deepCopy = true     // default true
)
```

- **Cloning:** `deepCopy()` and `Json.copy()` clone maps, lists, sets, sequences, and object/primitive arrays into fresh mutable containers. Shared siblings produce independent copies; ancestor cycles throw `IllegalArgumentException`.
- **Deep override merge (not RFC 7396):** Nested maps present in both inputs merge recursively; lists and scalars from `override` replace base values. Neither input is mutated.
- **`ignoreNulls = true`:** Skips `null` map entries in `override` at every map depth (preserving base keys and stripping `null` fields from newly added nested maps), while keeping `null` elements inside lists intact.
- **`deepCopy = false`:** Shallow-clones only the root and merged/filtered branches, sharing untouched subtrees by reference for faster merges on large configs.

---

## 4. Structural Diffing (`diff`, `Json.diff`)

Diffing works symmetrically across JSON objects, root arrays, and arbitrary values:

```kotlin
// 1. JSON objects (matchBy provides JsonScope automatically)
val diffs = before.diff(
    after,
    listMode = ListDiffMode.LCS,  // default ListDiffMode.INDEX
    matchBy = { it.str("id") }    // optional business key for objects in lists
)

// 2. Root arrays of objects (emits paths like "[0].port", "[2]")
val nodeDiffs = beforeNodes.diff(afterNodes, ListDiffMode.LCS) { it.str("id") }

// 3. Any two JSON values (scalar arrays, mixed roots, incompatible root types -> path == "")
val tagDiffs = Json.diff(oldTags, newTags, ListDiffMode.LCS)
```

- **`ListDiffMode.INDEX`:** Compares lists index-by-index (`ADDED`, `REMOVED`, `CHANGED`).
- **`ListDiffMode.LCS`:** Uses linear-space (`O(N + M)` memory) Myers divide-and-conquer LCS to emit minimal `REMOVED` and `INSERTED` ops at any edit distance. Adding `matchBy` aligns shifted objects by identity so field edits emit targeted `CHANGED` diffs instead of whole-element replacements.
- **Lossless paths & values:** Special keys (dots, brackets, quotes, control chars) are auto-quoted in `JsonDiff.path`, and numbers compare by mathematical value (`1 == 1L == 1.0 == JsonNumber("1.00")`).

---

## 5. Atomic Patching (`applyDiff`, `Json.applyDiff`)

```kotlin
// 1. In-place atomic patch on JMMap
val patchedObj: JMMap = before.deepCopy().applyDiff(diffs)
check(patchedObj == after)

// 2. In-place atomic patch on MutableList<JMMap> (rejects non-map root writes & null gaps)
val patchedNodes: MutableList<JMMap> = beforeNodes.deepCopy().applyDiff(nodeDiffs)

// 3. Pure copy patch on any JSON value (objects, scalar arrays, or root "" replacement)
val patchedTags: Any? = Json.applyDiff(oldTags, tagDiffs)
```

All paths are validated upfront and staged on a full `deepCopy` before committing. If any operation fails (invalid syntax, container conflict, missing/non-list `INSERTED` parent, out-of-bounds index, or padding cap), an exception is thrown and the original target stays untouched.

---

## Detailed Semantics

<details>
<summary><strong><code>applyDiff</code> execution order, negative <code>INSERTED</code> indices & reference notes</strong></summary>

- **Execution order per depth (shallowest first):**
  1. Map removals + deduplicated list removals in descending index order.
  2. Non-negative `INSERTED` ops in ascending index order, followed by negative `INSERTED` ops in caller order.
  3. `ADDED` and `CHANGED` ops (writing deep-copied values).
- **Negative `INSERTED` indices:** `DiffKind.INSERTED` resolves negative indices against the **post-insertion** length (`size + 1 + idx`), so `items[-1]` appends to the end (even on `[]`) and `items[-2]` inserts before the last element. After any `INSERTED`, `ADDED`, or `CHANGED` op succeeds, `doc.pick(diff.path)` returns `diff.newValue`. Intermediate segments (e.g., `groups[-1]` in `groups[-1].items[-1]`) still use existing-element indexing (`size + idx`).
- **Child references:** In-place `JMMap.applyDiff` and `MutableList<JMMap>.applyDiff` preserve the top-level receiver identity, while committing replaces nested child maps/lists with new instances.
- **No-reflection boundary:** Non-`Map`/`List` objects (such as Kotlin `data class` values placed directly in a map) compare as opaque leaves via `==`. Map domain classes to `JMap` at boundaries for field-level diffs — see [Recipes](recipes.md#8-typed-domain-classes-at-the-boundaries).

</details>
