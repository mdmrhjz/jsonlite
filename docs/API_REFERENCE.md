[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · **API Reference** · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)

# API Reference, Scoping & Architecture

---

## 1. Scoping & Autocomplete Hygiene

`jsonlite` splits its public API into three layers so ordinary Kotlin types (`String`, `Int`, domain `Map<UserId, User>`) never get cluttered in IDE autocomplete:

1. **Top-level JSON extensions:** Attached strictly to `JMap` (`Map<String, Any?>`), `JMMap` (`MutableMap<String, Any?>`), `List<JMap>`, `MutableList<JMMap>`, `Iterable<JMap>`, and `Sequence<JMap>`.
2. **`Json` namespace:** Universal `Any?` operations (`Json.parseObject`, `Json.parseObjectOrNull`, `Json.parseArray`, `Json.parseArrayOrNull`, `Json.parseAny`, `Json.parseLines`, `Json.parseObjectLines`, `Json.stringify`, `Json.stringifyToBytes`, `Json.writeTo`, `Json.writeBytesTo`, `Json.stringifyLines`, `Json.stringifyLinesToBytes`, `Json.writeLinesTo`, `Json.writeLinesBytesTo`, `Json.copy`, `Json.equals`, `Json.key`, `Json.diff`, `Json.applyDiff`, and scalar converters `Json.str`..`Json.bool`).
3. **Opt-in `withJson { ... }` (`JsonScope`):** Read-only navigation (`pick`, `containsPath`, `str`..`obj`, `objs`, `strList`..`boolList`, `strMap`..`objMap`, `walk`, `findAllSeq`, `findAll`) on nullable `Any?`. `ShapeBuilder`, join key extractors, and `diff` `matchBy` lambdas inherit `JsonScope` automatically.

```kotlin
val raw = Json.parseArray("""[{"user": {"name": "Ada"}}]""")
val name = withJson { raw.str("[0].user.name") } // "Ada"
val json = Json.stringify(Json.copy(raw))
```

---

## 2. Complete API Table

