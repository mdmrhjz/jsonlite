package jsonlite

// -----------------------------------------------------------------------------
// Top-level lazy tree walking & recursive search strictly on JMap
// (Use withJson { } for root arrays or untyped Any?)
// -----------------------------------------------------------------------------

/**
 * Lazily walks every node in this JSON object tree in iterative pre-order DFS.
 *
 * Path strings are constructed lazily only when [JsonNode.path] is accessed, avoiding
 * string allocations for skipped nodes. Entries with `null` map keys are skipped.
 *
 * Iterates live over the underlying maps and lists without snapshotting; do not mutate the
 * document while consuming the sequence (materialize via `.toList()` first if you plan to mutate).
 *
 * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
 */
fun JMap.walk(): Sequence<JsonNode> = evalWalkSequence(this)

/**
 * Lazily yields all values associated with [key] anywhere in this JSON object in pre-order DFS,
 * stopping immediately when downstream stops pulling.
 *
 * Iterates live over the underlying containers without snapshotting; do not mutate the document
 * while consuming the sequence (use [findAll] or `.toList()` before mutating).
 *
 * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
 */
fun JMap.findAllSeq(key: String): Sequence<Any?> = evalFindAllSequence(this, key)

/**
 * Recursively collects all values associated with [key] anywhere in this JSON object
 * in pre-order depth-first order.
 *
 * @param key Exact object key name to search for.
 * @return All matched values (including explicit `null` values), or an empty list if none are found.
 * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
 */
fun JMap.findAll(key: String): List<Any?> = evalFindAllSequence(this, key).toList()

// -----------------------------------------------------------------------------
// Lightweight Node & Immutable Path Chain
// -----------------------------------------------------------------------------

internal class PathLink(
    val parent: PathLink?,
    val key: String?,
    val index: Int?
) {
    fun format(): String {
        var depth = 0
        var cur: PathLink? = this
        while (cur != null) {
            depth++
            cur = cur.parent
        }
        val chain = arrayOfNulls<PathLink>(depth)
        cur = this
        for (i in depth - 1 downTo 0) {
            chain[i] = cur
            cur = cur!!.parent
        }
        val sb = StringBuilder(depth * 12)
        for (i in 0 until depth) {
            val link = chain[i]!!
            if (link.key != null) {
                appendKeySegment(sb, link.key)
            } else {
                sb.append('[').append(link.index).append(']')
            }
        }
        return sb.toString()
    }
}

/**
 * Lightweight view of a node visited during a lazy [walk] traversal.
 *
 * @property key Object key if this node is a map entry, or `null` for list elements and the root.
 * @property index Zero-based array index if this node is a list element, or `null` otherwise.
 * @property depth Nesting depth of this node (`0` for the root).
 * @property value Actual value stored at this node (no copy is performed during walking).
 */
class JsonNode internal constructor(
    private val link: PathLink?,
    val key: String?,
    val index: Int?,
    val depth: Int,
    val value: Any?
) {
    private var cachedPath: String? = null

    /**
     * Formatted path to this node (e.g., `hosts."192.168.1.1".ports[0]`), computed lazily
     * on first access and safe to pass to `pick`, `putAt`, or `removeAt`.
     */
    val path: String
        get() = cachedPath ?: (link?.format() ?: "").also { cachedPath = it }

    override fun toString(): String = "JsonNode(path='$path', value=$value)"
}

// -----------------------------------------------------------------------------
// Iterative Lazy Traversal Engine
// -----------------------------------------------------------------------------

private sealed interface WalkFrame {
    val container: Any
    val link: PathLink?

    class MapFrame(
        override val container: Any,
        override val link: PathLink?,
        val iterator: Iterator<Map.Entry<*, *>>
    ) : WalkFrame

    class RandomListFrame(
        override val container: Any,
        override val link: PathLink?,
        val items: List<*>,
        var index: Int = 0
    ) : WalkFrame

    class IterListFrame(
        override val container: Any,
        override val link: PathLink?,
        val iterator: Iterator<*>,
        var index: Int = 0
    ) : WalkFrame
}

/**
 * Iterative lazy pre-order DFS over every node in [root] with cycle and depth guards.
 */
