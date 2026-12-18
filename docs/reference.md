[README](../README.md) · [Getting Started](getting-started.md) · [Paths](paths.md) · [Mutation & Diff](mutation-and-diff.md) · [Streams & Joins](streams-and-joins.md) · [Numbers](numbers-and-equality.md) · [Recipes](recipes.md) · **Reference**

# API Reference & Architecture

---

## 1. Scoping & Autocomplete Model

`jsonlite` separates its API into three clean layers so ordinary Kotlin types (`String`, `Int`, domain `Map<UserId, User>`) never get polluted in IDE autocomplete:

1. **JSON-typed top-level extensions:** Attached strictly to `JMap` (`Map<String, Any?>`), `JMMap` (`MutableMap<String, Any?>`), `List<JMap>`, `MutableList<JMMap>`, `Iterable<JMap>`, and `Sequence<JMap>`.
2. **`Json` namespace:** Universal `Any?` operations — parsing, building, serialization, NDJSON, copying, equality, canonical keys, diff/patch, and scalar converters (`Json.str`..`Json.bool`).
3. **Opt-in `withJson { ... }` (`JsonScope`):** Read-only path navigation (`pick`, `containsPath`, `str`..`obj`, `*List`, `*Map`, `walk`, `findAllSeq`, `findAll`) on nullable `Any?`. `JsonObjectBuilder`, join key extractors, and `diff` `matchBy` lambdas inherit `JsonScope` automatically.

---

## 2. Complete API Index

| API                                                                                      | Receiver / Scope                                             | Summary                                                                                                                                     |
|:-----------------------------------------------------------------------------------------|:-------------------------------------------------------------|:--------------------------------------------------------------------------------------------------------------------------------------------|
| `Json.parseObject` / `parseArray` / `parseAny`                                           | `Json`                                                       | Strict RFC 8259 / RFC 3629 parsing from `String`, UTF-8 `ByteArray`, or `(bytes, offset, length)` slice.                                    |
| `Json.parseObjectOrNull` / `parseArrayOrNull`                                            | `Json`                                                       | Non-throwing variants (`String`, `ByteArray`, slice) returning `null` on `JsonParseException`.                                              |
| `Json.parseLines` / `parseObjectLines`                                                   | `Json`                                                       | Lazy `Sequence` NDJSON parsers (`Sequence<String>`, `String`, `ByteArray`, or slice); skip blanks, report 1-based line numbers.             |
| `Json.stringify` / `stringifyToBytes` / `writeTo` / `writeBytesTo`                       | `Json`                                                       | Cycle-safe output to `String`, UTF-8 `ByteArray`, `Appendable`, or 4 KB UTF-8 sink (`JsonSerializeOptions`).                                |
| `Json.stringifyLines` / `stringifyLinesToBytes` / `writeLinesTo` / `writeLinesBytesTo`   | `Json`                                                       | Compact NDJSON writers (`Sequence` / `Iterable`) separated by `'\n'` without a trailing newline (`JsonSerializeOptions`; ignores `pretty`). |
| `Json.copy(value)`                                                                       | `Json`                                                       | Iterative, cycle-safe deep mutable copy for any `Any?` (maps, lists, sets, sequences, object & primitive arrays).                           |
| `Json.equals(left, right)` / `Json.key(value)`                                           | `Json`                                                       | Mathematical numeric & structural equality and `JsonKey` canonical hashable key (`key.value` preserves original value).                     |
| `Json.diff(left, right, ...)` / `Json.applyDiff(target, diffs)`                          | `Json`                                                       | Structural diffing (`INDEX` or Myers `LCS`) and atomic copy-patching for objects, root arrays, and scalars.                                 |
| `Json.str` / `int` / `long` / `dbl` / `num` / `bool`                                     | `Json`                                                       | Strict, non-wrapping scalar converters for arbitrary `Any?` values.                                                                         |
| `JsonPath.compile(path)` / `quote(key)` / `of(...)`                                      | `JsonPath`                                                   | Reusable compiled paths (`pick`, `exists`, typed reads, `putAt`, `removeAt`, `buildJsonObject`, `sumExact`) + injection-safe path builders. |
| `pick(path)` / `containsPath(path)`                                                      | `JMap`                                                       | Iterative path evaluator (`pick`) and existence check (`containsPath`, distinguishing missing vs. explicit `null`).                         |
| `str` / `int` / `long` / `dbl` / `num` / `bool` / `list` / `obj`                         | `JMap`                                                       | Strict, non-wrapping, null-safe typed path extractors.                                                                                      |
| `objList(path = "")`                                                                     | `JMap`                                                       | Live read-only `List<JMap>` view of objects in the array at `path`.                                                                         |
| `strList` / `intList` / `longList` / `dblList` / `numList` / `boolList`                  | `JMap` *(default `path = ""`)*                               | Live read-only typed `List<V>` array views skipping `null`/mismatched elements.                                                             |
| `strMap` / `intMap` / `longMap` / `dblMap` / `numMap` / `boolMap` / `listMap` / `objMap` | `JMap` *(default `path = ""`)*                               | Live read-only `Map<String, V>` dictionary views with `O(1)` lookup, skipping `null`/mismatched values.                                     |
| `walk()` / `findAllSeq(key)` / `findAll(key)`                                            | `JMap`                                                       | Iterative, cycle-safe live DFS tree walk (`JsonNode` with lazy `.path`) and recursive search.                                               |
| `toJsonString` / `toJsonBytes` / `writeJsonTo` / `writeJsonBytesTo`                      | `JMap`, `List<JMap>`, `Sequence<JMap>`                       | Direct output to `String`, UTF-8 `ByteArray`, `Appendable`, or 4 KB UTF-8 sink (`JsonSerializeOptions`).                                    |
| `toJsonLines` / `toJsonLinesBytes` / `writeJsonLinesTo` / `writeJsonLinesBytesTo`        | `Iterable<JMap>`, `Sequence<JMap>`                           | Compact NDJSON output to `String`, UTF-8 `ByteArray`, `Appendable`, or 4 KB UTF-8 sink.                                                     |
| `deepCopy()` / `mergeWith(override, ignoreNulls, deepCopy)`                              | `JMap` *(+ `List<JMap>.deepCopy`)*                           | Iterative, cycle-safe deep clone and deep override merge.                                                                                   |
| `putAt(path, value)` / `removeAt(path)`                                                  | `JMMap`, `MutableList<JMMap>`                                | Pre-validated atomic in-place mutation (`String` or `JsonPath`) with conflict checks and read-only promotion.                               |
| `diff(other, listMode, matchBy)` / `applyDiff(diffs)`                                    | `JMap` / `JMMap`, `List<JMap>` / `MutableList<JMMap>`        | Structural diffing (`INDEX` / Myers `LCS`) and atomic in-place patching.                                                                    |
| `innerJoin(...)` / `leftJoin(...)`                                                       | `Sequence<JMap>`, `Iterable<JMap>`                           | Lazy (`Sequence`, `JoinedRowView`) or eager isolated (`Iterable`) hash joins with path shorthands or `JsonScope` lambdas.                   |
| `sumExact(path)` / `sumExactOf { ... }` / `sum()`                                        | `Iterable<JMap>`, `Sequence<JMap>`, `JsonNumber` collections | Lossless exact decimal summation (`String` or compiled `JsonPath`).                                                                         |
| `buildJsonObject` / `Json.buildObject(deepCopy = false) { ... }`                         | Top-level / `Json` (`JsonObjectBuilder : JsonScope`)         | Flat path builder DSL with `put`/`putIfNotNull`, infix `set`/`setIfNotNull`, optional deep copy, and implicit `JsonScope`.                  |
| `withJson { ... }` / `JsonScope`                                                         | Opt-in read-only scope                                       | Exposes `pick`, `containsPath`, `str`..`obj`, `*List`, `*Map`, `walk`, and `findAll`/`findAllSeq` on `Any?`.                                |