| API                                                                                      | Receiver / Scope                                             | Description                                                                                                                          |
|:-----------------------------------------------------------------------------------------|:-------------------------------------------------------------|:-------------------------------------------------------------------------------------------------------------------------------------|
| `Json.parseObject` / `Json.parseArray` / `Json.parseAny`                                 | `Json`                                                       | Hybrid RFC 8259 parsing from `String`, UTF-8 `ByteArray`, or `(bytes, offset, length)` slice with BOM, depth cap, and `NumberMode`.  |
| `Json.parseObjectOrNull` / `Json.parseArrayOrNull`                                       | `Json`                                                       | Non-throwing overloads (`String`, `ByteArray`, slice) returning `null` on `JsonParseException`.                                      |
| `Json.parseLines` / `Json.parseObjectLines`                                              | `Json`                                                       | Lazy `Sequence` NDJSON / JSON Lines parsers (`Sequence<String>`, `String`, `ByteArray`, or slice); skip blanks, report line number.  |
| `Json.stringify` / `stringifyToBytes` / `writeTo` / `writeBytesTo`                       | `Json`                                                       | Hybrid shallow/iterative, cycle-safe output to `String`, UTF-8 `ByteArray`, `Appendable`, or 4 KB byte sink (`sortKeys` supported).  |
| `Json.stringifyLines` / `stringifyLinesToBytes` / `writeLinesTo` / `writeLinesBytesTo`   | `Json`                                                       | Compact NDJSON / JSON Lines writers (`Sequence`/`Iterable`) separated by `'\n'` without a trailing newline (`sortKeys` supported).   |
| `Json.copy(value)`                                                                       | `Json`                                                       | Iterative, cycle-safe deep mutable clone for any `Any?` (maps, lists, sets, sequences, object & primitive arrays).                   |
| `Json.equals(left, right)` / `Json.key(value)`                                           | `Json`                                                       | Value-based structural equality and `JsonKey` canonical hashable key (`key.value` preserves the original value).                     |
| `Json.diff(left, right, ...)` / `Json.applyDiff(target, diffs)`                          | `Json`                                                       | Structural diffing (`INDEX` or Myers `LCS`) and atomic copy-patching for any JSON value (objects, root arrays, scalars).             |
| `Json.str` / `int` / `long` / `dbl` / `num` / `bool`                                     | `Json`                                                       | Strict, non-wrapping scalar converters for arbitrary `Any?` values (e.g., `findAllSeq("port").mapNotNull(Json::int)`).               |
| `JsonPath.compile(path)` / `JsonPath.quote(key)` / `JsonPath.of(...)`                    | `JsonPath`                                                   | Immutable pre-compiled path (`pick`, `exists`, typed reads, `putAt`, `removeAt`, `shape`) plus injection-safe dynamic path builders. |
| `pick(path)` / `containsPath(path)`                                                      | `JMap`                                                       | Iterative read path evaluator (`pick`) and existence check (`containsPath`, distinguishing missing keys from explicit `null`).       |
| `str` / `int` / `long` / `dbl` / `num` / `bool` / `list` / `obj`                         | `JMap`                                                       | Strict, non-wrapping, null-safe typed path extractors (`list` returns `List<Any?>?`, `obj` returns `JMap?`).                         |
| `objs(path = "")`                                                                        | `JMap`                                                       | Live read-only `List<JMap>` view of objects in the array at `path` (do not mutate source list while iterating).                      |
| `strList` / `intList` / `longList` / `dblList` / `numList` / `boolList`                  | `JMap` *(default `path = ""`)*                               | Live read-only typed `List<V>` array views converting mixed numeric tokens and skipping `null`/mismatched elements.                  |
| `strMap` / `intMap` / `longMap` / `dblMap` / `numMap` / `boolMap` / `listMap` / `objMap` | `JMap` *(default `path = ""`)*                               | Live read-only `Map<String, V>` dictionary views with $O(1)$ lookup, skipping `null`/mismatched values.                              |
| `walk()` / `findAllSeq(key)` / `findAll(key)`                                            | `JMap`                                                       | Iterative, cycle-safe live DFS tree walk (`JsonNode` with lazy `.path`) and recursive search.                                        |
| `toJsonString` / `toJsonBytes` / `writeJsonTo` / `writeJsonBytesTo`                      | `JMap`, `List<JMap>`, `Sequence<JMap>`                       | Direct JSON output to `String`, UTF-8 `ByteArray`, `Appendable`, or 4 KB UTF-8 sink (`pretty`, `indent`, `sortKeys`).                |
| `toJsonLines` / `toJsonLinesBytes` / `writeJsonLinesTo` / `writeJsonLinesBytesTo`        | `Iterable<JMap>`, `Sequence<JMap>`                           | Compact NDJSON / JSON Lines output to `String`, UTF-8 `ByteArray`, `Appendable`, or 4 KB UTF-8 sink (no trailing newline).           |
| `deepCopy()` / `mergeWith(override, ignoreNulls, deepCopy)`                              | `JMap` *(+ `List<JMap>.deepCopy`)*                           | Iterative, cycle-safe deep clone (`JMMap` / `MutableList<JMMap>`) and deep override merge.                                           |
| `putAt(path, value)` / `removeAt(path)`                                                  | `JMMap`, `MutableList<JMMap>`                                | Atomic in-place mutation (`String` or compiled `JsonPath`) with conflict checks, padding limits, and read-only promotion.            |
| `diff(other, listMode, matchBy)` / `applyDiff(diffs)`                                    | `JMap` / `JMMap`, `List<JMap>` / `MutableList<JMMap>`        | Iterative `JsonDiff` (`INDEX` or Myers `LCS` with `JsonScope` `matchBy`) and atomic in-place patching.                               |
| `innerJoin(...)` / `leftJoin(...)`                                                       | `Sequence<JMap>`, `Iterable<JMap>`                           | Lazy (`Sequence`) or eager isolated (`Iterable`) hash joins with path shorthands or `JsonScope` lambdas.                             |
| `sumExact(path)` / `sumExactOf { ... }` / `sum()`                                        | `Iterable<JMap>`, `Sequence<JMap>`, `JsonNumber` collections | Lossless exact decimal summation (`String` or compiled `JsonPath`) with no floating-point drift.                                     |
| `shape(deepCopy = false) { ... }`                                                        | Top-level (`ShapeBuilder : JsonScope`)                       | Path-based builder DSL with `to`, `toIfNotNull`, optional deep-copy isolation, and implicit `JsonScope`.                             |
| `withJson { ... }` / `JsonScope`                                                         | Opt-in read-only scope                                       | Exposes `pick`, `containsPath`, `str`..`obj`, `objs`, `*List`, `*Map`, `walk`, and `findAll`/`findAllSeq` on nullable `Any?`.        |

---

## 3. Parser Options & Safety Limits

```kotlin
val options = JsonParseOptions(
    maxDepth = 512,                     // Default 512; internally capped at 4096 (iterative)
    numberMode = NumberMode.STANDARD,   // STANDARD: Int/Long/Double (JsonNumber on >64-bit int, -0, overflow/underflow)
                                        // EXACT: all decimal & scientific tokens stay lossless JsonNumber
    strictSurrogates = true             // true = throw on unpaired \uD800..\uDFFF, false = emit \uFFFD
)
```