internal fun evalWalkSequence(root: Any?): Sequence<JsonNode> = sequence {
    if (root == null) return@sequence

    val stack = ArrayList<WalkFrame>()

    fun pushIfContainer(node: Any?, link: PathLink?) {
        when (node) {
            is Map<*, *> -> {
                if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum walk nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                var i = 0
                val depth = stack.size
                while (i < depth) {
                    if (stack[i].container === node) {
                        throw IllegalArgumentException("Circular reference detected during walk")
                    }
                    i++
                }
                val iter = node.entries.iterator()
                if (iter.hasNext()) {
                    stack += WalkFrame.MapFrame(node, link, iter)
                }
            }
            is List<*> -> {
                if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum walk nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                var i = 0
                val depth = stack.size
                while (i < depth) {
                    if (stack[i].container === node) {
                        throw IllegalArgumentException("Circular reference detected during walk")
                    }
                    i++
                }
                if (node is RandomAccess) {
                    if (node.isNotEmpty()) {
                        stack += WalkFrame.RandomListFrame(node, link, node)
                    }
                } else {
                    val iter = node.iterator()
                    if (iter.hasNext()) {
                        stack += WalkFrame.IterListFrame(node, link, iter)
                    }
                }
            }
        }
    }

    yield(JsonNode(link = null, key = null, index = null, depth = 0, value = root))
    pushIfContainer(root, link = null)

    while (stack.isNotEmpty()) {
        val depth = stack.size
        when (val frame = stack.last()) {
            is WalkFrame.MapFrame -> {
                if (!frame.iterator.hasNext()) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val entry = frame.iterator.next()
                    val rawKey = entry.key ?: continue
                    val k = if (rawKey is String) rawKey else rawKey.toString()
                    val childLink = PathLink(frame.link, key = k, index = null)
                    yield(JsonNode(childLink, key = k, index = null, depth = depth, value = entry.value))
                    pushIfContainer(entry.value, childLink)
                }
            }
            is WalkFrame.RandomListFrame -> {
                if (frame.index == frame.items.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val idx = frame.index++
                    val item = frame.items[idx]
                    val childLink = PathLink(frame.link, key = null, index = idx)
                    yield(JsonNode(childLink, key = null, index = idx, depth = depth, value = item))
                    pushIfContainer(item, childLink)
                }
            }
            is WalkFrame.IterListFrame -> {
                if (!frame.iterator.hasNext()) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val idx = frame.index++
                    val item = frame.iterator.next()
                    val childLink = PathLink(frame.link, key = null, index = idx)
                    yield(JsonNode(childLink, key = null, index = idx, depth = depth, value = item))
                    pushIfContainer(item, childLink)
                }
            }
        }
    }
}

private sealed interface FindFrame {
    val container: Any

    class MapFrame(
        override val container: Any,
        val iterator: Iterator<Map.Entry<*, *>>
    ) : FindFrame

    class RandomListFrame(
        override val container: Any,
        val items: List<*>,
        var index: Int = 0
    ) : FindFrame

    class IterListFrame(
        override val container: Any,
        val iterator: Iterator<*>
    ) : FindFrame
}

/**
 * Iterative lazy pre-order DFS yielding every value stored under [key] anywhere in [root].
 * Guards against circular references and excessive nesting depth without allocating paths or lists.
 */
internal fun evalFindAllSequence(root: Any?, key: String): Sequence<Any?> = sequence {
    if (root !is Map<*, *> && root !is List<*>) return@sequence

    val stack = ArrayList<FindFrame>()

    fun pushContainer(node: Any?) {
        when (node) {
            is Map<*, *> -> {
                if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum findAll nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                var i = 0
                val depth = stack.size
                while (i < depth) {
                    if (stack[i].container === node) {
                        throw IllegalArgumentException("Circular reference detected during findAll")
                    }
                    i++
                }
                val iter = node.entries.iterator()
                if (iter.hasNext()) {
                    stack += FindFrame.MapFrame(node, iter)
                }
            }
            is List<*> -> {
                if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum findAll nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                var i = 0
                val depth = stack.size
                while (i < depth) {
                    if (stack[i].container === node) {
                        throw IllegalArgumentException("Circular reference detected during findAll")
                    }
                    i++
                }
                if (node is RandomAccess) {
                    if (node.isNotEmpty()) {
                        stack += FindFrame.RandomListFrame(node, node)
                    }
                } else {
                    val iter = node.iterator()
                    if (iter.hasNext()) {
                        stack += FindFrame.IterListFrame(node, iter)
                    }
                }
            }
        }
    }

    pushContainer(root)

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is FindFrame.MapFrame -> {
                if (!frame.iterator.hasNext()) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val entry = frame.iterator.next()
                    if (entry.key == key) yield(entry.value)
                    pushContainer(entry.value)
                }
            }
            is FindFrame.RandomListFrame -> {
                if (frame.index == frame.items.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    pushContainer(frame.items[frame.index++])
                }
            }
            is FindFrame.IterListFrame -> {
                if (!frame.iterator.hasNext()) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    pushContainer(frame.iterator.next())
                }
            }
        }
    }
}