---

## 3. Parser & Serializer Options & Safety Limits

```kotlin
val parseOptions = JsonParseOptions(
    maxDepth = 512,                     // Default 512; internally capped at 4096 (iterative)
    numberMode = NumberMode.STANDARD,   // STANDARD or EXACT
    strictSurrogates = true,            // true = reject unpaired \uD800..\uDFFF; false = emit \uFFFD
    allowDuplicateKeys = true           // true = last-wins; false = reject duplicate keys in same object
)

val serializeOptions = JsonSerializeOptions(
    pretty = false,                     // true = formatted output (ignored by NDJSON *Lines* writers)
    indent = "  ",                      // Indentation unit per nesting level when pretty = true
    sortKeys = false,                   // true = deterministic lexicographical key order at every depth
    strictTypes = false                 // true = throw JsonSerializeException on unknown values, non-String or null keys
)
```

| Guard                          | Behavior                                                                                                                                                                                                                |
|:-------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Malformed JSON / UTF-8**     | Throws `JsonParseException(message, position)` with exact char index (`String`) or relative byte offset (`ByteArray`). Invalid slice `offset`/`length` throws `IndexOutOfBoundsException` (not swallowed by `*OrNull`). |
| **UTF-8 BOM**                  | Optional leading `\uFEFF` (`String`) or `EF BB BF` (`ByteArray`) accepted per RFC 8259 §8.1.                                                                                                                            |
| **Nesting depth**              | Unified `4096` ceiling across parse, stringify, writeTo, copy, merge, diff, walk, `Json.equals`, and `Json.key`.                                                                                                        |
| **Circular references**        | Reference-identity (`===`) cycle checks throw `JsonSerializeException` (for serializers) or `IllegalArgumentException` (for copy/merge/diff/walk).                                                                      |
| **Surrogates & control chars** | Parser validates UTF-16 surrogates (`strictSurrogates`); serializers escape lone surrogates as `\uXXXX`; unquoted path keys reject raw `< 0x20` control chars.                                                          |
| **Non-finite floats**          | Serializers reject `NaN` / `±Infinity` with `JsonSerializeException` (`: IllegalArgumentException`) and preserve `-0.0` across all KMP targets.                                                                         |
| **Unknown values / keys**      | By default (`strictTypes = false`), serializers quote unknown values and non-string map keys via `toString()` and skip `null` keys; `strictTypes = true` rejects them with `JsonSerializeException`.                    |
| **Allocation caps**            | `putAt` caps list null-padding at `100,000` elements; exact `JsonNumber` addition/subtraction caps expanded digits at `100,000`.                                                                                        |

