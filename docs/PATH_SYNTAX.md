[README](../README.md) · [Quick Start](QUICK_START.md) · **Path Syntax** · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)

# Path Syntax & Typed Readers

All path-accepting APIs (`pick`, `containsPath`, typed readers, `list`, `obj`, `objs`, `*List`, `*Map`, `JsonPath.compile`, `putAt`, `removeAt`, `shape`, and `applyDiff`) share a single character-level lexer with $O(1)$ simple-key lookups, single-pass walking for unquoted nested paths, and an iterative evaluator for complex/wildcard paths.

---

## Syntax Reference

| Syntax                        | Example                                | Read (`pick` / `objs`) | Write (`putAt` / `removeAt`) |
|:------------------------------|:---------------------------------------|:----------------------:|:----------------------------:|
| Simple key ($O(1)$ fast path) | `name`                                 |          Yes           |             Yes              |
| Nested unquoted key           | `org.users[0].name`                    |          Yes           |             Yes              |
| Dot-quoted key                | `hosts."192.168.1.1".port`             |          Yes           |             Yes              |
| Bracket-quoted key            | `hosts['192.168.1.1']["tag[0]"]`       |          Yes           |             Yes              |
| Backslash-escaped key         | `hosts.192\.168\.1\.1.port`            |          Yes           |             Yes              |
| Empty string key              | `"".secret`, `''`                      |          Yes           |             Yes              |
| Negative index                | `users[-1].email`                      |          Yes           |  Yes (throws on underflow)   |
| Multi-dimensional array       | `matrix[1][2]`                         |          Yes           |             Yes              |
| Wildcard projection           | `users[*].name`                        |  Yes (preserves nest)  |              —               |
| Inclusive slice               | `users[0..2].id`, `users[-2..-1]`      |          Yes           |              —               |
| Multi-index                   | `users[0, 2, -1].id`                   |          Yes           |              —               |
| Root-level list               | `objs()` or `[0].title` (`withJson`)   |          Yes           |  Yes (`MutableList<JMMap>`)  |

---

## Typed Accessors

| Accessor                         | Return Type      | Behavior                                                                                                                                                |
|:---------------------------------|:-----------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------|
| `pick(path)`                     | `Any?`           | Raw value at `path`, or `null` if missing or syntactically invalid.                                                                                     |
| `containsPath(path)`             | `Boolean`        | `true` if `path` resolves to an existing map key or in-bounds list slot (even when explicit JSON `null`); `false` if missing or invalid.                |
| `str(path)`                      | `String?`        | String value, or `null`.                                                                                                                                |
| `int(path)`                      | `Int?`           | Exact `Int` (never wraps or saturates; accepts integral decimals like `5.00` or `1e2`).                                                                 |
| `long(path)`                     | `Long?`          | Exact `Long` (never wraps or saturates; accepts integral decimals in `Long.MIN_VALUE..MAX_VALUE`).                                                      |
| `dbl(path)`                      | `Double?`        | Finite `Double`, or `null` for non-numeric or non-finite values.                                                                                        |
| `num(path)`                      | `JsonNumber?`    | Lossless `JsonNumber`, or `null` for non-numeric or non-finite values.                                                                                  |
| `bool(path)`                     | `Boolean?`       | Boolean value, or `null`.                                                                                                                               |
| `list(path)`                     | `List<Any?>?`    | Unfiltered array (`null` if missing/non-list; distinguishes absent vs. `[]`).                                                                           |
| `obj(path)`                      | `JMap?`          | Unfiltered nested object (`null` if missing/non-map; avoids `pick(...) as? JMap` casts).                                                                |
| `objs(path = "")`                | `List<JMap>`     | Live read-only view of `JMap` elements in the array at `path` (skips non-maps; defaults to `""`).                                                       |
| `strList(path = "")`..`boolList` | `List<V>`        | Live read-only typed array views (`strList`, `intList`, `longList`, `dblList`, `numList`, `boolList`); converts mixed numeric tokens, skips `null`/bad. |
| `strMap(path = "")`..`objMap`    | `Map<String, V>` | Live read-only typed dictionary views (`strMap`, `intMap`, `longMap`, `dblMap`, `numMap`, `boolMap`, `listMap`, `objMap`); $O(1)$ lookup, skips bad.    |

