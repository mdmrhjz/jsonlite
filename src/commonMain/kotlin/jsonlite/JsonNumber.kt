package jsonlite

/**
 * Lossless representation of a JSON number's exact lexical token.
 *
 * Used automatically when an integer exceeds `Long.MAX_VALUE`, when a decimal overflows or
 * underflows `Double`, for `-0`, or for all decimal/exponent numbers under [NumberMode.EXACT].
 *
 * By design, [equals] compares exact lexical tokens (`JsonNumber("1.0") != JsonNumber("1.00")`)
 * to preserve lossless JSON round-tripping, whereas [compareTo] and [numericallyEquals] compare
 * exact numeric value (`JsonNumber("1.0").compareTo(JsonNumber("1.00")) == 0`).
 *
 * Exact addition/subtraction ([plus], [minus], `sumExact`) preserve decimal scale (trailing zeros,
 * e.g., `"19.95" + "0.05" == "20.00"`), so compare computed totals with [numericallyEquals] or
 * [Json.equals] rather than `==`, and note the 100,000-digit expansion safety limit.
 *
 * @property raw Valid RFC 8259 JSON number text (e.g., `"19.95"` or `"999999999999999999999999999999"`).
 * @throws IllegalArgumentException if [raw] is not a valid RFC 8259 JSON number.
 */
data class JsonNumber(val raw: String) : Comparable<JsonNumber> {
    init {
        require(isValidJsonNumber(raw)) { "Invalid JSON number literal: '$raw'" }
    }

    companion object {
        /** Exact zero (`"0"`). */
        val ZERO: JsonNumber = JsonNumber("0")
    }

    /**
     * Converts this number to an exact [Int] without wrapping or saturating, supporting
     * integral decimals/exponents (e.g., `"5.00"`, `"1e2"`, `"-0"`).
     * Returns `null` if fractional or outside `Int.MIN_VALUE..Int.MAX_VALUE`.
     */
    fun toIntOrNull(): Int? = exactIntFromValidJsonNumber(raw)

    /**
     * Converts this number to an exact [Long] without wrapping or saturating, supporting
     * integral decimals/exponents (e.g., `"5.00"`, `"1e2"`, `"-0"`).
     * Returns `null` if fractional or outside `Long.MIN_VALUE..Long.MAX_VALUE`.
     */
    fun toLongOrNull(): Long? = exactLongFromValidJsonNumber(raw)

    /** Parses [raw] as a finite [Double], or returns `null` on overflow. */
    fun toDoubleOrNull(): Double? = raw.toDoubleOrNull()?.takeIf { it.isFinite() }

    /** Returns `true` if this number and [other] represent the exact same mathematical value. */
    fun numericallyEquals(other: JsonNumber): Boolean = compareTo(other) == 0

    /**
     * Exact O(N) numeric comparison across integers, decimals, and scientific notation
     * without expanding exponent zeros into memory.
     */
    override fun compareTo(other: JsonNumber): Int = compareDecimalStrings(this.raw, other.raw)

    /** Returns the exact arithmetic negation of this number (normalizing `-0` to `"0"`). */
    operator fun unaryMinus(): JsonNumber = JsonNumber(negateDecimalString(this.raw))

    /**
     * Lossless exact addition of two JSON numbers without floating-point drift, preserving
     * decimal scale (e.g., `"19.95" + "0.05"` yields `JsonNumber("20.00")`). Compare results by
     * value using [numericallyEquals] or [Json.equals].
     *
     * @throws IllegalArgumentException if expanding an extreme exponent would exceed the 100,000-digit safety limit.
     */
    operator fun plus(other: JsonNumber): JsonNumber = JsonNumber(addDecimalStrings(this.raw, other.raw))

    /**
     * Lossless exact subtraction of two JSON numbers without floating-point drift, preserving
     * decimal scale. Compare results by value using [numericallyEquals] or [Json.equals].
     *
     * @throws IllegalArgumentException if expanding an extreme exponent would exceed the 100,000-digit safety limit.
     */
    operator fun minus(other: JsonNumber): JsonNumber = this + (-other)

    override fun toString(): String = raw
}

/**
 * Validates that [s] conforms strictly to RFC 8259 number grammar.
 */
internal fun isValidJsonNumber(s: String): Boolean {
    if (s.isEmpty()) return false
    var i = 0
    val n = s.length

    if (s[i] == '-') {
        i++
        if (i == n) return false
    }

    when (s[i]) {
        '0' -> {
            i++
            if (i < n && s[i] in '0'..'9') return false
        }
        in '1'..'9' -> {
            while (i < n && s[i] in '0'..'9') i++
        }
        else -> return false
    }

    if (i < n && s[i] == '.') {
        i++
        val fracStart = i
        while (i < n && s[i] in '0'..'9') i++
        if (i == fracStart) return false
    }

    if (i < n && (s[i] == 'e' || s[i] == 'E')) {
        i++
        if (i < n && (s[i] == '+' || s[i] == '-')) i++
        val expStart = i
        while (i < n && s[i] in '0'..'9') i++
        if (i == expStart) return false
    }

    return i == n
}

// -----------------------------------------------------------------------------
// Canonical Numeric Equality & Key Normalization (Iterative, Cycle-Safe)
// -----------------------------------------------------------------------------

/**
 * Normalized scientific form: `value = (-1)^negative * 0.<sigDigits> * 10^exp10`,
 * or `(false, "0", "0")` when the value is zero.
 */
internal data class NormalizedSci(
    val negative: Boolean,
    val sigDigits: String,
    val exp10: String // signed base-10 integer string so arbitrarily huge exponents never overflow
)

/**
 * Workaround for a Kotlin/Wasm 2.1.0 `Double.toString()` stdlib bug where powers of ten (`±1e±k`,
 * 280 cases across `-323..308`, including both negative and positive exponents such as `±1e-320`,
 * `±1e-308`, `±1e-7`, `±1e31`, `±1e52`) emit a corrupted lead character (`'0'`, `'/'`, `'.'`,
 * `'\''`, `'\u001B'`) immediately before `'e'` instead of `'1'` (producing `"0e-308"`, `".e-7"`,
 * `"/e-320"`, `"0e+52"`, `"\u001Be+31"`).
 *
 * Because valid finite `Double.toString()` output never uses scientific notation with a leading
 * `'0'` or non-digit (`0.0` formats as `"0.0"` or `"0"`), checking `ch !in '1'..'9'` before
 * `'e'`/`'E'` repairs all corrupted cases with zero allocation on valid literals. Safe to remove
 * once the minimum supported Kotlin toolchain includes the fixed Wasm `Double.toString()`.
 */
internal fun sanitizeFloatString(s: String): String {
    val len = s.length
    if (len < 2) return s
    val first = s[0]
    if (first in '1'..'9') return s
    if (first == '-') {
        if (len >= 3 && s[1] !in '1'..'9' && (s[2] == 'e' || s[2] == 'E')) {
            return "-1" + s.substring(2)
        }
    } else if (s[1] == 'e' || s[1] == 'E') {
        return "1" + s.substring(1)
    }
    return s
}

private const val CANON_DOUBLE_MAX_SAFE_INT = 9007199254740992.0 // 2^53

internal fun formatFiniteNumber(value: Number): String = when (value) {
    is Long -> value.toString()
    is Double -> {
        when {
            value == 0.0 && 1.0 / value < 0.0 -> "-0.0"
            // IEEE 754 binary64 precision fix: every finite Double in [-2^63, 2^63) with |d| > 2^53
            // is an exact integer (ULP >= 2), whereas Double.toString() emits a shorter rounded decimal
            // (e.g., "1.23456789012345011E18" for 1234567890123450112L, or "-9.223372036854776E18"
            // for Long.MIN_VALUE). Emitting value.toLong().toString() keeps Json.num(d) aligned with
            // Json.long(d), Json.equals(d, Json.num(d)), Json.key(d), and sumExact.
            value >= CANON_LONG_MIN_DBL && value < CANON_LONG_MAX_PLUS_ONE_DBL &&
                (value > CANON_DOUBLE_MAX_SAFE_INT || value < -CANON_DOUBLE_MAX_SAFE_INT) -> value.toLong().toString()
            else -> sanitizeFloatString(value.toString())
        }
    }
    else -> {
        val d = value.toDouble()
        if (d == 0.0 && 1.0 / d < 0.0) "-0.0" else sanitizeFloatString(value.toString())
    }
}

