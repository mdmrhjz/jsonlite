# Path Syntax Guide

> **Key Rule:** `objs("")` is the **ONLY** method where `""` means **"this root list"** (when called on a `List`). Every other read method (`pick("")`, `obj("")`, `list("")`, `str("")`, `int("")`, `long("")`, `dbl("")`, `num("")`, `bool("")`) always returns `null` for `""`. To read a JSON property whose key is literally `""`, quote it (`"\"\""` or `"''"`).

### Empty (`""`) vs. Quoted-Empty (`"\"\""` / `"''"`) Matrix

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

| Method                                                                      | On `mapDoc` (`Map`)                                             | On `listDoc` (`List`)                                          |
|:----------------------------------------------------------------------------|:----------------------------------------------------------------|:---------------------------------------------------------------|
| **`pick("")`**                                                              | `null`                                                          | `null`                                                         |
| **`list("")`**                                                              | `null`                                                          | `null`                                                         |
| **`obj("")` / `str("")` / `int("")` / `long("")` / `dbl("")` / `num("")` / `bool("")`** | `null`                                              | `null`                                                         |
| **`objs("")`**                                                              | `[]` *(not a root `List`)*                                      | `[{"id": 1}]` *(filters root `List` for `JMap`s; skips `"x"`)* |
| **`pick("\"\"")` / `pick("''")`**                                           | `["a", {"id": 2}]` *(reads literal `""` key)*                   | `null` *(a `List` has no map keys)*                            |
| **`list("\"\"")`**                                                          | `["a", {"id": 2}]`                                              | `null`                                                         |
| **`objs("\"\"")`**                                                          | `[{"id": 2}]` *(filters `mapDoc[""]` for `JMap`s; skips `"a"`)* | `[]`                                                           |
| **`putAt("", v)` / `removeAt("")`**                                         | Throws `IllegalArgumentException`                               | *(N/A — only on `JMMap`)*                                      |
| **`putAt("\"\"", v)` / `removeAt("\"\"")`**                                 | Writes / removes literal `""` key                               | *(N/A — only on `JMMap`)*                                      |

---

## 1. Root Object (`doc`)

```json
{
  "": "secret",
  "title": "Demo",
  "items": [
    { "id": 1, "tags": ["a", "b"] },
    { "id": 2, "tags": ["c"] }
  ],
  "meta.v1": { "ok": true }
}
```

```kotlin
val doc = Json.parseObject(sampleObjJson)

// 1. Empty & Quoted-Empty Paths
doc.pick("")                  // -> null               (pick("") always returns null)
doc.list("")                  // -> null               (list("") always returns null)
doc.objs("")                  // -> []                 (doc is a Map, not a root List)
doc.pick("\"\"")              // -> "secret"           (quoted empty string reads the "" key)
doc.pick("''")                // -> "secret"           (single-quoted empty key)

// 2. Normal, Quoted & Escaped Keys
doc.str("title")              // -> "Demo"
doc.bool("'meta.v1'.ok")      // -> true               (single quotes prevent '.' from splitting)
doc.bool("['meta.v1'].ok")    // -> true               (bracket-quoted key)
doc.bool("\"meta.v1\".ok")    // -> true               (double-quoted key)
doc.bool("""meta\.v1.ok""")   // -> true               (backslash-escaped dot)

// 3. Array Indexing, Slices & Wildcards
doc.int("items[0].id")        // -> 1
doc.int("items[-1].id")       // -> 2                  (negative index = from end)
doc.pick("items[0..1].id")    // -> [1, 2]             (inclusive slice)
doc.pick("items[0,1].id")     // -> [1, 2]             (multi-index; preserves in-bounds nulls like [*] and [a..b])
doc.pick("items[*].id")       // -> [1, 2]             (wildcard projection)
doc.obj("items[0]")           // -> {id=1, tags=[...]} (typed JMap? object accessor)
doc.list("items[0].tags")     // -> ["a", "b"]         (typed List<Any?> accessor)
doc.pick("items[*].tags[*]")  // -> [["a", "b"], ["c"]] (nested lists are preserved, not flattened)

// 4. Extracting Objects to Iterate (objs + asSequence)
doc.objs("items")             // -> [{id=1, ...}, {id=2, ...}] (zero-copy live view; do not mutate while iterating)
doc.objs("items[*]")          // -> [{id=1, ...}, {id=2, ...}] (same result)
doc.objs("items").asSequence().count() // -> 2                  (zero-allocation lazy Sequence)
```

---

## 2. Root List (`rootList`)

Because `Json.parseAny(...)` returns `Any?`, wrap calls in `withJson { ... }` (or `shape { ... }`):

```json
[
  { "id": 10, "name": "Ada" },
  { "id": 20, "name": "Grace" }
]
```

```kotlin
val rootList = Json.parseAny(sampleListJson)

withJson {
    // 1. Empty & Quoted-Empty Paths
    rootList.pick("")              // -> null                         (pick("") always returns null)
    rootList.list("")              // -> null                         (list("") always returns null)
    rootList.pick("\"\"")          // -> null                         (a List has no "" map key)
    rootList.objs("")              // -> [{id=10...}, {id=20...}]     (objs("") = this root list)
    rootList.objs("").asSequence() // -> Sequence of both maps        (zero-copy lazy iteration)

    // 2. Array Indexing, Slices & Wildcards
    rootList.obj("[0]")            // -> {id=10, name="Ada"}        (typed JMap? at index 0)
    rootList.pick("[0]")           // -> {id=10, name="Ada"}        (single item at index 0)
    rootList.str("[0].name")       // -> "Ada"
    rootList.str("[-1].name")      // -> "Grace"
    rootList.pick("[0..1].id")     // -> [10, 20]
    rootList.pick("[*]")           // -> [{id=10...}, {id=20...}]
    rootList.pick("[*].name")      // -> ["Ada", "Grace"]

    // 3. objs("[*]") vs objs("[0]")
    rootList.objs("[*]")           // -> [{id=10...}, {id=20...}]   (same as objs(""))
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

To flatten across nested arrays, use standard Kotlin `.flatMap`:

```kotlin
// Flatten nested object arrays lazily
val allB = doc.objs("a").asSequence()
    .flatMap { it.objs("b").asSequence() }
    .toList() // -> [{id=1}, {id=2}, {id=3}]

// Flatten nested scalar lists
val allTags = doc.objs("a").asSequence()
    .flatMap { it.list("tags").orEmpty() }
    .toList() // -> ["x", "y", "z"]
```

---

## 4. Write & Mutation Paths (`putAt`, `removeAt`, `shape`)

Write operations use the exact same key and index syntax (including negative indices), with two rules:

1. Paths must start with a map key (not `[0]`).
2. Read-only projections (`[*]`, `[0..1]`, `[0,1]`) are rejected with `IllegalArgumentException`.

> **Tip (`shape` `to` shadowing):** Inside `shape { ... }`, `ShapeBuilder.to` shadows `kotlin.to` (`Pair`). Use `Pair("a", 1)` explicitly if you need a `Pair` inside a `shape` block.

```kotlin
val cfg = shape {
    "service" to "gateway"
    "routes['/api/v1.0'].methods[0]" to "GET"
    "routes['/api/v1.0'].methods[1]" to "POST"
}
cfg.putAt("routes['/api/v1.0'].methods[-1]", "PUT") // overwrites "POST"
cfg.removeAt("routes['/api/v1.0'].methods[0]")      // removes "GET"
```