---

## 4. Architecture & Verification

`jsonlite` lives in 14 single-responsibility files under `src/commonMain/kotlin/jsonlite/`:

| File                    | Responsibility                                                                                                                                                                  |
|:------------------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `JsonTypes.kt`          | `JMap`, `JMMap`, `JsonKey`, `NumberMode`, `JsonParseOptions`, `JsonParseException`, `JsonSerializeOptions`, `JsonSerializeException`, NDJSON `parseLines`, and `Json` namespace |
| `JsonScope.kt`          | Opt-in read-only `JsonScope` interface and `withJson { ... }` helper                                                                                                            |
| `JsonNumber.kt`         | `JsonNumber`, RFC 8259 validator, exact decimal arithmetic, `ExactDecimalAccumulator`, `sumExact`, `Json.equals` / `key`                                                        |
| `JsonPath.kt`           | `JsonPath.compile` / `quote` / `of` / `exists`, path lexer, `isSimpleKey` fast path, and index resolution                                                                       |
| `JsonParser.kt`         | Hybrid RFC 8259 `String` parser with key cache, Clinger fast-double path, BOM, duplicate-key & surrogate checks                                                                 |
| `Utf8JsonParser.kt`     | Hybrid RFC 8259 / RFC 3629 direct UTF-8 `ByteArray` & slice parser with inline UTF-8 validation                                                                                 |
| `JsonSerializer.kt`     | Hybrid shallow/iterative `String` & `Appendable` serializer (`JsonSerializeOptions`), NDJSON lines, and chunked flushing                                                        |
| `Utf8JsonSerializer.kt` | Hybrid shallow/iterative direct UTF-8 `ByteArray` & 4 KB chunk-sink serializer (`toJsonBytes`, `writeJsonBytesTo`, NDJSON bytes)                                                |
| `JsonWalk.kt`           | Lazy iterative `walk(): Sequence<JsonNode>`, `findAllSeq(key)`, and `findAll(key)`                                                                                              |
| `JsonQuery.kt`          | Iterative `pick` & `containsPath`, strict typed readers (`str`..`obj`), `*List`, and `*Map` live views                                                                          |
| `JsonJoin.kt`           | Fluent `innerJoin` / `leftJoin` on `Sequence<JMap>` and `Iterable<JMap>` with `JoinedRowView` overlays                                                                          |
| `JsonBuilder.kt`        | `buildJsonObject` / `JsonObjectBuilder : JsonScope` DSL (`put`/`set`) supporting `String` and compiled `JsonPath`                                                               |
| `JsonMutate.kt`         | Hybrid shallow/iterative `deepCopy` & `mergeWith`, plus atomic `putAt` / `removeAt` with read-only promotion                                                                    |
| `JsonDiff.kt`           | Hybrid shallow/iterative `JsonDiff` (`INDEX` & Myers `LCS`) and atomic `applyDiff`                                                                                              |

**Verification modules:**
- `src/commonTest/` — 7 domain contract/fuzz suites (`JsonParserTest`, `JsonSerializerTest`, `JsonNumberTest`, `JsonPathAndQueryTest`, `JsonMutateAndBuilderTest`, `JsonDiffTest`, `JsonJoinTest`) plus `JsonLiteTest` across JVM, Native, JS, and WasmJS.
- `:conformance` — Isolated KMP test-only module running Nicolas Seriot's [`JSONTestSuite`](../conformance/README.md) (`y_*`, `n_*`, `i_*`, `test_transform/`) across JVM, Native, JS, and WasmJS for both `String` and UTF-8 `ByteArray` engines (`:conformance:allTests`, HTML reports via `:conformance:generateReport`).