private enum class NonFiniteNumber { NAN, POS_INF, NEG_INF }

internal const val CANON_LONG_MIN_DBL = -4294967296.0 * 2147483648.0 // -2^63 (exact in IEEE 754)
internal const val CANON_LONG_MAX_PLUS_ONE_DBL = 4294967296.0 * 2147483648.0 // +2^63 (exact in IEEE 754)

/** Computes a HashMap/LinkedHashMap initial capacity that avoids rehashing at the default 0.75 load factor. */
internal fun mapCapacity(expectedSize: Int): Int = when {
    expectedSize < 3 -> 4
    expectedSize < 1_073_741_824 -> (expectedSize / 0.75f).toInt() + 1
    else -> Int.MAX_VALUE
}

/**
 * Converts a validated RFC 8259 JSON number literal to an exact [Long] without wrapping
 * or saturating, supporting integral decimals/exponents (e.g., `"5.00"`, `"1e2"`, `"-0"`).
 */
internal fun exactLongFromValidJsonNumber(raw: String): Long? {
    if (raw == "-0") return 0L
    var hasDecimalOrExp = false
    for (i in raw.indices) {
        val c = raw[i]
        if (c == '.' || c == 'e' || c == 'E') {
            hasDecimalOrExp = true
            break
        }
    }
    if (!hasDecimalOrExp) return raw.toLongOrNull()

    val sci = parseNormalizedSci(raw)
    if (sci.sigDigits == "0") return 0L
    val exp = sci.exp10.toIntOrNull() ?: return null
    if (exp < sci.sigDigits.length || exp > 19) return null
    val intStr = buildString(exp + 1) {
        if (sci.negative) append('-')
        append(sci.sigDigits)
        repeat(exp - sci.sigDigits.length) { append('0') }
    }
    return intStr.toLongOrNull()
}

/**
 * Converts a validated RFC 8259 JSON number literal to an exact [Int] without wrapping
 * or saturating, supporting integral decimals/exponents (e.g., `"5.00"`, `"1e2"`, `"-0"`).
 */
internal fun exactIntFromValidJsonNumber(raw: String): Int? {
    val v = exactLongFromValidJsonNumber(raw) ?: return null
    return if (v in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) v.toInt() else null
}

internal fun toCanonicalNumberOrNull(value: Any?): Any? = when (value) {
    is Long -> value
    is JsonNumber -> canonicalizeValidJsonNumber(value.raw)
    // Double/Float MUST precede Int/Short/Byte so Kotlin/JS routes all JS numbers through finite/NaN/Infinity checks.
    is Double -> canonicalizeFiniteOrNonFiniteDouble(value)
    is Float -> canonicalizeFiniteOrNonFiniteDouble(value.toDouble())
    is Int -> value.toLong()
    is Short -> value.toLong()
    is Byte -> value.toLong()
    is Number -> {
        val raw = value.toString()
        if (isValidJsonNumber(raw)) {
            canonicalizeValidJsonNumber(raw)
        } else {
            canonicalizeFiniteOrNonFiniteDouble(value.toDouble())
        }
    }
    else -> null
}

/**
 * Canonicalizes a validated RFC 8259 number literal into:
 * - [Long] for any exact integer in `Long.MIN_VALUE..Long.MAX_VALUE` (including `0`, `-0`, `1.00`, `1e2`),
 * - [Double] when the literal represents the exact decimal value of a finite non-Long [Double]
 *   (so `JsonNumber("19.950")` hashes and equals `Double(19.95)` without forcing `Double.toString()`
 *   on normal `Double` keys), or
 * - [NormalizedSci] for huge or high-precision literals beyond IEEE 754 `Double` exactness.
 */
internal fun canonicalizeValidJsonNumber(raw: String): Any {
    exactLongFromValidJsonNumber(raw)?.let { return it }
    val d = raw.toDoubleOrNull()
    if (d != null && d.isFinite() && d != 0.0) {
        val dStr = sanitizeFloatString(d.toString())
        if (isValidJsonNumber(dStr) && compareDecimalStrings(dStr, raw) == 0) {
            return d
        }
    }
    return parseNormalizedSci(raw)
}

private fun canonicalizeFiniteOrNonFiniteDouble(d: Double): Any = when {
    d.isFinite() -> {
        if (d == 0.0) {
            0L // Unifies +0.0 and -0.0 with 0L and JsonNumber("-0")
        } else if (d >= CANON_LONG_MIN_DBL && d < CANON_LONG_MAX_PLUS_ONE_DBL) {
            val l = d.toLong()
            if (l.toDouble() == d) l else d
        } else {
            d
        }
    }
    d.isNaN() -> NonFiniteNumber.NAN
    d > 0.0 -> NonFiniteNumber.POS_INF
    else -> NonFiniteNumber.NEG_INF
}

/**
 * Stack-safe canonical list wrapper with O(1) cached [hashCode] and iterative [equals].
 */
internal class CanonicalList(
    val items: MutableList<Any?>
) {
    internal var cachedHash: Int = 1

    fun finalizeHash() {
        var h = 1
        for (item in items) {
            h = 31 * h + (item?.hashCode() ?: 0)
        }
        cachedHash = h
    }

    override fun hashCode(): Int = cachedHash

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CanonicalList || cachedHash != other.cachedHash) return false
        return canonicalContainersEqual(this, other)
    }
}

/**
 * Stack-safe canonical map wrapper with O(1) cached [hashCode] and iterative [equals].
 */
internal class CanonicalMap(
    val entries: LinkedHashMap<Any?, Any?>
) {
    internal var cachedHash: Int = 0

    fun finalizeHash() {
        var h = 0
        for ((k, v) in entries) {
            h += (k?.hashCode() ?: 0) xor (v?.hashCode() ?: 0)
        }
        cachedHash = h
    }

    override fun hashCode(): Int = cachedHash

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CanonicalMap || cachedHash != other.cachedHash) return false
        return canonicalContainersEqual(this, other)
    }
}

private fun canonicalContainersEqual(rootA: Any, rootB: Any): Boolean {
    val stack = ArrayList<Pair<Any?, Any?>>()
    stack += rootA to rootB

    while (stack.isNotEmpty()) {
        val (a, b) = stack.removeAt(stack.lastIndex)
        if (a === b) continue
        if (a == null || b == null) return false

        when {
            a is CanonicalList && b is CanonicalList -> {
                if (a.cachedHash != b.cachedHash || a.items.size != b.items.size) return false
                for (i in a.items.indices) {
                    stack += a.items[i] to b.items[i]
                }
            }
            a is CanonicalMap && b is CanonicalMap -> {
                if (a.cachedHash != b.cachedHash || a.entries.size != b.entries.size) return false
                for ((k, av) in a.entries) {
                    if (!b.entries.containsKey(k)) return false
                    stack += av to b.entries[k]
                }
            }
            else -> if (a != b) return false
        }
    }
    return true
}

private sealed interface CanonFrame {
    val source: Any

    class RandomListFrame(
        override val source: Any,
        val target: CanonicalList,
        val items: List<*>,
        var index: Int = 0
    ) : CanonFrame

    class IterListFrame(
        override val source: Any,
        val target: CanonicalList,
        val iterator: Iterator<*>
    ) : CanonFrame

    class MapFrame(
        override val source: Any,
        val target: CanonicalMap,
        val iterator: Iterator<Map.Entry<*, *>>,
        var phase: Int = 0, // 0 = advance & process key, 1 = process value
        var pendingKey: Any? = null,
        var pendingValue: Any? = null
    ) : CanonFrame
}

/**
 * Iteratively converts [value] into a canonical hashable key where numerically equal values
 * (`1`, `1L`, `1.0`, `JsonNumber("1.00")`, `JsonNumber("1e0")`) share identical
 * `equals` and `hashCode`, while strings (`"1"`) remain distinct.
 *
 * Guards against circular references and excessive nesting depth without recursion.
 */