---

## Empty (`""`) vs. Quoted-Empty (`"\"\""` / `"''"`) Matrix

> **Key Rule:** Singular nullable readers (`pick("")`, `obj("")`, `list("")`, `str("")`..`bool("")`) **always return `null`** for `""`. Collection views treat `""` as the root container itself: `objs()` / `*List()` view a root `List`, and `*Map()` views a root `Map`. To read a JSON property whose key is literally `""`, quote it (`"\"\""` or `"''"`).

Given these two root inputs:

```jsonc
// 1. Root Map (`mapDoc`)
{
  "": ["a", { "id": 2 }],
  "k": 1
}
```

```jsonc
// 2. Root List (`listDoc`)
[
  { "id": 1 },
  "x"
]
```

| Method                                                                                  | On `mapDoc` (`Map`)                                                   | On `listDoc` (`List`)                                                                |
|:----------------------------------------------------------------------------------------|:----------------------------------------------------------------------|:-------------------------------------------------------------------------------------|
| **`pick("")`**                                                                          | `null`                                                                | `null`                                                                               |
| **`containsPath("")`**                                                                  | `false` *(use `"\"\""` to check a literal `""` key)*                  | `false`                                                                              |
| **`list("")`**                                                                          | `null`                                                                | `null`                                                                               |
| **`obj("")` / `str("")` / `int("")` / `long("")` / `dbl("")` / `num("")` / `bool("")`** | `null`                                                                | `null`                                                                               |
| **`objs()` / `objs("")`**                                                               | `[]` *(not a root `List`)*                                            | `[{"id": 1}]` *(filters root `List` for `JMap`s; skips `"x"`)*                       |
| **`strList()` / `strList("")`** *(and `intList`..`boolList`)*                           | `[]` *(not a root `List`)*                                            | `["x"]` *(filters root `List` for matching scalars)*                                 |
| **`objMap()` / `objMap("")`** *(and `strMap`..`listMap`)*                               | Filters root `Map` for matching entries (`{}` if none match)          | `{}` *(not a root `Map`)*                                                            |
| **`pick("\"\"")` / `pick("''")`**                                                       | `["a", {"id": 2}]` *(reads literal `""` key)*                         | `null` *(a `List` has no map keys)*                                                  |
| **`list("\"\"")`**                                                                      | `["a", {"id": 2}]`                                                    | `null`                                                                               |
| **`objs("\"\"")` / `strList("\"\"")`**                                                  | Filters `mapDoc[""]` (`[{"id": 2}]` / `["a"]`)                        | `[]`                                                                                 |
| **`objMap("\"\"")`** *(and `strMap`..`listMap`)*                                        | Filters `mapDoc[""]` if it is a `Map` (`{}` here since it's a `List`) | `{}`                                                                                 |
| **`putAt("", v)` / `removeAt("")`**                                                     | Throws `IllegalArgumentException`                                     | Throws `IllegalArgumentException` *(on `MutableList<JMMap>`; must start with index)* |
| **`putAt("\"\"", v)` / `removeAt("\"\"")`**                                             | Writes / removes literal `""` key                                     | Throws `IllegalArgumentException` *(on `MutableList<JMMap>`; must start with index)* |

---

## 1. Root Object (`doc`)

```json
{
  "": "secret",
  "title": "Demo",
  "prices": [10, 19.95, 0.05],
  "items": [
    { "id": 1, "tags": ["a", "b"] },
    { "id": 2, "tags": ["c"] }
  ],
  "meta.v1": { "ok": true }
}
```

```kotlin
val doc = Json.parseObject(sampleObjJson, JsonParseOptions(numberMode = NumberMode.EXACT))

// 1. Empty & Quoted-Empty Paths
doc.pick("")                  // -> null               (pick("") always returns null)
doc.obj("")                   // -> null               (obj("") always returns null)
doc.list("")                  // -> null               (list("") always returns null)
doc.objs()                    // -> []                 (doc is a Map, not a root List)
doc.pick("\"\"")              // -> "secret"           (quoted empty string reads the "" key)
doc.pick("''")                // -> "secret"           (single-quoted empty key)

// 2. Normal, Quoted & Escaped Keys
doc.str("title")              // -> "Demo"
doc.bool("'meta.v1'.ok")      // -> true               (single quotes prevent '.' from splitting)
doc.bool("['meta.v1'].ok")    // -> true               (bracket-quoted key)
doc.bool("\"meta.v1\".ok")    // -> true               (double-quoted key)
doc.bool("""meta\.v1.ok""")   // -> true               (backslash-escaped dot)

// 3. Array Indexing, Slices, Wildcards & Typed Lists
doc.int("items[0].id")        // -> 1
doc.int("items[-1].id")       // -> 2                  (negative index = from end)
doc.pick("items[0..1].id")    // -> [1, 2]             (inclusive slice)
doc.pick("items[0,1].id")     // -> [1, 2]             (multi-index; preserves in-bounds nulls like [*] and [a..b])
doc.pick("items[*].id")       // -> [1, 2]             (wildcard projection)
doc.obj("items[0]")           // -> {id=1, tags=[...]} (typed JMap? object accessor)
doc.list("items[0].tags")     // -> ["a", "b"]         (unfiltered List<Any?>?)
doc.strList("items[0].tags")  // -> ["a", "b"]         (typed List<String> view)
doc.numList("prices").sum()   // -> JsonNumber("30.00") (handles mixed Int + JsonNumber cleanly)
doc.pick("items[*].tags[*]")  // -> [["a", "b"], ["c"]] (nested lists are preserved, not flattened)

// 4. Extracting Objects to Iterate (objs + asSequence)
doc.objs("items")             // -> [{id=1, ...}, {id=2, ...}] (live view; do not mutate while iterating)
doc.objs("items[*]")          // -> [{id=1, ...}, {id=2, ...}] (same result)
doc.objs("items").asSequence().count() // -> 2                  (lazy Sequence iteration)
```

---

## 2. Root Array (`rootList`)

Use `Json.parseArray(...)` when you expect a top-level array (or `Json.parseAny(...)` for polymorphic payloads), and wrap reads in `withJson { ... }` (or `shape { ... }`):

```json
[
  { "id": 10, "name": "Ada" },
  { "id": 20, "name": "Grace" }
]
```

```kotlin
val rootList = Json.parseArray(sampleListJson)

withJson {
    // 1. Empty & Default Root Collection Views
    rootList.pick("")              // -> null                         (pick("") always returns null)
    rootList.objs()                // -> [{id=10...}, {id=20...}]     (objs() defaults to "")
    rootList.objs().asSequence()   // -> Sequence of both maps        (lazy iteration)

    // 2. Array Indexing, Slices & Wildcards
    rootList.obj("[0]")            // -> {id=10, name="Ada"}        (typed JMap? at index 0)
    rootList.str("[0].name")       // -> "Ada"
    rootList.str("[-1].name")      // -> "Grace"
    rootList.pick("[0..1].id")     // -> [10, 20]
    rootList.pick("[*].name")      // -> ["Ada", "Grace"]

    // 3. objs("[*]") vs objs("[0]")
    rootList.objs("[*]")           // -> [{id=10...}, {id=20...}]   (same as objs())
    rootList.objs("[0]")           // -> []                         ([0] is a Map, not a List)
}
```

---

## 3. Nested Arrays (`pick` vs. `objs`)

`objs(path)` matches `pick(path)` 1-to-1: it filters direct elements of the resolved `List` for `JMap` objects and **never silently flattens** nested lists.

```json
{
  "a": [
    { "b": [ { "id": 1 }, { "id": 2 } ], "tags": ["x", "y"] },
    { "b": [ { "id": 3 } ], "tags": ["z"] }
  ]
}
```

| Path                       | `doc.pick(path)`                                                   | `doc.objs(path)`                               |
|:---------------------------|:-------------------------------------------------------------------|:-----------------------------------------------|
| `"a"`                      | `[ { "b": [...], ... }, { "b": [...], ... } ]` *(list of `JMap`s)* | `[ { "b": [...], ... }, { "b": [...], ... } ]` |
| `"a[0].b"`                 | `[ { "id": 1 }, { "id": 2 } ]` *(list of `JMap`s)*                 | `[ { "id": 1 }, { "id": 2 } ]`                 |
| `"a[*].b"` / `"a[*].b[*]"` | `[ [ {"id": 1}, {"id": 2} ], [ {"id": 3} ] ]` *(list of `List`s)*  | `[]` *(elements are `List`s, not `JMap`s)*     |

To flatten across nested arrays, chain standard Kotlin `.flatMap`:

```kotlin
// Flatten nested object arrays lazily
val allB = doc.objs("a").asSequence()
    .flatMap { it.objs("b").asSequence() }
    .toList() // -> [{id=1}, {id=2}, {id=3}]

// Flatten nested scalar lists
val allTags = doc.objs("a").asSequence()
    .flatMap { it.strList("tags").asSequence() }
    .toList() // -> ["x", "y", "z"]
```

---

## 4. Object-as-Dictionary Trees (`*Map`)

When JSON uses objects as keyed dictionaries (such as i18n bundles `{"locales": {"en": {"messages": {"nav.home": "Home"}}}}` or service configs), `*Map` views (`strMap`, `intMap`, `longMap`, `dblMap`, `numMap`, `boolMap`, `listMap`, `objMap`) expose typed `Map<String, V>` access backed directly by the underlying map:

```kotlin
// Nested dictionary iteration without manual casting
for ((locale, bundle) in doc.objMap("locales")) {
    for ((key, text) in bundle.strMap("messages")) {
        println("[$locale] $key = $text")
    }
}

// Root-level dictionary uses default path = ""
val flags: Map<String, Boolean> = featureFlagsDoc.boolMap()
```

Like `objs(path)` and `*List(path)`, `*Map` views skip `null` and mismatched values. If you need every entry to match strictly, compare against the unfiltered `obj(path)` map (`val raw = bundle.obj("messages")!!; require(raw.strMap().size == raw.size)`).

---

## 5. Pre-Compiled & Dynamic Paths (`JsonPath.compile`, `JsonPath.quote`, `JsonPath.of`)

Unquoted paths (`org.users[0].name`) already walk in a single pass. When running complex quoted, escaped, wildcard, or slice paths inside tight loops—or when you want upfront syntax validation—compile the path once with `JsonPath.compile(...)`:

```kotlin
val portPath = JsonPath.compile("""hosts."192.168.1.1".port""")
val tagsPath = JsonPath.compile("""hosts."192.168.1.1".tags""")

val ports = snapshots.mapNotNull { portPath.int(it) }
val tags  = tagsPath.strList(snapshots.first())
```

When building paths from runtime keys (IP addresses, tenant IDs, emails, or untrusted input), use `JsonPath.quote(key)` or `JsonPath.of(...)` to avoid path injection and manual escaping:

```kotlin
val hostPath = JsonPath.of("hosts", runtimeHostIp, "ports", 0) // hosts."192.168.1.1".ports[0]
val port     = doc.int(hostPath)
val escaped  = "hosts.${JsonPath.quote(runtimeHostIp)}.port"
```

`JsonPath` is immutable and thread-safe, throws `IllegalArgumentException` on empty or malformed paths, and exposes `pick`, `exists`, `str`..`obj`, `objs`, `*List`, and `*Map` directly. Compiled paths are also accepted by `putAt`, `removeAt`, and `shape` (`path to value` / `path toIfNotNull value`) without re-lexing (lazily caching write steps and rejecting read-only wildcard/slice/multi-index paths). `JsonPath.quote` returns simple keys unchanged with zero allocation.

---

## 6. Write & Mutation Paths (`putAt`, `removeAt`, `shape`)

Write operations use the exact same key and index syntax (including negative indices), with two rules:

1. `JMMap.putAt` / `JMMap.removeAt` paths must start with a map key (not `[0]`), while `MutableList<JMMap>.putAt` / `removeAt` paths must start with an array index (`[0]`, `[-1]`).
2. Read-only projections (`[*]`, `[0..1]`, `[0,1]`) are rejected with `IllegalArgumentException`.

```kotlin
val cfg = shape {
    "service" to "gateway"
    "routes['/api/v1.0'].methods[0]" to "GET"
    "routes['/api/v1.0'].methods[1]" to "POST"
}
cfg.putAt("routes['/api/v1.0'].methods[-1]", "PUT") // overwrites "POST"
cfg.removeAt("routes['/api/v1.0'].methods[0]")      // removes "GET"
```

---

[README](../README.md) · [Quick Start](QUICK_START.md) · **Path Syntax** · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)