| Safety Guard                 | Behavior                                                                                                                                                                                                                      |
|:-----------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Malformed JSON / UTF-8**   | Throws `JsonParseException(message, position)` with the exact character index (`String`) or relative byte offset (`ByteArray`); invalid slice `offset`/`length` throws `IndexOutOfBoundsException` (not caught by `*OrNull`). |
| **UTF-8 BOM**                | Optional leading `\uFEFF` (`String`) or 3-byte `EF BB BF` (`ByteArray`) is accepted per RFC 8259 §8.1.                                                                                                                        |
| **Nesting depth**            | Unified `4096` ceiling across parse, stringify, writeTo, copy, merge, diff, walk, `Json.equals`, and `Json.key` (iterative).                                                                                                  |
| **Circular references**      | Reference-identity (`===`) cycle checks throw `IllegalArgumentException` instead of recursing forever.                                                                                                                        |
| **Surrogate pairs**          | Parser validates `\uD800..DFFF` pairs (`strictSurrogates`); serializer escapes lone surrogates as `\uXXXX`.                                                                                                                   |
| **Non-finite floats**        | Serializer rejects `NaN` / `±Infinity` with `IllegalArgumentException`; preserves `-0.0` across JVM, Native, and JS.                                                                                                          |
| **Unknown object values**    | Serializer falls back to `value.toString()` quoted as a JSON string; non-string map keys stringify via `toString()`.                                                                                                          |
| **List padding / exact sum** | `putAt` caps list padding at `100,000` elements; exact `JsonNumber` addition/subtraction caps expanded digits at `100,000`.                                                                                                   |

---

## 4. Architecture (`commonMain`)

`jsonlite` consists of 14 single-responsibility files under `jsonlite/`:

| File                    | Responsibility                                                                                                                     |
|:------------------------|:-----------------------------------------------------------------------------------------------------------------------------------|
| `JsonTypes.kt`          | `JMap`, `JMMap`, `JsonKey`, `NumberMode`, `JsonParseOptions`, `JsonParseException`, NDJSON `parseLines`, and `Json` namespace      |
| `JsonScope.kt`          | Opt-in read-only `JsonScope` interface and `withJson { ... }` helper for nullable `Any?` values                                    |
| `JsonNumber.kt`         | `JsonNumber`, RFC 8259 validator, exact decimal arithmetic, `ExactDecimalAccumulator`, `sumExact`, `Json.equals`/`key`             |
| `JsonPath.kt`           | `JsonPath.compile`/`quote`/`of`/`exists`, path lexer, `isSimpleKey` fast path, cached write steps, and index resolution            |
| `JsonParser.kt`         | Hybrid RFC 8259 `String` parser with deferred key cache, exact integer/`Double` fast paths, BOM, and surrogate checks              |
| `Utf8JsonParser.kt`     | Hybrid RFC 8259 / RFC 3629 direct UTF-8 `ByteArray` & slice parser with inline UTF-8 validation and zero-alloc keys                |
| `JsonSerializer.kt`     | Hybrid shallow/iterative `String` & `Appendable` serializer with `sortKeys`, NDJSON lines, and lone-surrogate escaping             |
| `Utf8JsonSerializer.kt` | Hybrid shallow/iterative direct UTF-8 `ByteArray` & 4 KB chunk-sink serializer (`toJsonBytes`, `writeJsonBytesTo`, NDJSON bytes)   |
| `JsonWalk.kt`           | Lazy iterative `walk(): Sequence<JsonNode>`, `findAllSeq(key)`, and `findAll(key)`                                                 |
| `JsonQuery.kt`          | Iterative path `pick` & `containsPath`, strict typed readers (`str`..`obj`), `objs`, `*List` views, and `*Map` dictionary views    |
| `JsonJoin.kt`           | Fluent `innerJoin` / `leftJoin` on `Sequence<JMap>` and `Iterable<JMap>` with `JoinedRowView` overlays                             |
| `JsonBuilder.kt`        | `shape(deepCopy = false) { ... }` DSL (`ShapeBuilder : JsonScope`) supporting `String` and compiled `JsonPath`                     |
| `JsonMutate.kt`         | Hybrid shallow/iterative `deepCopy` & `mergeWith`, plus atomic `putAt`/`removeAt` (`String` & `JsonPath`) with read-only promotion |
| `JsonDiff.kt`           | Hybrid shallow/iterative `JsonDiff` (`INDEX` & Myers `LCS` across objects/arrays/scalars) and atomic `applyDiff`                   |

---

[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · **API Reference** · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)