internal fun canonicalizeKey(value: Any?, maxDepth: Int = MAX_TRAVERSAL_DEPTH): Any? {
    if (value == null) return null
    if (value is JsonKey) return value.canonical
    toCanonicalNumberOrNull(value)?.let { return it }
    if (value !is List<*> && value !is Map<*, *>) return value

    val stack = ArrayList<CanonFrame>()

    fun checkEnter(container: Any) {
        if (stack.size >= maxDepth) {
            throw IllegalArgumentException(
                "Maximum key normalization nesting depth ($maxDepth) exceeded"
            )
        }
        var i = 0
        val depth = stack.size
        while (i < depth) {
            if (stack[i].source === container) {
                throw IllegalArgumentException("Circular reference detected during key normalization")
            }
            i++
        }
    }

    fun prepare(v: Any?): Any? {
        if (v == null) return null
        if (v is JsonKey) return v.canonical
        toCanonicalNumberOrNull(v)?.let { return it }
        return when (v) {
            is List<*> -> {
                checkEnter(v)
                if (v is RandomAccess) {
                    val target = CanonicalList(ArrayList(v.size))
                    if (v.isNotEmpty()) {
                        stack += CanonFrame.RandomListFrame(v, target, v)
                    } else {
                        target.finalizeHash()
                    }
                    target
                } else {
                    val iter = v.iterator()
                    val target = CanonicalList(ArrayList())
                    if (iter.hasNext()) {
                        stack += CanonFrame.IterListFrame(v, target, iter)
                    } else {
                        target.finalizeHash()
                    }
                    target
                }
            }
            is Map<*, *> -> {
                checkEnter(v)
                val target = CanonicalMap(LinkedHashMap(mapCapacity(v.size)))
                if (v.isNotEmpty()) {
                    stack += CanonFrame.MapFrame(v, target, v.entries.iterator())
                } else {
                    target.finalizeHash()
                }
                target
            }
            else -> v
        }
    }

    val rootResult = prepare(value)

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is CanonFrame.RandomListFrame -> {
                if (frame.index == frame.items.size) {
                    frame.target.finalizeHash()
                    stack.removeAt(stack.lastIndex)
                } else {
                    val elem = frame.items[frame.index++]
                    frame.target.items += prepare(elem)
                }
            }
            is CanonFrame.IterListFrame -> {
                if (!frame.iterator.hasNext()) {
                    frame.target.finalizeHash()
                    stack.removeAt(stack.lastIndex)
                } else {
                    val elem = frame.iterator.next()
                    frame.target.items += prepare(elem)
                }
            }
            is CanonFrame.MapFrame -> {
                if (frame.phase == 0) {
                    if (!frame.iterator.hasNext()) {
                        frame.target.finalizeHash()
                        stack.removeAt(stack.lastIndex)
                    } else {
                        val entry = frame.iterator.next()
                        frame.pendingValue = entry.value
                        frame.phase = 1
                        frame.pendingKey = prepare(entry.key)
                    }
                } else {
                    val k = frame.pendingKey
                    val v = frame.pendingValue
                    frame.pendingKey = null
                    frame.pendingValue = null
                    frame.phase = 0
                    frame.target.entries[k] = prepare(v)
                }
            }
        }
    }

    return rootResult
}

private sealed interface EqFrame {
    val left: Any
    val right: Any

    class MapFrame(
        override val left: Map<*, *>,
        override val right: Map<*, *>,
        val iterator: Iterator<Map.Entry<*, *>>,
        var matchedStringKeys: Int = 0,
        var canonRightNonString: HashMap<Any?, Any?>? = null,
        var seenLeftNonString: HashSet<Any?>? = null
    ) : EqFrame

    class RandomListFrame(
        override val left: List<*>,
        override val right: List<*>,
        var index: Int = 0
    ) : EqFrame

    class IterListFrame(
        override val left: List<*>,
        override val right: List<*>,
        val leftIter: Iterator<*>,
        val rightIter: Iterator<*>
    ) : EqFrame
}

private const val SHALLOW_EQ_DEPTH = 64

/**
 * Deep structural equality for JSON values that compares numbers by mathematical value
 * (`1 == 1L == 1.0 == JsonNumber("1.00")`) while keeping types like `1` vs `"1"` distinct.
 *
 * Uses a zero-allocation shallow recursive fast path (`depth < 64`) that falls back seamlessly
 * to an explicit heap stack at depth `>= 64`. Non-string map keys (if present in hand-built maps)
 * are matched by canonical key so `Json.equals(a, b)` stays aligned with `Json.key(a) == Json.key(b)`.
 */
internal fun jsonValuesEqual(
    left: Any?,
    right: Any?,
    maxDepth: Int = MAX_TRAVERSAL_DEPTH
): Boolean {
    if (left === right) return true
    if (left == null || right == null) return false
    if (left is String) return right is String && left == right
    if (left is Boolean) return right is Boolean && left == right
    // Zero-allocation same-type numeric checks (Double/Float MUST precede Int for Kotlin/JS).
    if (left is Double && right is Double) return left == right || (left.isNaN() && right.isNaN())
    if (left is Float && right is Float) return left == right || (left.isNaN() && right.isNaN())
    if (left is Int && right is Int) return left == right
    if (left is Long && right is Long) return left == right

    val lNum = toCanonicalNumberOrNull(left)
    val rNum = toCanonicalNumberOrNull(right)
    if (lNum != null || rNum != null) {
        return lNum != null && rNum != null && lNum == rNum
    }

    if (left is Map<*, *> && right is Map<*, *>) {
        if (left.size != right.size) return false
        if (left.isEmpty()) return true
        if (maxDepth <= 0) {
            throw IllegalArgumentException("Maximum equality nesting depth ($maxDepth) exceeded")
        }
        return jsonMapsEqualShallow(left, right, depth = 0, maxDepth, null, null, null, null, null, null)
    }

    if (left is List<*> && right is List<*>) {
        if (left is RandomAccess && right is RandomAccess) {
            if (left.size != right.size) return false
            if (left.isEmpty()) return true
        }
        if (maxDepth <= 0) {
            throw IllegalArgumentException("Maximum equality nesting depth ($maxDepth) exceeded")
        }
        return jsonListsEqualShallow(left, right, depth = 0, maxDepth, null, null, null, null, null, null)
    }

    return left == right
}

private fun jsonValuesEqualShallow(
    left: Any?,
    right: Any?,
    depth: Int,
    maxDepth: Int,
    ancL0: Any?,
    ancR0: Any?,
    ancL1: Any?,
    ancR1: Any?,
    leftAncestors: Array<Any?>?,
    rightAncestors: Array<Any?>?
): Boolean {
    if (left === right) return true
    if (left == null || right == null) return false
    if (left is String) return right is String && left == right
    if (left is Boolean) return right is Boolean && left == right
    if (left is Double && right is Double) return left == right || (left.isNaN() && right.isNaN())
    if (left is Float && right is Float) return left == right || (left.isNaN() && right.isNaN())
    if (left is Int && right is Int) return left == right
    if (left is Long && right is Long) return left == right

    val lNum = toCanonicalNumberOrNull(left)
    val rNum = toCanonicalNumberOrNull(right)
    if (lNum != null || rNum != null) {
        return lNum != null && rNum != null && lNum == rNum
    }

    if (left is Map<*, *> && right is Map<*, *>) {
        if (left.size != right.size) return false
        if (left.isEmpty()) return true
        checkEqEnterShallow(left, right, depth, maxDepth, ancL0, ancR0, ancL1, ancR1, leftAncestors, rightAncestors)
        if (depth >= SHALLOW_EQ_DEPTH) {
            return jsonValuesEqualIterative(left, right, maxDepth, leftAncestors!!, rightAncestors!!, baseDepth = depth)
        }
        return jsonMapsEqualShallow(left, right, depth, maxDepth, ancL0, ancR0, ancL1, ancR1, leftAncestors, rightAncestors)
    }

    if (left is List<*> && right is List<*>) {
        if (left is RandomAccess && right is RandomAccess) {
            if (left.size != right.size) return false
            if (left.isEmpty()) return true
        }
        checkEqEnterShallow(left, right, depth, maxDepth, ancL0, ancR0, ancL1, ancR1, leftAncestors, rightAncestors)
        if (depth >= SHALLOW_EQ_DEPTH) {
            return jsonValuesEqualIterative(left, right, maxDepth, leftAncestors!!, rightAncestors!!, baseDepth = depth)
        }
        return jsonListsEqualShallow(left, right, depth, maxDepth, ancL0, ancR0, ancL1, ancR1, leftAncestors, rightAncestors)
    }

    return left == right
}

