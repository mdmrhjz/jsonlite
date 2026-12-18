[README](../README.md) · [Getting Started](getting-started.md) · **Paths** · [Mutation & Diff](mutation-and-diff.md) · [Streams & Joins](streams-and-joins.md) · [Numbers](numbers-and-equality.md) · [Recipes](recipes.md) · [Reference](reference.md)

# Paths, Typed Readers & Live Views

Every path-accepting API in `jsonlite` (`pick`, `containsPath`, typed readers, `*List`, `*Map`, `JsonPath.compile`, `putAt`, `removeAt`, `buildJsonObject`, and `applyDiff`) shares one consistent lexer. Simple keys use an `O(1)` map lookup; unquoted nested paths walk in a single zero-allocation pass.

---

## 1. Path Syntax

| Pattern                               | Example                                                          | Read |  Write (`putAt` / `removeAt`)   |
|:--------------------------------------|:-----------------------------------------------------------------|:----:|:-------------------------------:|
| Simple key                            | `name`                                                           | Yes  |               Yes               |
| Nested path                           | `org.users[0].name`                                              | Yes  |               Yes               |
| Quoted key (dots / spaces / brackets) | `hosts."192.168.1.1".port` or `hosts['192.168.1.1']`             | Yes  |               Yes               |
| Backslash-escaped key                 | `hosts.192\.168\.1\.1.port`                                      | Yes  |               Yes               |
| Empty string key                      | `"".secret` or `''`                                              | Yes  |               Yes               |
| Negative index (from end)             | `users[-1].email`                                                | Yes  |   Yes *(throws on underflow)*   |
| Nested arrays                         | `matrix[1][2]`                                                   | Yes  |               Yes               |
| Wildcard projection                   | `users[*].name`                                                  | Yes  |                —                |
| Inclusive range slice                 | `users[0..2].id`, `users[-2..-1]`, `users[..1]`, `users[2..]`    | Yes  |                —                |
| Multi-index selection                 | `users[0, 2, -1].id`                                             | Yes  |                —                |
| Root array path                       | `[0].title`, `[*].id` *(via `withJson` or `MutableList<JMMap>`)* | Yes  | Yes *(on `MutableList<JMMap>`)* |

> **Control characters:** Unquoted keys reject raw ASCII control characters (`< 0x20`). Use escaped quoted keys (`"line\n2"`, `"\u0000"`) or `JsonPath.quote(key)`.

---

## 2. Typed Readers & Existence Checks

Readers return `null` when a path is missing, syntactically invalid, or has the wrong JSON type. `int()` and `long()` accept exact integral decimals (`5.00`, `1e2`, `-0`) and never silently wrap or truncate.

| Method                     | Return Type               | Notes                                                                                    |
|:---------------------------|:--------------------------|:-----------------------------------------------------------------------------------------|
| `pick(path)`               | `Any?`                    | Raw value at `path`, or `null`.                                                          |
| `containsPath(path)`       | `Boolean`                 | `true` even if the stored value is explicit JSON `null`; `false` if absent or malformed. |
| `str(path)` / `bool(path)` | `String?` / `Boolean?`    | Strict type match.                                                                       |
| `int(path)` / `long(path)` | `Int?` / `Long?`          | Exact integer conversion (no overflow wrapping).                                         |
| `dbl(path)` / `num(path)`  | `Double?` / `JsonNumber?` | Finite `Double` or lossless `JsonNumber` (`null` for `NaN`/`Infinity`).                  |
| `obj(path)` / `list(path)` | `JMap?` / `List<Any?>?`   | Unfiltered nested object or array (`null` if missing or wrong type).                     |

```kotlin
val doc = Json.parseObject(
    """{"title": "Demo", "meta.v1": {"ok": true}, "items": [{"id": 1}, {"id": 2}], "note": null}"""
)

doc.str("title")                   // "Demo"
doc.bool("\"meta.v1\".ok")       // true
doc.bool("['meta.v1'].ok")         // true
doc.int("items[-1].id")            // 2
doc.pick("items[*].id")            // [1, 2]
doc.obj("items[0]")                // {id=1}
doc.containsPath("note")           // true  (key exists with value null)
doc.containsPath("missing")        // false
```

---

## 3. Live Typed Views (`*List`, `*Map`)

Instead of writing `as? JMap` or `as? String` casts, use live read-only views backed directly by the underlying `List` or `Map` (zero upfront copying; chain `.asSequence()` to short-circuit lazily):

- **Object arrays:** `objList(path = "")` → `List<JMap>`
- **Scalar arrays:** `strList`, `intList`, `longList`, `dblList`, `numList`, `boolList` → `List<V>`
- **Keyed dictionaries:** `strMap`, `intMap`, `longMap`, `dblMap`, `numMap`, `boolMap`, `listMap`, `objMap` → `Map<String, V>`

```kotlin
// 1. Array of objects & mixed numeric arrays
val activeIds = doc.objList("users").asSequence()
    .filter { it.bool("active") == true }
    .mapNotNull { it.int("id") }
    .toList()

val total = invoice.numList("prices").sum() // converts Int, Long, Double, and JsonNumber uniformly

// 2. Dictionary-shaped JSON (e.g. {"services": {"auth": {"env": {"LOG_LEVEL": "INFO"}}}})
val quotas = manifest.objMap("quotas")
for ((name, svc) in manifest.objMap("services")) {
    val maxRps = quotas[name]?.int("maxRps") ?: 0
    for ((k, v) in svc.strMap("env")) {
        println("$name ($maxRps): $k=$v")
    }
}
```

