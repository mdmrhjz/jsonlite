[README](../README.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · **API Reference** · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)

# API Reference, Scoping & Architecture

---

## 1. Scoping & Autocomplete Hygiene

`jsonlite` splits its public API into three layers so ordinary Kotlin types (`String`, `Int`, domain `Map<UserId, User>`) never get cluttered in IDE autocomplete:

1. **Top-level JSON extensions:** Attached strictly to `JMap` (`Map<String, Any?>`), `JMMap` (`MutableMap<String, Any?>`), `List<JMap>`, `Iterable<JMap>`, and `Sequence<JMap>`.
2. **`Json` namespace:** Universal `Any?` helpers (`Json.parseObject`, `Json.parseAny`, `Json.stringify`, `Json.copy`, `Json.equals`, `Json.key`). Top-level `parseJsonObject` and `parseJsonAny` remain available as direct aliases.
3. **Opt-in `withJson { ... }` (`JsonScope`):** Exposes `pick`, `str`..`obj`, `objs`, `strMap`..`objMap`, `walk`, `findAllSeq`, and `findAll` on nullable `Any?` (such as `Json.parseAny` root lists). `ShapeBuilder` and join key lambdas inherit `JsonScope` automatically.

```kotlin
val raw: Any? = Json.parseAny("""[{"user": {"name": "Ada"}}]""")
val name = withJson { raw.str("[0].user.name") } // "Ada"
val json = Json.stringify(Json.copy(raw))
```

---

## 2. Complete API Table

| API                                                                                      | Receiver / Scope                                             | Description                                                                                                                |
|:-----------------------------------------------------------------------------------------|:-------------------------------------------------------------|:---------------------------------------------------------------------------------------------------------------------------|
| `Json.parseObject` / `Json.parseAny`                                                     | `Json` *(+ top-level aliases)*                               | Iterative RFC 8259 parsing with UTF-8 BOM, depth cap, and `NumberMode` control.                                            |
| `Json.stringify(value, pretty, indent)`                                                  | `Json`                                                       | Iterative, cycle-safe serialization for any `Any?` (including `Sequence`, primitive arrays, `JsonNumber`).                 |
| `Json.copy(value)`                                                                       | `Json`                                                       | Iterative, cycle-safe deep clone for any `Any?` (maps, lists, sets, sequences, object & primitive arrays).                 |
| `Json.equals(left, right)` / `Json.key(value)`                                           | `Json`                                                       | Value-based structural equality and canonical hashable key (`1 == 1L == 1.0 == JsonNumber("1.00")`, cross-platform `NaN`). |
| `pick(path)`                                                                             | `JMap`                                                       | Evaluates a read path supporting wildcards, slices, negative indices, and quoted keys.                                     |
| `str` / `int` / `long` / `dbl` / `num` / `bool` / `list` / `obj`                         | `JMap`                                                       | Strict, non-wrapping, null-safe typed path extractors (`list` returns `List<Any?>?`, `obj` returns `JMap?`).               |
| `objs(path)`                                                                             | `JMap`                                                       | Live read-only `List<JMap>` view of objects in the array at `path` (do not mutate source list while iterating).            |
| `strMap` / `intMap` / `longMap` / `dblMap` / `numMap` / `boolMap` / `listMap` / `objMap` | `JMap` *(default `path = ""`)*                               | Live read-only `Map<String, V>` dictionary views with $O(1)$ lookup, skipping `null`/mismatched values.                    |
| `walk()` / `findAllSeq(key)` / `findAll(key)`                                            | `JMap`                                                       | Iterative, cycle-safe live DFS tree walk (`JsonNode` with lazy `.path`) and recursive search.                              |
| `toJsonString(pretty, indent)`                                                           | `JMap`, `List<JMap>`, `Sequence<JMap>`                       | Direct JSON serialization (`Sequence<JMap>` streams without intermediate list or `deepCopy`).                              |
| `deepCopy()` / `mergeWith(override, ignoreNulls, deepCopy)`                              | `JMap` *(+ `List<JMap>.deepCopy`)*                           | Iterative, cycle-safe deep clone and deep override merge (`ignoreNulls = false`, `deepCopy = true` by default).            |
| `putAt(path, value)` / `removeAt(path)`                                                  | `JMMap`                                                      | Atomic in-place mutation with container conflict checks and list-padding limits.                                           |
| `diff(other, listMode, matchBy)` / `applyDiff(diffs)`                                    | `JMap` / `JMMap`                                             | Iterative structural diffing (`INDEX` or linear-space Myers `LCS`) and atomic `deepCopy`-staged patching.                  |
| `innerJoin(...)` / `leftJoin(...)`                                                       | `Sequence<JMap>`, `Iterable<JMap>`                           | Lazy (`Sequence`) or eager isolated (`Iterable`) hash joins with path shorthands or `JsonScope` lambdas.                   |
| `sumExact(path)` / `sumExactOf { ... }` / `sum()`                                        | `Iterable<JMap>`, `Sequence<JMap>`, `JsonNumber` collections | Lossless exact decimal summation with no floating-point drift.                                                             |
| `shape(deepCopy = false) { ... }`                                                        | Top-level (`ShapeBuilder : JsonScope`)                       | Path-based builder DSL with `to`, `toIfNotNull`, optional deep-copy isolation, and implicit `JsonScope`.                   |
| `withJson { ... }` / `JsonScope`                                                         | Opt-in scope                                                 | Exposes `pick`, typed readers (`str`..`obj`), `objs`, `*Map` views, `walk`, and `findAll`/`findAllSeq` on nullable `Any?`. |