private fun checkEqEnterShallow(
    left: Any,
    right: Any,
    depth: Int,
    maxDepth: Int,
    ancL0: Any?,
    ancR0: Any?,
    ancL1: Any?,
    ancR1: Any?,
    leftAncestors: Array<Any?>?,
    rightAncestors: Array<Any?>?
) {
    if (depth >= maxDepth) {
        throw IllegalArgumentException("Maximum equality nesting depth ($maxDepth) exceeded")
    }
    if (leftAncestors != null) {
        var i = 0
        while (i < depth) {
            if (leftAncestors[i] === left || rightAncestors!![i] === right) {
                throw IllegalArgumentException("Circular reference detected during value comparison")
            }
            i++
        }
    } else {
        if (depth >= 1 && (ancL0 === left || ancR0 === right)) {
            throw IllegalArgumentException("Circular reference detected during value comparison")
        }
        if (depth >= 2 && (ancL1 === left || ancR1 === right)) {
            throw IllegalArgumentException("Circular reference detected during value comparison")
        }
    }
}

private fun jsonMapsEqualShallow(
    left: Map<*, *>,
    right: Map<*, *>,
    depth: Int,
    maxDepth: Int,
    ancL0: Any?,
    ancR0: Any?,
    ancL1: Any?,
    ancR1: Any?,
    leftAncestors: Array<Any?>?,
    rightAncestors: Array<Any?>?
): Boolean {
    var lAnc = leftAncestors
    var rAnc = rightAncestors
    var nextL0 = ancL0
    var nextR0 = ancR0
    var nextL1 = ancL1
    var nextR1 = ancR1
    if (lAnc != null) {
        lAnc[depth] = left
        rAnc!![depth] = right
    } else if (depth == 0) {
        nextL0 = left
        nextR0 = right
    } else if (depth == 1) {
        nextL1 = left
        nextR1 = right
    } else {
        lAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = ancL0; it[1] = ancL1; it[2] = left }
        rAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = ancR0; it[1] = ancR1; it[2] = right }
    }

    val childDepth = depth + 1
    var matchedStringKeys = 0
    var canonRightNonString: HashMap<Any?, Any?>? = null
    var seenLeftNonString: HashSet<Any?>? = null

    try {
        for (entry in left.entries) {
            val k = entry.key
            val lv = entry.value
            val rv: Any?
            if (k is String) {
                val candidate = right[k]
                if (candidate == null && !right.containsKey(k)) return false
                matchedStringKeys++
                rv = candidate
            } else {
                val remDepth = (maxDepth - childDepth).coerceAtLeast(1)
                val canonRight = canonRightNonString ?: HashMap<Any?, Any?>().also { map ->
                    for (rEntry in right.entries) {
                        if (rEntry.key !is String) {
                            map[canonicalizeKey(rEntry.key, remDepth)] = rEntry.value
                        }
                    }
                    canonRightNonString = map
                }
                val seenLeft = seenLeftNonString ?: HashSet<Any?>().also { seenLeftNonString = it }
                val ck = canonicalizeKey(k, remDepth)
                if (!canonRight.containsKey(ck)) return false
                seenLeft.add(ck)
                rv = canonRight[ck]
            }
            if (childDepth == 2 && lAnc == null && ((lv is Map<*, *> && rv is Map<*, *>) || (lv is List<*> && rv is List<*>))) {
                lAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = nextL0; it[1] = nextL1 }
                rAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = nextR0; it[1] = nextR1 }
            }
            if (!jsonValuesEqualShallow(lv, rv, childDepth, maxDepth, nextL0, nextR0, nextL1, nextR1, lAnc, rAnc)) {
                return false
            }
        }
        val canonRight = canonRightNonString
        if (canonRight != null) {
            val matchedTotal = matchedStringKeys + seenLeftNonString!!.size
            if (seenLeftNonString!!.size != canonRight.size || matchedTotal != right.size) {
                return false
            }
        }
        return true
    } finally {
        if (lAnc != null) {
            lAnc[depth] = null
            rAnc!![depth] = null
        }
    }
}

private fun jsonListsEqualShallow(
    left: List<*>,
    right: List<*>,
    depth: Int,
    maxDepth: Int,
    ancL0: Any?,
    ancR0: Any?,
    ancL1: Any?,
    ancR1: Any?,
    leftAncestors: Array<Any?>?,
    rightAncestors: Array<Any?>?
): Boolean {
    var lAnc = leftAncestors
    var rAnc = rightAncestors
    var nextL0 = ancL0
    var nextR0 = ancR0
    var nextL1 = ancL1
    var nextR1 = ancR1
    if (lAnc != null) {
        lAnc[depth] = left
        rAnc!![depth] = right
    } else if (depth == 0) {
        nextL0 = left
        nextR0 = right
    } else if (depth == 1) {
        nextL1 = left
        nextR1 = right
    } else {
        lAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = ancL0; it[1] = ancL1; it[2] = left }
        rAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = ancR0; it[1] = ancR1; it[2] = right }
    }

    val childDepth = depth + 1
    try {
        if (left is RandomAccess && right is RandomAccess) {
            val size = left.size
            if (size != right.size) return false
            var i = 0
            while (i < size) {
                val lv = left[i]
                val rv = right[i]
                if (childDepth == 2 && lAnc == null && ((lv is Map<*, *> && rv is Map<*, *>) || (lv is List<*> && rv is List<*>))) {
                    lAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = nextL0; it[1] = nextL1 }
                    rAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = nextR0; it[1] = nextR1 }
                }
                if (!jsonValuesEqualShallow(
                        lv, rv, childDepth, maxDepth, nextL0, nextR0, nextL1, nextR1, lAnc, rAnc
                    )
                ) {
                    return false
                }
                i++
            }
            return true
        }
        val lIter = left.iterator()
        val rIter = right.iterator()
        while (lIter.hasNext() && rIter.hasNext()) {
            val lv = lIter.next()
            val rv = rIter.next()
            if (childDepth == 2 && lAnc == null && ((lv is Map<*, *> && rv is Map<*, *>) || (lv is List<*> && rv is List<*>))) {
                lAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = nextL0; it[1] = nextL1 }
                rAnc = arrayOfNulls<Any>(SHALLOW_EQ_DEPTH).also { it[0] = nextR0; it[1] = nextR1 }
            }
            if (!jsonValuesEqualShallow(
                    lv, rv, childDepth, maxDepth, nextL0, nextR0, nextL1, nextR1, lAnc, rAnc
                )
            ) {
                return false
            }
        }
        return !lIter.hasNext() && !rIter.hasNext()
    } finally {
        if (lAnc != null) {
            lAnc[depth] = null
            rAnc!![depth] = null
        }
    }
}

