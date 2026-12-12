package jsonlite

import kotlin.random.Random
import kotlin.test.fail

/**
 * Shared test configuration for all `commonTest` suites.
 *
 * Set [RUN_STACK_STRESS] to `false` on Kotlin/Native if testing unguarded recursion directly,
 * because a native stack overflow aborts the test process instead of failing a single test.
 */
internal object TestConfig {
    const val RUN_STACK_STRESS: Boolean = true
}

internal val EXACT_OPTIONS: JsonParseOptions = JsonParseOptions(numberMode = NumberMode.EXACT)

internal fun seededRng(salt: Int): Random = Random(0x5EED + salt)

/** The block must throw an [Exception]; an [Error] (`StackOverflowError`, OOM, ...) counts as a failure. */
internal fun expectException(what: String, block: () -> Unit): Exception {
    try {
        block()
    } catch (t: Throwable) {
        if (t is Exception) return t
        fail("$what: threw ${t::class.simpleName} (an Error) instead of an Exception")
    }
    fail("$what: expected an exception but none was thrown")
}

/** The block may succeed or throw an [Exception], but must never die with an [Error]. */
internal fun neverErrors(what: String, block: () -> Unit) {
    try {
        block()
    } catch (t: Throwable) {
        if (t !is Exception) fail("$what: threw ${t::class.simpleName} (an Error)")
    }
}

internal fun sgn(i: Int): Int = if (i < 0) -1 else if (i > 0) 1 else 0

@Suppress("UNCHECKED_CAST")
internal fun deepMap(depth: Int, leaf: Any?): JMMap {
    var d: Any? = leaf
    repeat(depth) { d = linkedMapOf<String, Any?>("a" to d) }
    return d as JMMap
}

internal fun deepList(depth: Int, leaf: Any?): Any? {
    var d: Any? = leaf
    repeat(depth) { d = arrayListOf<Any?>(d) }
    return d
}

/** Non-`RandomAccess` list wrapper to exercise sequential-list fast paths and streaming iterators. */
internal class SequentialOnlyList<E>(private val backing: List<E>) : AbstractList<E>() {
    override val size: Int get() = backing.size
    override fun get(index: Int): E = backing[index]
}

/** Non-`StringBuilder` [Appendable] sink to exercise chunked streaming output paths. */
internal class CountingAppendable : Appendable {
    val sb: StringBuilder = StringBuilder()

    override fun append(value: Char): Appendable {
        sb.append(value)
        return this
    }

    override fun append(value: CharSequence?): Appendable {
        sb.append(value)
        return this
    }

    override fun append(value: CharSequence?, startIndex: Int, endIndex: Int): Appendable {
        sb.append(value, startIndex, endIndex)
        return this
    }

    override fun toString(): String = sb.toString()
}

internal fun loneSurrogateSamples(): List<String> = listOf(
    charArrayOf('a', Char(0xD83D), 'b').concatToString(),
    charArrayOf('a', Char(0xDE00), 'b').concatToString(),
    charArrayOf(Char(0xD83D)).concatToString()
)

internal fun randomJsonString(r: Random): String {
    val alphabet = listOf(
        "a", "b", "Z", "0", " ", "\"", "\\", "/", "\n", "\r", "\t", "\u0001", "\u001f", "\u007f",
        "é", "漢", "\uD83D\uDE00", "\u2028", ".", "[", "]", "'", "*"
    )
    return buildString { repeat(r.nextInt(0, 8)) { append(alphabet[r.nextInt(alphabet.size)]) } }
}

internal fun randomJsonNumber(r: Random): Any {
    val decimals = listOf("0.5", "-1.25e10", "1E-7", "0.0", "3.14159265358979323846", "-0")
    return when (r.nextInt(7)) {
        0 -> r.nextInt(-5, 5)
        1 -> r.nextInt()
        2 -> r.nextLong()
        3 -> JsonNumber("123456789012345678901234567890")
        4 -> JsonNumber(decimals[r.nextInt(decimals.size)])
        5 -> r.nextDouble(-1e6, 1e6)
        else -> listOf(0.1, 1e21, 1e-7, Double.MAX_VALUE, Double.MIN_VALUE, -0.0)[r.nextInt(6)]
    }
}

internal fun randomJsonValue(r: Random, depth: Int): Any? {
    val pick = if (depth <= 0) r.nextInt(5) else r.nextInt(7)
    return when (pick) {
        0 -> null
        1 -> r.nextBoolean()
        2 -> randomJsonString(r)
        3, 4 -> randomJsonNumber(r)
        5 -> ArrayList<Any?>().also { l -> repeat(r.nextInt(0, 5)) { l += randomJsonValue(r, depth - 1) } }
        else -> LinkedHashMap<String, Any?>().also { m ->
            repeat(r.nextInt(0, 5)) { m[randomJsonString(r)] = randomJsonValue(r, depth - 1) }
        }
    }
}

internal fun mutateJsonText(s: String, r: Random): String {
    if (s.isEmpty()) return "x"
    val junk = "{}[],:\"\\ 0-.eE+tfnu/\u0000\u0001\n\t\u00e9"
    val i = r.nextInt(s.length)
    return when (r.nextInt(5)) {
        0 -> s.removeRange(i, i + 1)
        1 -> s.substring(0, i) + junk[r.nextInt(junk.length)] + s.substring(i)
        2 -> s.substring(0, i)
        3 -> s.substring(0, i) + junk[r.nextInt(junk.length)] + s.substring(i + 1)
        else -> s + junk[r.nextInt(junk.length)]
    }
}

internal fun companyFixture(): JMMap = Json.parseObject(
    """
    {
      "users": [
        {"id":1,"name":"Ada","dept":"eng","age":36,"salary":120000.50,"manager":null},
        {"id":2,"name":"Grace","dept":"eng","age":45,"salary":150000.25,"manager":1},
        {"id":3,"name":"Linus","dept":"ops","age":29,"salary":90000,"manager":1},
        {"id":4,"name":"Ken","dept":"ops","age":null,"salary":95000.10,"manager":3},
        {"id":5,"name":"Dennis","age":51,"salary":130000,"manager":2},
        {"id":6,"name":"Barbara","dept":"eng","age":36,"salary":110000.75}
      ],
      "orders": [
        {"id":100,"userId":1,"amount":10.10},
        {"id":101,"userId":1,"amount":20.20},
        {"id":102,"userId":2,"amount":0.30},
        {"id":103,"userId":9,"amount":5},
        {"id":104,"amount":7}
      ],
      "profiles": [
        {"userId":1,"bio":"first"},
        {"userId":3,"bio":"third"},
        {"userId":3,"bio":"third-b"}
      ]
    }
    """.trimIndent(),
    EXACT_OPTIONS
)