---

## 3. Parser Options & Safety Limits

```kotlin
val options = JsonParseOptions(
    maxDepth = 512,                     // Default 512; internally capped at 4096 (fully iterative)
    numberMode = NumberMode.STANDARD,   // STANDARD: Int/Long/Double (JsonNumber on >64-bit int, -0, overflow/underflow)
                                        // EXACT: all decimal & scientific tokens stay lossless JsonNumber
    strictSurrogates = true             // true = throw on unpaired \uD800..\uDFFF, false = emit \uFFFD
)
```

| Safety Guard                 | Behavior                                                                                                                    |
|:-----------------------------|:----------------------------------------------------------------------------------------------------------------------------|
| **Malformed JSON**           | Throws `JsonParseException(message, position)` with the exact zero-based character index.                                   |
| **UTF-8 BOM**                | Optional leading `\uFEFF` is accepted per RFC 8259 §8.1.                                                                    |
| **Nesting depth**            | Unified `4096` ceiling across parse, stringify, copy, merge, diff, walk, `Json.equals`, and `Json.key` (iterative).         |
| **Circular references**      | Reference-identity (`===`) cycle checks throw `IllegalArgumentException` instead of recursing forever.                      |
| **Surrogate pairs**          | Parser validates `\uD800..DFFF` pairs (`strictSurrogates`); serializer escapes lone surrogates as `\uXXXX`.                 |
| **Non-finite floats**        | Serializer rejects `NaN` / `±Infinity` with `IllegalArgumentException`; preserves `-0.0` across JVM, Native, and JS.        |
| **Unknown object values**    | Serializer falls back to `value.toString()` quoted as a JSON string; non-string map keys stringify via `toString()`.        |
| **List padding / exact sum** | `putAt` caps list padding at `100,000` elements; exact `JsonNumber` addition/subtraction caps expanded digits at `100,000`. |

---

## 4. Architecture (`commonMain`)

`jsonlite` consists of 12 single-responsibility files under `jsonlite/`:

| File                | Responsibility                                                                                                       |
|:--------------------|:---------------------------------------------------------------------------------------------------------------------|
| `JsonTypes.kt`      | `JMap`, `JMMap`, `MAX_TRAVERSAL_DEPTH`, `NumberMode`, `JsonParseOptions`, `JsonParseException`, `Json` namespace     |
| `JsonScope.kt`      | Opt-in `JsonScope` interface and `withJson { ... }` helper for nullable `Any?` values                                |
| `JsonNumber.kt`     | `JsonNumber`, RFC 8259 validator, exact decimal arithmetic, `sumExact`/`sum`, iterative `Json.equals`/`Json.key`     |
| `JsonPath.kt`       | Character-level path lexer, `isSimpleKey` fast path, key quoting/escaping, and index resolution                      |
| `JsonParser.kt`     | Iterative RFC 8259 parser with 2-way key cache, exact integer/`Double` fast paths, BOM, and surrogate checks         |
| `JsonSerializer.kt` | Iterative, cycle-safe serializer with direct `Sequence` streaming, primitive arrays, and lone-surrogate escaping     |
| `JsonWalk.kt`       | Lazy iterative `walk(): Sequence<JsonNode>`, `findAllSeq(key)`, and `findAll(key)`                                   |
| `JsonQuery.kt`      | `JMap` path `pick`, strict typed readers (`str`..`obj`), `objs` (`FilteredObjList`), and `*Map` (`FilteredValueMap`) |
| `JsonJoin.kt`       | Fluent `innerJoin` / `leftJoin` on `Sequence<JMap>` and `Iterable<JMap>` with `JoinedRowView` overlays               |
| `JsonBuilder.kt`    | `shape(deepCopy = false) { ... }` DSL (`ShapeBuilder : JsonScope`)                                                   |
| `JsonMutate.kt`     | Iterative `deepCopy` (maps, lists, sets, sequences, arrays), atomic `putAt`, `removeAt`, iterative `mergeWith`       |
| `JsonDiff.kt`       | Iterative `diff` (`INDEX` & linear-space Myers `LCS` with `matchBy`) and all-or-nothing `applyDiff`                  |

---

[README](../README.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · **API Reference** · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)