**View behavior:**
- Views skip `null` and mismatched elements cleanly. Need strict validation? Compare `rawMap.size == rawMap.strMap().size`.
- `*Map` lookups (`get`, `containsKey`) are `O(1)`; `isEmpty()` short-circuits on the first match.
- Do not mutate the underlying `List` or `Map` while iterating a live view.

---

## 4. Root Arrays (`withJson`)

When parsing a top-level array (`Json.parseArray`) or unknown root (`Json.parseAny`), opt into `withJson { ... }` to use the exact same readers and views on `Any?`:

```kotlin
val rootList = Json.parseArray("""[{"id": 10, "name": "Ada"}, {"id": 20, "name": "Grace"}]""")

withJson {
    rootList.str("[0].name")     // "Ada"
    rootList.str("[-1].name")    // "Grace"
    rootList.objList()           // [{id=10, ...}, {id=20, ...}]  (default path = "")
    rootList.objList("[0..0]")   // [{id=10, ...}]
}
```

---

## 5. Compiled & Dynamic Paths (`JsonPath`)

Pre-compile complex quoted, wildcard, or slice paths once for reuse in tight loops, and use `JsonPath.of` / `JsonPath.quote` whenever building paths from runtime keys (IPs, emails, tenant IDs, untrusted input) to prevent path injection:

```kotlin
// Pre-compile once (validates upfront; immutable & thread-safe)
val portPath = JsonPath.compile("""hosts."192.168.1.1".port""")
val ports    = snapshots.mapNotNull { portPath.int(it) }

// Works in reads, exists, putAt, removeAt, buildJsonObject, and sumExact
if (portPath.exists(doc)) doc.putAt(portPath, 8443)

// Injection-safe dynamic path from runtime segments (zero alloc for simple keys)
val dynamicPath = JsonPath.of("hosts", runtimeHostIp, "ports", 0)
val quotedKey   = JsonPath.quote(runtimeHostIp)
```

---

## 6. Write Path Rules (`putAt`, `removeAt`, `buildJsonObject`)

Write paths accept the same key and index syntax (including negative indices), with two rules:
1. `JMMap` write paths must start with a map key; `MutableList<JMMap>` write paths must start with an index (`[0]`, `[-1]`).
2. Read-only projections (`[*]`, `[0..1]`, `[0, 1]`) are rejected with `IllegalArgumentException`.

---

## Edge-Case Reference

<details>
<summary><strong>Empty path (<code>""</code>) vs. quoted empty key (<code>"\"\""</code> / <code>"''"</code>)</strong></summary>

Singular nullable readers (`pick("")`, `obj("")`, `list("")`, `str("")`..`bool("")`) always return `null` for `""`. Collection views treat `""` as the root container (`*List()` for a root `List`, `*Map()` for a root `Map`). Quote `""` (`"\"\""` or `"''"`) to address a literal empty-string map key.

| Call                                            | On `{"": ["a", {"id": 2}], "k": 1}` | On `[{"id": 1}, "x"]`             |
|:------------------------------------------------|:------------------------------------|:----------------------------------|
| `pick("")` / `obj("")` / `list("")` / `str("")` | `null`                              | `null`                            |
| `containsPath("")`                              | `false`                             | `false`                           |
| `objList()` / `objList("")`                     | `[]`                                | `[{"id": 1}]`                     |
| `strList()` / `strList("")`                     | `[]`                                | `["x"]`                           |
| `objMap()` / `intMap()`                         | Filters root map                    | `{}`                              |
| `pick("\"\"")` / `pick("''")`                   | `["a", {"id": 2}]`                  | `null`                            |
| `objList("\"\"")` / `strList("\"\"")`           | `[{"id": 2}]` / `["a"]`             | `[]`                              |
| `putAt("", v)` / `removeAt("")`                 | Throws `IllegalArgumentException`   | Throws `IllegalArgumentException` |
| `putAt("\"\"", v)` / `removeAt("\"\"")`         | Writes / removes literal `""` key   | Throws `IllegalArgumentException` |

</details>

<details>
<summary><strong>Nested arrays (<code>pick</code> vs. <code>objList</code> — no silent flattening)</strong></summary>

`objList(path)` filters direct elements of the resolved `List` for `JMap`s and never silently flattens `List<List<JMap>>`.

Given `{"depts": [{"employees": [{"id": 1}, {"id": 2}]}, {"employees": [{"id": 3}]}]}`:
- `doc.pick("depts[*].employees")` → `[[{"id": 1}, {"id": 2}], [{"id": 3}]]` (elements are `List`s)
- `doc.objList("depts[*].employees")` → `[]` (direct elements are `List`s, not `JMap`s)

Flatten nested arrays lazily with standard Kotlin `.flatMap`:

```kotlin
val allEmployees = doc.objList("depts").asSequence()
    .flatMap { it.objList("employees").asSequence() }
    .toList() // [{id=1}, {id=2}, {id=3}]
```

</details>
