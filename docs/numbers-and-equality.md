[README](../README.md) · [Getting Started](getting-started.md) · [Paths](paths.md) · [Mutation & Diff](mutation-and-diff.md) · [Streams & Joins](streams-and-joins.md) · **Numbers** · [Recipes](recipes.md) · [Reference](reference.md)

# Numbers, Exact Math & Value Equality

JSON has a single `number` type, while Kotlin Multiplatform runs across JVM, Native, JS, and Wasm. `jsonlite` provides lossless arbitrary-precision decimals, strict integer conversions, and consistent cross-platform equality with zero dependencies.

---

## 1. `NumberMode.STANDARD` vs. `NumberMode.EXACT`

| Input Token                      | `NumberMode.STANDARD` *(default)*            | `NumberMode.EXACT`              |
|:---------------------------------|:---------------------------------------------|:--------------------------------|
| `42`, `-7`                       | `Int`                                        | `Int`                           |
| `9000000000` (`> Int.MAX_VALUE`) | `Long`                                       | `Long`                          |
| `999999999999999999999999999999` | `JsonNumber` *(never overflows)*             | `JsonNumber`                    |
| `19.95`, `1e2`                   | `Double` *(IEEE 754)*                        | `JsonNumber` *(lossless)*       |
| `1e999`, `1e-999`                | `JsonNumber` *(overflow/underflow fallback)* | `JsonNumber`                    |
| `-0`                             | `JsonNumber("-0")` *(sign preserved)*        | `JsonNumber("-0")`              |
| `-0.0`, `-0e0`                   | `Double(-0.0)` *(sign preserved on output)*  | `JsonNumber("-0.0")` / `"-0e0"` |

Use `STANDARD` for general payloads and telemetry; use `EXACT` for money, ledgers, or decimals needing more than ~15 significant digits.

---

## 2. Exact Decimal Math (`JsonNumber`, `sumExact`)

`JsonNumber(raw: String)` validates RFC 8259 grammar and supports `O(N)` comparison (`compareTo`, `numericallyEquals`), drift-free arithmetic (`+`, `-`, unary `-`), strict conversions (`toIntOrNull()`, `toLongOrNull()`, `toDoubleOrNull()`), and exact collection summation:

```kotlin
val invoice = Json.parseObject(
    """{"subtotal": 19.95, "tax": 1.05, "prices": [10, 19.95, 0.05], "txId": 999999999999999999999999999999}""",
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val total = invoice.num("subtotal")!! + invoice.num("tax")!! // JsonNumber("21.00")
val txId  = invoice.num("txId")?.raw                         // "999999999999999999999999999999"

// Mixed numeric arrays ([Int(10), JsonNumber("19.95"), JsonNumber("0.05")])
val listTotal = invoice.numList("prices").sum()              // JsonNumber("30.00")

// Collection / Sequence summation (accepts String or compiled JsonPath)
val amountPath = JsonPath.compile("amount")
val orderTotal = orders.sumExact(amountPath)
val netTotal   = orders.asSequence().sumExactOf { it.num("net") }

// Loose Any? scalar converters (e.g., from walk() or findAllSeq())
val maxPort = dump.findAllSeq("port").mapNotNull(Json::int).maxOrNull()
```

---

## 3. Structural Equality & Canonical Keys (`Json.equals`, `Json.key`)

Standard Kotlin `==` and `groupBy` treat `1`, `1L`, `1.0`, and `JsonNumber("1.00")` as different keys. `Json.equals` and `Json.key` normalize numbers by mathematical value while keeping distinct JSON types apart:

```kotlin
Json.equals(1, 1L)                      // true
Json.equals(1, 1.0)                     // true
Json.equals(1, JsonNumber("1.00"))      // true
Json.equals(0, -0.0)                    // true
Json.equals(1, "1")                     // false (Number != String)
Json.equals(Double.NaN, Float.NaN)      // true  (consistent across JVM, Native, JS)

// Group or deduplicate mixed-numeric keys safely with Kotlin stdlib
val byCustomer: Map<JsonKey, List<JMap>> = rows.groupBy { Json.key(it["customerId"]) }
for ((key, bucket) in byCustomer) {
    println("customerId=${key.value} -> ${bucket.size} rows") // key.value preserves original value
}
val unique = rows.distinctBy { Json.key(it["id"]) }
```

`diff`, `innerJoin`, and `leftJoin` use the same canonical numeric matching automatically.

---

## 4. Important Rules & Cross-Platform Notes

- **Lexical `==` vs. numeric equality:** `JsonNumber` is a `data class` whose `==` compares exact lexical text (`JsonNumber("20.00") != JsonNumber("20")`) so JSON round-tripping stays lossless. Because `+`, `-`, and `sumExact` preserve decimal scale, compare computed totals with `numericallyEquals(...)`, `compareTo(...) == 0`, or `Json.equals(...)`.
- **100,000-digit safety cap:** Exact addition/subtraction (`+`, `-`, `sum`, `sumExact`, `sumExactOf`) cap expanded decimal digits at `100,000` to prevent OOM on hostile exponents (`1e999999999 + 1` throws `IllegalArgumentException`). `compareTo` and `numericallyEquals` never expand exponent zeros and remain `O(N)` at any exponent size.
- **Strict integer conversions:** `int()`, `long()`, `Json.int()`, `Json.long()`, `toIntOrNull()`, and `toLongOrNull()` accept exact integral decimals (`5.00`, `1e2`, `-0`) and return `null` on fractional or out-of-range values. For finite `Double`s in `[-2^63, 2^63)` with `|d| > 2^53`, `Json.num(d)` emits `d.toLong().toString()` so `num`, `long`, `equals`, `key`, and `sumExact` stay consistent.
- **Prefer `Double` or `JsonNumber` over `Float`:** JSON has no 32-bit float type, and `Float` erases to 64-bit JS `number` on Kotlin/JS while staying binary32 on JVM/Native (where `1.1f.toDouble() != 1.1`). Stick to `Double` or `JsonNumber` in hand-built maps for identical behavior on every platform.