private fun jsonValuesEqualIterative(
    left: Any,
    right: Any,
    maxDepth: Int,
    leftAncestors: Array<Any?>,
    rightAncestors: Array<Any?>,
    baseDepth: Int
): Boolean {
    val stack = ArrayList<EqFrame>()

    fun compareOrPush(l: Any?, r: Any?): Int {
        if (l === r) return 1
        if (l == null || r == null) return 0
        if (l is String) return if (r is String && l == r) 1 else 0
        if (l is Boolean) return if (r is Boolean && l == r) 1 else 0
        if (l is Double && r is Double) return if (l == r || (l.isNaN() && r.isNaN())) 1 else 0
        if (l is Float && r is Float) return if (l == r || (l.isNaN() && r.isNaN())) 1 else 0
        if (l is Int && r is Int) return if (l == r) 1 else 0
        if (l is Long && r is Long) return if (l == r) 1 else 0

        val lNum = toCanonicalNumberOrNull(l)
        val rNum = toCanonicalNumberOrNull(r)
        if (lNum != null || rNum != null) {
            return if (lNum != null && rNum != null && lNum == rNum) 1 else 0
        }

        if (l is Map<*, *> && r is Map<*, *>) {
            if (l.size != r.size) return 0
            if (l.isEmpty()) return 1
            if (baseDepth + stack.size >= maxDepth) {
                throw IllegalArgumentException("Maximum equality nesting depth ($maxDepth) exceeded")
            }
            var i = 0
            while (i < baseDepth) {
                if (leftAncestors[i] === l || rightAncestors[i] === r) {
                    throw IllegalArgumentException("Circular reference detected during value comparison")
                }
                i++
            }
            i = 0
            val depth = stack.size
            while (i < depth) {
                val frame = stack[i]
                if (frame.left === l || frame.right === r) {
                    throw IllegalArgumentException("Circular reference detected during value comparison")
                }
                i++
            }
            stack += EqFrame.MapFrame(l, r, l.entries.iterator())
            return 2
        }

        if (l is List<*> && r is List<*>) {
            if (l is RandomAccess && r is RandomAccess) {
                if (l.size != r.size) return 0
                if (l.isEmpty()) return 1
                if (baseDepth + stack.size >= maxDepth) {
                    throw IllegalArgumentException("Maximum equality nesting depth ($maxDepth) exceeded")
                }
                var i = 0
                while (i < baseDepth) {
                    if (leftAncestors[i] === l || rightAncestors[i] === r) {
                        throw IllegalArgumentException("Circular reference detected during value comparison")
                    }
                    i++
                }
                i = 0
                val depth = stack.size
                while (i < depth) {
                    val frame = stack[i]
                    if (frame.left === l || frame.right === r) {
                        throw IllegalArgumentException("Circular reference detected during value comparison")
                    }
                    i++
                }
                stack += EqFrame.RandomListFrame(l, r)
                return 2
            }
            val lIter = l.iterator()
            val rIter = r.iterator()
            if (!lIter.hasNext() && !rIter.hasNext()) return 1
            if (lIter.hasNext() != rIter.hasNext()) return 0
            if (baseDepth + stack.size >= maxDepth) {
                throw IllegalArgumentException("Maximum equality nesting depth ($maxDepth) exceeded")
            }
            var i = 0
            while (i < baseDepth) {
                if (leftAncestors[i] === l || rightAncestors[i] === r) {
                    throw IllegalArgumentException("Circular reference detected during value comparison")
                }
                i++
            }
            i = 0
            val depth = stack.size
            while (i < depth) {
                val frame = stack[i]
                if (frame.left === l || frame.right === r) {
                    throw IllegalArgumentException("Circular reference detected during value comparison")
                }
                i++
            }
            stack += EqFrame.IterListFrame(l, r, lIter, rIter)
            return 2
        }

        return if (l == r) 1 else 0
    }

    val rootRes = compareOrPush(left, right)
    if (rootRes == 0) return false
    if (rootRes == 1) return true

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is EqFrame.MapFrame -> {
                val iter = frame.iterator
                val rightMap = frame.right
                var pushed = false
                while (iter.hasNext()) {
                    val entry = iter.next()
                    val k = entry.key
                    val lv = entry.value
                    val rv: Any?
                    if (k is String) {
                        val candidate = rightMap[k]
                        if (candidate == null && !rightMap.containsKey(k)) return false
                        frame.matchedStringKeys++
                        rv = candidate
                    } else {
                        val remDepth = (maxDepth - baseDepth - stack.size).coerceAtLeast(1)
                        val canonRight = frame.canonRightNonString ?: HashMap<Any?, Any?>().also { map ->
                            for (rEntry in rightMap.entries) {
                                if (rEntry.key !is String) {
                                    map[canonicalizeKey(rEntry.key, remDepth)] = rEntry.value
                                }
                            }
                            frame.canonRightNonString = map
                        }
                        val seenLeft = frame.seenLeftNonString ?: HashSet<Any?>().also {
                            frame.seenLeftNonString = it
                        }
                        val ck = canonicalizeKey(k, remDepth)
                        if (!canonRight.containsKey(ck)) return false
                        seenLeft.add(ck)
                        rv = canonRight[ck]
                    }
                    when (compareOrPush(lv, rv)) {
                        0 -> return false
                        2 -> {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) {
                    val canonRight = frame.canonRightNonString
                    if (canonRight != null) {
                        val matchedTotal = frame.matchedStringKeys + frame.seenLeftNonString!!.size
                        if (frame.seenLeftNonString!!.size != canonRight.size || matchedTotal != rightMap.size) {
                            return false
                        }
                    }
                    stack.removeAt(stack.lastIndex)
                }
            }
            is EqFrame.RandomListFrame -> {
                val lList = frame.left
                val rList = frame.right
                val size = lList.size
                var pushed = false
                while (frame.index < size) {
                    val i = frame.index++
                    when (compareOrPush(lList[i], rList[i])) {
                        0 -> return false
                        2 -> {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) stack.removeAt(stack.lastIndex)
            }
            is EqFrame.IterListFrame -> {
                val lIter = frame.leftIter
                val rIter = frame.rightIter
                var pushed = false
                while (lIter.hasNext() && rIter.hasNext()) {
                    when (compareOrPush(lIter.next(), rIter.next())) {
                        0 -> return false
                        2 -> {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) {
                    if (lIter.hasNext() || rIter.hasNext()) return false
                    stack.removeAt(stack.lastIndex)
                }
            }
        }
    }

    return true
}

// -----------------------------------------------------------------------------
// Exact Decimal Comparison & Arithmetic
// -----------------------------------------------------------------------------

/** Safety cap on expanded digit length for exact addition/subtraction to prevent OOM on huge exponents. */
private const val MAX_EXACT_DIGITS = 100_000

internal fun parseNormalizedSci(raw: String): NormalizedSci {
    var i = 0
    val negative = raw[i] == '-'
    if (negative) i++

    val eIdx = raw.indexOfAny(charArrayOf('e', 'E'), startIndex = i)
    val mantissa = if (eIdx == -1) raw.substring(i) else raw.substring(i, eIdx)
    val rawExp = if (eIdx == -1) "0" else raw.substring(eIdx + 1)

    val dotIdx = mantissa.indexOf('.')
    val intPart = if (dotIdx == -1) mantissa else mantissa.substring(0, dotIdx)
    val fracPart = if (dotIdx == -1) "" else mantissa.substring(dotIdx + 1)

    val combined = intPart + fracPart
    val strippedLeading = combined.trimStart('0')
    if (strippedLeading.isEmpty()) {
        return NormalizedSci(negative = false, sigDigits = "0", exp10 = "0")
    }

    val leadingZeros = combined.length - strippedLeading.length
    val sigDigits = strippedLeading.trimEnd('0')
    val shift = intPart.length - leadingZeros

    // Fast path for normal exponents; exact string-integer fallback for astronomical exponents
    val expLong = rawExp.toLongOrNull()
    val exp10 = if (expLong != null && expLong in -1_000_000_000_000_000L..1_000_000_000_000_000L) {
        (expLong + shift).toString()
    } else {
        addSignedIntStrings(rawExp, shift.toString())
    }

    return NormalizedSci(negative, sigDigits, exp10)
}

private const val EXP_OVERFLOW_SENTINEL = Long.MIN_VALUE

/**
 * Zero-allocation parser for an RFC 8259 exponent tail (`[+-]?[0-9]+`) with magnitude <= 10^15.
 * Returns [EXP_OVERFLOW_SENTINEL] if the exponent exceeds 15 significant digits.
 */
private fun parseNormalExpOrSentinel(s: String, start: Int): Long {
    var i = start
    val n = s.length
    var neg = false
    if (s[i] == '-') {
        neg = true
        i++
    } else if (s[i] == '+') {
        i++
    }
    while (i < n && s[i] == '0') i++
    if (i == n) return 0L
    if (n - i > 15) return EXP_OVERFLOW_SENTINEL
    var acc = 0L
    while (i < n) {
        acc = acc * 10L + (s[i++].code - '0'.code)
    }
    return if (neg) -acc else acc
}

/**
 * Zero-allocation exact decimal comparison for validated RFC 8259 number strings.
 * Falls back to arbitrary-precision exponent string arithmetic only when `|exp| > 10^15`.
 */
private fun compareDecimalStrings(aRaw: String, bRaw: String): Int {
    if (aRaw === bRaw) return 0

    // Single-pass scan of aRaw
    val aLen = aRaw.length
    val aNeg = aRaw[0] == '-'
    var aDot = -1
    var aExpIdx = -1
    var aFirst = -1
    var aLast = -1
    var idx = if (aNeg) 1 else 0
    while (idx < aLen) {
        val c = aRaw[idx]
        when {
            c == '.' -> aDot = idx
            c == 'e' || c == 'E' -> {
                aExpIdx = idx
                break
            }
            c in '1'..'9' -> {
                if (aFirst == -1) aFirst = idx
                aLast = idx
            }
        }
        idx++
    }

    // Single-pass scan of bRaw
    val bLen = bRaw.length
    val bNeg = bRaw[0] == '-'
    var bDot = -1
    var bExpIdx = -1
    var bFirst = -1
    var bLast = -1
    idx = if (bNeg) 1 else 0
    while (idx < bLen) {
        val c = bRaw[idx]
        when {
            c == '.' -> bDot = idx
            c == 'e' || c == 'E' -> {
                bExpIdx = idx
                break
            }
            c in '1'..'9' -> {
                if (bFirst == -1) bFirst = idx
                bLast = idx
            }
        }
        idx++
    }

    if (aFirst == -1 && bFirst == -1) return 0
    if (aFirst == -1) return if (bNeg) 1 else -1
    if (bFirst == -1) return if (aNeg) -1 else 1
    if (aNeg != bNeg) return if (aNeg) -1 else 1

    val aIntEnd = if (aDot != -1) aDot else if (aExpIdx != -1) aExpIdx else aLen
    val aShift = if (aFirst < aIntEnd) aIntEnd - aFirst else -(aFirst - aDot - 1)
    val bIntEnd = if (bDot != -1) bDot else if (bExpIdx != -1) bExpIdx else bLen
    val bShift = if (bFirst < bIntEnd) bIntEnd - bFirst else -(bFirst - bDot - 1)

    val aRawExp = if (aExpIdx == -1) 0L else parseNormalExpOrSentinel(aRaw, aExpIdx + 1)
    val bRawExp = if (bExpIdx == -1) 0L else parseNormalExpOrSentinel(bRaw, bExpIdx + 1)

    val expCmp = if (aRawExp != EXP_OVERFLOW_SENTINEL && bRawExp != EXP_OVERFLOW_SENTINEL) {
        (aRawExp + aShift).compareTo(bRawExp + bShift)
    } else {
        val aExpStr = addSignedIntStrings(
            if (aExpIdx == -1) "0" else aRaw.substring(aExpIdx + 1),
            aShift.toString()
        )
        val bExpStr = addSignedIntStrings(
            if (bExpIdx == -1) "0" else bRaw.substring(bExpIdx + 1),
            bShift.toString()
        )
        compareSignedIntStrings(aExpStr, bExpStr)
    }

    if (expCmp != 0) return if (aNeg) -expCmp else expCmp

    var ai = aFirst
    var bi = bFirst
    while (ai <= aLast && bi <= bLast) {
        val ca = aRaw[ai]
        if (ca == '.') {
            ai++
            continue
        }
        val cb = bRaw[bi]
        if (cb == '.') {
            bi++
            continue
        }
        if (ca != cb) {
            val magCmp = if (ca < cb) -1 else 1
            return if (aNeg) -magCmp else magCmp
        }
        ai++
        bi++
    }

    val magCmp = when {
        ai <= aLast -> 1
        bi <= bLast -> -1
        else -> 0
    }
    return if (aNeg) -magCmp else magCmp
}

private fun negateDecimalString(raw: String): String {
    val sci = parseNormalizedSci(raw)
    if (sci.sigDigits == "0") return "0"
    return if (raw.startsWith('-')) raw.substring(1) else "-$raw"
}

private data class AlignedDecimal(
    val negative: Boolean,
    val intPart: String,
    val fracPart: String
)

private fun parseAlignedDecimal(raw: String): AlignedDecimal {
    var i = 0
    val negative = raw[i] == '-'
    if (negative) i++

    val eIdx = raw.indexOfAny(charArrayOf('e', 'E'), startIndex = i)
    val mantissa = if (eIdx == -1) raw.substring(i) else raw.substring(i, eIdx)
    val expLong = if (eIdx == -1) {
        0L
    } else {
        raw.substring(eIdx + 1).toLongOrNull()
            ?: throw IllegalArgumentException("Exponent out of exact arithmetic range: '$raw'")
    }

    val dotIdx = mantissa.indexOf('.')
    val intPart = if (dotIdx == -1) mantissa else mantissa.substring(0, dotIdx)
    val fracPart = if (dotIdx == -1) "" else mantissa.substring(dotIdx + 1)

    val combined = (intPart + fracPart).trimStart('0')
    if (combined.isEmpty()) {
        return AlignedDecimal(negative = false, intPart = "0", fracPart = "")
    }

    val scaleLong = fracPart.length.toLong() - expLong
    val expandedLen = if (scaleLong < 0L) {
        combined.length.toLong() + (-scaleLong)
    } else {
        maxOf(combined.length.toLong(), scaleLong + 1L)
    }
    require(expandedLen <= MAX_EXACT_DIGITS) {
        "Number '$raw' exceeds exact arithmetic digit limit ($MAX_EXACT_DIGITS)"
    }

    val scale = scaleLong.toInt()
    val expandedDigits = if (scale < 0) combined + "0".repeat(-scale) else combined
    val normScale = scale.coerceAtLeast(0)
    val padded = expandedDigits.padStart(normScale + 1, '0')
    val splitAt = padded.length - normScale

    return AlignedDecimal(
        negative = negative,
        intPart = padded.substring(0, splitAt).trimStart('0').ifEmpty { "0" },
        fracPart = padded.substring(splitAt)
    )
}

private fun addDecimalStrings(aRaw: String, bRaw: String): String {
    val a = parseAlignedDecimal(aRaw)
    val b = parseAlignedDecimal(bRaw)

    val aZero = a.intPart == "0" && a.fracPart.all { it == '0' }
    val bZero = b.intPart == "0" && b.fracPart.all { it == '0' }
    if (aZero && bZero) return "0"
    if (aZero) return formatAligned(b.negative, b.intPart + b.fracPart, b.fracPart.length)
    if (bZero) return formatAligned(a.negative, a.intPart + a.fracPart, a.fracPart.length)

    val maxFrac = maxOf(a.fracPart.length, b.fracPart.length)
    val maxInt = maxOf(a.intPart.length, b.intPart.length)
    require(maxInt + maxFrac <= MAX_EXACT_DIGITS) {
        "Sum of '$aRaw' and '$bRaw' exceeds exact arithmetic digit limit ($MAX_EXACT_DIGITS)"
    }

    val aFull = a.intPart.padStart(maxInt, '0') + a.fracPart.padEnd(maxFrac, '0')
    val bFull = b.intPart.padStart(maxInt, '0') + b.fracPart.padEnd(maxFrac, '0')

    return if (a.negative == b.negative) {
        formatAligned(a.negative, addUnsignedDigits(aFull, bFull), maxFrac)
    } else {
        val cmp = aFull.compareTo(bFull)
        when {
            cmp == 0 -> "0"
            cmp > 0 -> formatAligned(a.negative, subUnsignedDigits(aFull, bFull), maxFrac)
            else -> formatAligned(b.negative, subUnsignedDigits(bFull, aFull), maxFrac)
        }
    }
}

private fun addUnsignedDigits(a: String, b: String): String {
    val len = a.length
    val out = CharArray(len + 1)
    var carry = 0
    for (i in len - 1 downTo 0) {
        val sum = (a[i].code - '0'.code) + (b[i].code - '0'.code) + carry
        if (sum >= 10) {
            out[i + 1] = Char('0'.code + sum - 10)
            carry = 1
        } else {
            out[i + 1] = Char('0'.code + sum)
            carry = 0
        }
    }
    return if (carry > 0) {
        out[0] = '1'
        out.concatToString()
    } else {
        out.concatToString(startIndex = 1, endIndex = len + 1)
    }
}

private fun subUnsignedDigits(larger: String, smaller: String): String {
    val len = larger.length
    val out = CharArray(len)
    var borrow = 0
    for (i in len - 1 downTo 0) {
        var diff = (larger[i].code - '0'.code) - (smaller[i].code - '0'.code) - borrow
        if (diff < 0) {
            diff += 10
            borrow = 1
        } else {
            borrow = 0
        }
        out[i] = Char('0'.code + diff)
    }
    return out.concatToString()
}

private fun formatAligned(negative: Boolean, rawDigits: String, scale: Int): String {
    val padded = rawDigits.padStart(scale + 1, '0')
    val splitAt = padded.length - scale
    val intPart = padded.substring(0, splitAt).trimStart('0').ifEmpty { "0" }
    val fracPart = padded.substring(splitAt)

    val isZero = intPart == "0" && fracPart.all { it == '0' }
    val sign = if (negative && !isZero) "-" else ""
    return if (scale == 0) "$sign$intPart" else "$sign$intPart.$fracPart"
}

private fun compareSignedIntStrings(aRaw: String, bRaw: String): Int {
    val aNeg = aRaw.startsWith('-')
    val bNeg = bRaw.startsWith('-')
    val aDig = aRaw.trimStart('-', '+').trimStart('0').ifEmpty { "0" }
    val bDig = bRaw.trimStart('-', '+').trimStart('0').ifEmpty { "0" }
    val aIsNeg = aNeg && aDig != "0"
    val bIsNeg = bNeg && bDig != "0"

    if (aIsNeg != bIsNeg) return if (aIsNeg) -1 else 1
    val magCmp = when {
        aDig.length != bDig.length -> aDig.length.compareTo(bDig.length)
        else -> aDig.compareTo(bDig)
    }
    return if (aIsNeg) -magCmp else magCmp
}

private fun addSignedIntStrings(aRaw: String, bRaw: String): String {
    val aNeg = aRaw.startsWith('-')
    val bNeg = bRaw.startsWith('-')
    val aDig = aRaw.trimStart('-', '+').trimStart('0').ifEmpty { "0" }
    val bDig = bRaw.trimStart('-', '+').trimStart('0').ifEmpty { "0" }
    val aIsNeg = aNeg && aDig != "0"
    val bIsNeg = bNeg && bDig != "0"

    val maxLen = maxOf(aDig.length, bDig.length)
    val aPad = aDig.padStart(maxLen, '0')
    val bPad = bDig.padStart(maxLen, '0')

    return if (aIsNeg == bIsNeg) {
        formatAligned(aIsNeg, addUnsignedDigits(aPad, bPad), scale = 0)
    } else {
        val cmp = aPad.compareTo(bPad)
        when {
            cmp == 0 -> "0"
            cmp > 0 -> formatAligned(aIsNeg, subUnsignedDigits(aPad, bPad), scale = 0)
            else -> formatAligned(bIsNeg, subUnsignedDigits(bPad, aPad), scale = 0)
        }
    }
}

// -----------------------------------------------------------------------------
// Mutable Exact Decimal Accumulator (Zero-Alloc Scaled-Long Fast Path + Spill)
// -----------------------------------------------------------------------------

private val POW10_LONG = longArrayOf(
    1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L,
    10_000_000L, 100_000_000L, 1_000_000_000L, 10_000_000_000L,
    100_000_000_000L, 1_000_000_000_000L, 10_000_000_000_000L,
    100_000_000_000_000L, 1_000_000_000_000_000L, 10_000_000_000_000_000L,
    100_000_000_000_000_000L, 1_000_000_000_000_000_000L
)

private const val ACC_LONG_MULT_MIN = Long.MIN_VALUE / 10L

/**
 * Mutable exact decimal accumulator eliminating per-row [JsonNumber] allocations and
 * re-validations during `sum`, `sumExact`, and `sumExactOf`.
 *
 * Keeps ordinary integer and decimal sums in a single scaled `Long` `(unscaled * 10^-scale)`
 * with exact scale preservation, spilling seamlessly to arbitrary-precision decimal strings
 * only on 64-bit overflow, scale > 18, or extreme exponents.
 */
private class ExactDecimalAccumulator {
    private var unscaled: Long = 0L
    private var scale: Int = 0
    private var bigRaw: String? = null

    fun addAny(value: Any?) {
        when (value) {
            null -> return
            is JsonNumber -> addValidRaw(value.raw)
            is Long -> addLong(value)
            // Double/Float MUST precede Int/Short/Byte for Kotlin/JS finite checks.
            is Double -> if (value.isFinite()) addValidRaw(formatFiniteNumber(value))
            is Float -> if (value.isFinite()) addValidRaw(formatFiniteNumber(value))
            is Int -> addLong(value.toLong())
            is Short -> addLong(value.toLong())
            is Byte -> addLong(value.toLong())
            is Number -> {
                val raw = value.toString()
                if (isValidJsonNumber(raw)) {
                    addValidRaw(raw)
                } else {
                    val d = value.toDouble()
                    if (d.isFinite()) addValidRaw(formatFiniteNumber(d))
                }
            }
        }
    }

    fun addLong(v: Long) {
        if (v == 0L) return
        val big = bigRaw
        if (big != null) {
            bigRaw = addDecimalStrings(big, v.toString())
            return
        }
        if (!tryAddScaled(v, 0)) {
            spill(v.toString())
        }
    }

    fun addValidRaw(raw: String) {
        val big = bigRaw
        if (big != null) {
            bigRaw = addDecimalStrings(big, raw)
            return
        }
        if (!tryParseAndAddFast(raw)) {
            spill(raw)
        }
    }

    fun toJsonNumber(): JsonNumber {
        val big = bigRaw
        if (big != null) return JsonNumber(big)
        if (unscaled == 0L) return JsonNumber.ZERO
        return JsonNumber(formatScaledLong(unscaled, scale))
    }

    private fun spill(raw: String) {
        val cur = bigRaw ?: formatScaledLong(unscaled, scale)
        bigRaw = addDecimalStrings(cur, raw)
    }

    private fun tryParseAndAddFast(raw: String): Boolean {
        val n = raw.length
        var i = 0
        val neg = raw[0] == '-'
        if (neg) i = 1

        var acc = 0L // accumulate negatively to represent Long.MIN_VALUE cleanly
        var overflow = false
        var fracLen = 0
        var hasDot = false
        var eIdx = -1

        while (i < n) {
            val c = raw[i]
            if (c == '.') {
                hasDot = true
                i++
                continue
            }
            if (c == 'e' || c == 'E') {
                eIdx = i
                break
            }
            val d = (c.code - '0'.code).toLong()
            if (hasDot) fracLen++
            if (!overflow) {
                if (acc < ACC_LONG_MULT_MIN || acc * 10L < Long.MIN_VALUE + d) {
                    overflow = true
                } else {
                    acc = acc * 10L - d
                }
            }
            i++
        }

        var expVal = 0
        if (eIdx != -1) {
            var j = eIdx + 1
            var expNeg = false
            if (raw[j] == '-') {
                expNeg = true
                j++
            } else if (raw[j] == '+') {
                j++
            }
            while (j < n && raw[j] == '0') j++
            if (n - j > 9) return false
            var ev = 0
            while (j < n) {
                ev = ev * 10 + (raw[j++].code - '0'.code)
            }
            expVal = if (expNeg) -ev else ev
        }

        if (!overflow && acc == 0L) return true
        if (overflow) return false
        if (!neg && acc == Long.MIN_VALUE) return false

        val m = if (neg) acc else -acc
        val netScale = fracLen - expVal
        if (netScale < 0) {
            val scaled = mulPow10Checked(m, -netScale)
            if (scaled == Long.MIN_VALUE) return false
            return tryAddScaled(scaled, 0)
        }
        if (netScale > 18) return false
        return tryAddScaled(m, netScale)
    }

    private fun tryAddScaled(m: Long, s: Int): Boolean {
        if (m == 0L) return true
        val cur = unscaled
        if (cur == 0L) {
            unscaled = m
            scale = s
            return true
        }
        val curScale = scale
        return when {
            s == curScale -> {
                val sum = cur + m
                if (((cur xor sum) and (m xor sum)) < 0L) {
                    false
                } else {
                    unscaled = sum
                    if (sum == 0L) scale = 0
                    true
                }
            }
            s < curScale -> {
                val aligned = mulPow10Checked(m, curScale - s)
                if (aligned == Long.MIN_VALUE) return false
                val sum = cur + aligned
                if (((cur xor sum) and (aligned xor sum)) < 0L) {
                    false
                } else {
                    unscaled = sum
                    if (sum == 0L) scale = 0
                    true
                }
            }
            else -> {
                val alignedCur = mulPow10Checked(cur, s - curScale)
                if (alignedCur == Long.MIN_VALUE) return false
                val sum = alignedCur + m
                if (((alignedCur xor sum) and (m xor sum)) < 0L) {
                    false
                } else {
                    unscaled = sum
                    scale = if (sum == 0L) 0 else s
                    true
                }
            }
        }
    }

    private fun mulPow10Checked(v: Long, k: Int): Long {
        if (k < 0 || k > 18) return Long.MIN_VALUE
        if (v == 0L) return 0L
        val p = POW10_LONG[k]
        val maxAbs = Long.MAX_VALUE / p
        if (v > maxAbs || v < -maxAbs) return Long.MIN_VALUE
        return v * p
    }

    private fun formatScaledLong(value: Long, sc: Int): String {
        if (value == 0L) return "0"
        if (sc == 0) return value.toString()
        val neg = value < 0L
        val digits = if (neg) {
            if (value == Long.MIN_VALUE) "9223372036854775808" else (-value).toString()
        } else {
            value.toString()
        }
        val dLen = digits.length
        val sb = StringBuilder(maxOf(dLen, sc + 1) + 2)
        if (neg) sb.append('-')
        if (dLen <= sc) {
            sb.append("0.")
            repeat(sc - dLen) { sb.append('0') }
            sb.append(digits)
        } else {
            val split = dLen - sc
            sb.append(digits, 0, split)
            sb.append('.')
            sb.append(digits, split, dLen)
        }
        return sb.toString()
    }
}

// -----------------------------------------------------------------------------
// Exact Decimal Summation Helpers (Strictly on JsonNumber & JMap collections)
// -----------------------------------------------------------------------------

/**
 * Losslessly sums all [JsonNumber] elements in this collection without floating-point drift.
 *
 * Results preserve decimal scale (e.g., `"20.00"`); compare by value with
 * [JsonNumber.numericallyEquals] or [Json.equals].
 *
 * @throws IllegalArgumentException if any element's expanded digits exceed the 100,000-digit safety limit.
 */
fun Iterable<JsonNumber>.sum(): JsonNumber {
    val acc = ExactDecimalAccumulator()
    for (n in this) acc.addValidRaw(n.raw)
    return acc.toJsonNumber()
}

/**
 * Losslessly sums all [JsonNumber] elements in this sequence without floating-point drift.
 *
 * Results preserve decimal scale (e.g., `"20.00"`); compare by value with
 * [JsonNumber.numericallyEquals] or [Json.equals].
 *
 * @throws IllegalArgumentException if any element's expanded digits exceed the 100,000-digit safety limit.
 */
fun Sequence<JsonNumber>.sum(): JsonNumber {
    val acc = ExactDecimalAccumulator()
    for (n in this) acc.addValidRaw(n.raw)
    return acc.toJsonNumber()
}

/**
 * Losslessly sums finite numeric values at [path] across all JSON objects in this collection
 * (missing, `null`, and non-finite entries are skipped).
 *
 * Results preserve decimal scale (e.g., `"20.00"`); compare totals by value with
 * [JsonNumber.numericallyEquals] or [Json.equals].
 *
 * @throws IllegalArgumentException if any single value's expanded digits exceed the 100,000-digit safety limit
 * (aborting the sum).
 */
fun Iterable<JMap>.sumExact(path: String): JsonNumber {
    if (isSimpleKey(path)) {
        val acc = ExactDecimalAccumulator()
        for (row in this) acc.addAny(row[path])
        return acc.toJsonNumber()
    }
    val steps = parseReadPath(path) ?: return JsonNumber.ZERO
    val acc = ExactDecimalAccumulator()
    for (row in this) acc.addAny(evalSteps(row, steps))
    return acc.toJsonNumber()
}

/**
 * Losslessly sums finite numeric values at [path] across all JSON objects in this sequence
 * (missing, `null`, and non-finite entries are skipped).
 *
 * Results preserve decimal scale (e.g., `"20.00"`); compare totals by value with
 * [JsonNumber.numericallyEquals] or [Json.equals].
 *
 * @throws IllegalArgumentException if any single value's expanded digits exceed the 100,000-digit safety limit
 * (aborting the sum).
 */
fun Sequence<JMap>.sumExact(path: String): JsonNumber {
    if (isSimpleKey(path)) {
        val acc = ExactDecimalAccumulator()
        for (row in this) acc.addAny(row[path])
        return acc.toJsonNumber()
    }
    val steps = parseReadPath(path) ?: return JsonNumber.ZERO
    val acc = ExactDecimalAccumulator()
    for (row in this) acc.addAny(evalSteps(row, steps))
    return acc.toJsonNumber()
}

/**
 * Losslessly sums finite numeric values at the pre-compiled [path] across all JSON objects in
 * this collection without re-lexing the path string (missing, `null`, and non-finite entries are skipped).
 *
 * Results preserve decimal scale (e.g., `"20.00"`); compare totals by value with
 * [JsonNumber.numericallyEquals] or [Json.equals].
 *
 * @throws IllegalArgumentException if any single value's expanded digits exceed the 100,000-digit safety limit
 * (aborting the sum).
 */
fun Iterable<JMap>.sumExact(path: JsonPath): JsonNumber {
    val acc = ExactDecimalAccumulator()
    val key = path.singleKey
    if (key != null) {
        for (row in this) acc.addAny(row[key])
    } else {
        for (row in this) acc.addAny(path.pick(row))
    }
    return acc.toJsonNumber()
}

/**
 * Losslessly sums finite numeric values at the pre-compiled [path] across all JSON objects in
 * this sequence without re-lexing the path string (missing, `null`, and non-finite entries are skipped).
 *
 * Results preserve decimal scale (e.g., `"20.00"`); compare totals by value with
 * [JsonNumber.numericallyEquals] or [Json.equals].
 *
 * @throws IllegalArgumentException if any single value's expanded digits exceed the 100,000-digit safety limit
 * (aborting the sum).
 */
fun Sequence<JMap>.sumExact(path: JsonPath): JsonNumber {
    val acc = ExactDecimalAccumulator()
    val key = path.singleKey
    if (key != null) {
        for (row in this) acc.addAny(row[key])
    } else {
        for (row in this) acc.addAny(path.pick(row))
    }
    return acc.toJsonNumber()
}

/**
 * Losslessly sums [JsonNumber] values extracted by [selector] across this collection (nulls count as `0`).
 *
 * Results preserve decimal scale (e.g., `"20.00"`); compare totals by value with
 * [JsonNumber.numericallyEquals] or [Json.equals].
 *
 * @throws IllegalArgumentException if any extracted value's expanded digits exceed the 100,000-digit safety limit.
 */
fun Iterable<JMap>.sumExactOf(selector: JsonScope.(JMap) -> JsonNumber?): JsonNumber {
    val acc = ExactDecimalAccumulator()
    for (row in this) {
        val n = JsonScope.Default.selector(row)
        if (n != null) acc.addValidRaw(n.raw)
    }
    return acc.toJsonNumber()
}

/**
 * Losslessly sums [JsonNumber] values extracted by [selector] across this sequence (nulls count as `0`).
 *
 * Results preserve decimal scale (e.g., `"20.00"`); compare totals by value with
 * [JsonNumber.numericallyEquals] or [Json.equals].
 *
 * @throws IllegalArgumentException if any extracted value's expanded digits exceed the 100,000-digit safety limit.
 */
fun Sequence<JMap>.sumExactOf(selector: JsonScope.(JMap) -> JsonNumber?): JsonNumber {
    val acc = ExactDecimalAccumulator()
    for (row in this) {
        val n = JsonScope.Default.selector(row)
        if (n != null) acc.addValidRaw(n.raw)
    }
    return acc.toJsonNumber()
}
