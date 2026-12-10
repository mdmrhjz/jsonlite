[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · **Numbers & Equality** · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)

# Numbers, Exact Math & Value Equality

JSON has a single `number` type, while Kotlin Multiplatform runs across JVM, Native, JS, and Wasm with different numeric runtimes. `jsonlite` handles exact integer bounds, arbitrary-precision decimals, mixed numeric arrays, and cross-platform equality without external dependencies.

---

## 1. `NumberMode.STANDARD` vs. `NumberMode.EXACT`

| Input Token                      | `NumberMode.STANDARD` *(default)*                                         | `NumberMode.EXACT`              |
|:---------------------------------|:--------------------------------------------------------------------------|:--------------------------------|
| `42`, `-7`                       | `Int`                                                                     | `Int`                           |
| `9000000000` (`> Int.MAX_VALUE`) | `Long`                                                                    | `Long`                          |
| `999999999999999999999999999999` | `JsonNumber` *(no silent overflow)*                                       | `JsonNumber`                    |
| `19.95`, `1e2`                   | `Double` *(IEEE 754; rounds beyond ~15–17 significant digits)*            | `JsonNumber` *(lossless token)* |
| `1e999`, `1e-999`                | `JsonNumber` *(falls back on `Double` overflow or underflow)*             | `JsonNumber`                    |
| `-0`                             | `JsonNumber("-0")` *(sign preserved; `Int`/`Long` cannot represent `-0`)* | `JsonNumber("-0")`              |
| `-0.0`, `-0e0`                   | `Double(-0.0)` *(sign preserved on output across JVM, Native, and JS)*    | `JsonNumber("-0.0")` / `"-0e0"` |

> **Rule of thumb:** Use `NumberMode.STANDARD` for general payloads and telemetry; switch to `NumberMode.EXACT` for currency, ledgers, or decimals needing more than ~15 significant digits.

---

## 2. Exact Decimal Arithmetic (`JsonNumber`, `numList`, `sumExact`)

`JsonNumber(raw: String)` validates RFC 8259 number grammar and supports exact $O(N)$ comparison (`compareTo`, `numericallyEquals`), drift-free `+`, `-`, unary `-`, exact conversions (`toIntOrNull()`, `toLongOrNull()`, `toDoubleOrNull()`), and collection summation (`sum()`, `sumExact(path)`, `sumExactOf { ... }`).

```kotlin
val invoice = Json.parseObject(
    """{"subtotal": 19.95, "tax": 1.05, "prices": [10, 19.95, 0.05], "txId": 999999999999999999999999999999}""",
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val total = invoice.num("subtotal")!! + invoice.num("tax")!! // JsonNumber("21.00")
val txId  = invoice.num("txId")?.raw                         // "999999999999999999999999999999"

// Mixed numeric arrays ([Int(10), JsonNumber("19.95"), JsonNumber("0.05")]) convert uniformly via numList()
val listTotal = invoice.numList("prices").sum()              // JsonNumber("30.00")

// Loose Any? values from walk() or findAllSeq() convert cleanly via Json.int / Json.long / Json.dbl / Json.num
val maxPort = dump.findAllSeq("port").mapNotNull(Json::int).maxOrNull()

// Collection / Sequence exact summation (accepts String or compiled JsonPath; skips missing/null/non-finite)
val orderTotal = orders.sumExact("amount")
val customTotal = orders.asSequence().sumExactOf { it.num("net") }
```

### Important Caveats

- **Lexical `==` vs. Numeric `numericallyEquals`:** `JsonNumber` is a `data class` whose `equals` (`==`) compares exact lexical tokens (`JsonNumber("20.00") != JsonNumber("20")`) so JSON round-tripping stays lossless. Because `+`, `-`, and `sumExact` preserve decimal scale (trailing zeros like `"20.00"`), always compare computed totals by value using `numericallyEquals(...)`, `compareTo(...) == 0`, or `Json.equals(...)`.
- **100,000-Digit Expansion Safety Limit:** Exact addition/subtraction (`+`, `-`, `sum`, `sumExact`, `sumExactOf`) cap expanded decimal representations at `100,000` digits to prevent OOM on hostile exponents (such as `1e999999999 + 1`). One value exceeding that limit throws `IllegalArgumentException` and aborts the sum. (`compareTo` and `numericallyEquals` do not expand exponent zeros and remain $O(N)$ at any exponent size.)
- **Strict Non-Wrapping Conversions & Binary64 Integer Parity:** `doc.int()`, `doc.long()`, `Json.int()`, `Json.long()`, `JsonNumber.toIntOrNull()`, and `JsonNumber.toLongOrNull()` never silently wrap or saturate. Integral decimals (`5.00`, `1e2`, `-0`) convert cleanly, while fractional (`1.5`) or out-of-range values return `null`. For finite `Double` values in `[-2^63, 2^63)` with `|d| > 2^53` (where every binary64 value is an exact integer), `Json.num(d)` emits `d.toLong().toString()` so `Json.num`, `Json.long`, `Json.equals`, `Json.key`, and `sumExact` all agree on the exact integer value.

---

## 3. Structural Equality & Canonical Grouping (`Json.equals`, `Json.key`)

Standard Kotlin `Map` equality and `groupBy` treat `1`, `1L`, `1.0`, and `JsonNumber("1.00")` as distinct values. `jsonlite` provides iterative, cycle-safe value equality and a public `JsonKey` wrapper:

```kotlin
Json.equals(1, 1L)                      // true
Json.equals(1, 1.0)                     // true
Json.equals(1, JsonNumber("1.00"))      // true
Json.equals(0, -0.0)                    // true
Json.equals(JsonNumber("-0"), 0)        // true
Json.equals(1, "1")                     // false (strict type distinction)
Json.equals(Double.NaN, Float.NaN)      // true  (consistent across JVM, Native, JS)

// Group or deduplicate untyped mixed-numeric keys safely with Kotlin stdlib
val byCustomer: Map<JsonKey, List<JMap>> = rows.groupBy { Json.key(it["customerId"]) }
for ((key, bucket) in byCustomer) {
    println("customerId=${key.value} -> ${bucket.size} rows") // key.value preserves the original value
}
val uniqueIds = rows.distinctBy { Json.key(it["id"]) }
```

`JsonKey` preserves the original value on `.value`, formats cleanly with `toString()`, and aligns with `Json.equals` across numbers, lists, and maps. `diff`, `innerJoin`, and `leftJoin` apply the same canonical rules automatically.

---

## 4. Prefer `Double` or `JsonNumber` Over `Float`

JSON has no 32-bit float type. If you construct maps by hand in Kotlin, **prefer `Double` or `JsonNumber` over `Float`**:

- **`Float` text varies by platform:** `Float.toString()` produces `"1.1"` on JVM/Native, while Kotlin/JS erases `Float` to a 64-bit JS `number`.
- **`num()` vs. `Json.equals()` on JVM/Native:** `mapOf("v" to 1.1f).num("v")` formats via `Float.toString()` (`JsonNumber("1.1")`), whereas `Json.equals` and `Json.key` widen binary32 `1.1f` to its actual IEEE 754 `Double` value (`1.100000023841858`), so `Json.equals(1.1f, JsonNumber("1.1"))` is `false` on JVM/Native.

Using `Double` (or `JsonNumber` for exact decimals) eliminates all platform drift.

---

[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · **Numbers & Equality** · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · [Examples](EXAMPLES.md) · [Comparison](COMPARISON.md)
