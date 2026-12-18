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
fun JMap.findAll(key: String): List<Any?> = evalFindAllList(this, key)

// -----------------------------------------------------------------------------
// Lightweight Node & Immutable Path Chain
// -----------------------------------------------------------------------------

internal class PathLink(
    val parent: PathLink?,
    val key: String?,
    val index: Int = -1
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
    private val rawIndex: Int,
    val depth: Int,
    val value: Any?
) {
    private var cachedPath: String? = null

    /** Zero-based array index if this node is a list element, or `null` otherwise. */
    val index: Int?
        get() = if (rawIndex >= 0) rawIndex else null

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
internal fun evalWalkSequence(root: Any?): Sequence<JsonNode> =
    if (root == null) emptySequence() else Sequence { WalkIterator(root) }

private class WalkIterator(root: Any) : Iterator<JsonNode> {
    private var stack: ArrayList<WalkFrame>? = null
    private var nextNode: JsonNode? = JsonNode(link = null, key = null, rawIndex = -1, depth = 0, value = root)
    private var pendingPushNode: Any? = root
    private var pendingPushLink: PathLink? = null
    private var hasPendingPush = true
    private var done = false

    private fun pushIfContainer(node: Any?, link: PathLink?) {
        when (node) {
            is Map<*, *> -> {
                val s = stack
                val depth = s?.size ?: 0
                if (depth >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum walk nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                if (s != null) {
                    var i = 0
                    while (i < depth) {
                        if (s[i].container === node) {
                            throw IllegalArgumentException("Circular reference detected during walk")
                        }
                        i++
                    }
                }
                val iter = node.entries.iterator()
                if (iter.hasNext()) {
                    val target = s ?: ArrayList<WalkFrame>(8).also { stack = it }
                    target.add(WalkFrame.MapFrame(node, link, iter))
                }
            }
            is List<*> -> {
                val s = stack
                val depth = s?.size ?: 0
                if (depth >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum walk nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                if (s != null) {
                    var i = 0
                    while (i < depth) {
                        if (s[i].container === node) {
                            throw IllegalArgumentException("Circular reference detected during walk")
                        }
                        i++
                    }
                }
                if (node is RandomAccess) {
                    if (node.isNotEmpty()) {
                        val target = s ?: ArrayList<WalkFrame>(8).also { stack = it }
                        target.add(WalkFrame.RandomListFrame(node, link, node))
                    }
                } else {
                    val iter = node.iterator()
                    if (iter.hasNext()) {
                        val target = s ?: ArrayList<WalkFrame>(8).also { stack = it }
                        target.add(WalkFrame.IterListFrame(node, link, iter))
                    }
                }
            }
        }
    }

    private fun advance(): Boolean {
        if (done) return false
        if (hasPendingPush) {
            hasPendingPush = false
            val node = pendingPushNode
            val link = pendingPushLink
            pendingPushNode = null
            pendingPushLink = null
            pushIfContainer(node, link)
        }

        val s = stack
        if (s == null) {
            done = true
            return false
        }

        while (s.isNotEmpty()) {
            val depth = s.size
            when (val frame = s.last()) {
                is WalkFrame.MapFrame -> {
                    if (!frame.iterator.hasNext()) {
                        s.removeAt(s.lastIndex)
                    } else {
                        val entry = frame.iterator.next()
                        val rawKey = entry.key ?: continue
                        val k = if (rawKey is String) rawKey else rawKey.toString()
                        val v = entry.value
                        val childLink = PathLink(frame.link, key = k, index = -1)
                        nextNode = JsonNode(childLink, key = k, rawIndex = -1, depth = depth, value = v)
                        pendingPushNode = v
                        pendingPushLink = childLink
                        hasPendingPush = true
                        return true
                    }
                }
                is WalkFrame.RandomListFrame -> {
                    if (frame.index == frame.items.size) {
                        s.removeAt(s.lastIndex)
                    } else {
                        val idx = frame.index++
                        val item = frame.items[idx]
                        val childLink = PathLink(frame.link, key = null, index = idx)
                        nextNode = JsonNode(childLink, key = null, rawIndex = idx, depth = depth, value = item)
                        pendingPushNode = item
                        pendingPushLink = childLink
                        hasPendingPush = true
                        return true
                    }
                }
                is WalkFrame.IterListFrame -> {
                    if (!frame.iterator.hasNext()) {
                        s.removeAt(s.lastIndex)
                    } else {
                        val idx = frame.index++
                        val item = frame.iterator.next()
                        val childLink = PathLink(frame.link, key = null, index = idx)
                        nextNode = JsonNode(childLink, key = null, rawIndex = idx, depth = depth, value = item)
                        pendingPushNode = item
                        pendingPushLink = childLink
                        hasPendingPush = true
                        return true
                    }
                }
            }
        }

        done = true
        return false
    }

    override fun hasNext(): Boolean = nextNode != null || advance()

    override fun next(): JsonNode {
        val node = nextNode ?: if (advance()) nextNode!! else throw NoSuchElementException()
        nextNode = null
        return node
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

private fun pushFindContainer(stack: ArrayList<FindFrame>, node: Any?) {
    when (node) {
        is Map<*, *> -> {
            val depth = stack.size
            if (depth >= MAX_TRAVERSAL_DEPTH) {
                throw IllegalArgumentException(
                    "Maximum findAll nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                )
            }
            var i = 0
            while (i < depth) {
                if (stack[i].container === node) {
                    throw IllegalArgumentException("Circular reference detected during findAll")
                }
                i++
            }
            val iter = node.entries.iterator()
            if (iter.hasNext()) {
                stack.add(FindFrame.MapFrame(node, iter))
            }
        }
        is List<*> -> {
            val depth = stack.size
            if (depth >= MAX_TRAVERSAL_DEPTH) {
                throw IllegalArgumentException(
                    "Maximum findAll nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                )
            }
            var i = 0
            while (i < depth) {
                if (stack[i].container === node) {
                    throw IllegalArgumentException("Circular reference detected during findAll")
                }
                i++
            }
            if (node is RandomAccess) {
                if (node.isNotEmpty()) {
                    stack.add(FindFrame.RandomListFrame(node, node))
                }
            } else {
                val iter = node.iterator()
                if (iter.hasNext()) {
                    stack.add(FindFrame.IterListFrame(node, iter))
                }
            }
        }
    }
}

/**
 * Iterative lazy pre-order DFS yielding every value stored under [key] anywhere in [root].
 * Guards against circular references and excessive nesting depth without allocating paths or lists.
 */
internal fun evalFindAllSequence(root: Any?, key: String): Sequence<Any?> =
    if (root !is Map<*, *> && root !is List<*>) emptySequence() else Sequence { FindAllIterator(root, key) }

private class FindAllIterator(
    root: Any,
    private val key: String
) : Iterator<Any?> {
    private val stack = ArrayList<FindFrame>(8)
    private var pendingPush: Any? = root
    private var hasPendingPush = true
    private var hasBuffered = false
    private var bufferedValue: Any? = null
    private var done = false

    private fun advance(): Boolean {
        if (done) return false
        if (hasPendingPush) {
            hasPendingPush = false
            val node = pendingPush
            pendingPush = null
            pushFindContainer(stack, node)
        }

        while (stack.isNotEmpty()) {
            when (val frame = stack.last()) {
                is FindFrame.MapFrame -> {
                    if (!frame.iterator.hasNext()) {
                        stack.removeAt(stack.lastIndex)
                    } else {
                        val entry = frame.iterator.next()
                        val v = entry.value
                        if (entry.key == key) {
                            bufferedValue = v
                            hasBuffered = true
                            pendingPush = v
                            hasPendingPush = true
                            return true
                        }
                        pushFindContainer(stack, v)
                    }
                }
                is FindFrame.RandomListFrame -> {
                    if (frame.index == frame.items.size) {
                        stack.removeAt(stack.lastIndex)
                    } else {
                        pushFindContainer(stack, frame.items[frame.index++])
                    }
                }
                is FindFrame.IterListFrame -> {
                    if (!frame.iterator.hasNext()) {
                        stack.removeAt(stack.lastIndex)
                    } else {
                        pushFindContainer(stack, frame.iterator.next())
                    }
                }
            }
        }

        done = true
        return false
    }

    override fun hasNext(): Boolean = hasBuffered || advance()

    override fun next(): Any? {
        if (!hasBuffered && !advance()) throw NoSuchElementException()
        hasBuffered = false
        val value = bufferedValue
        bufferedValue = null
        return value
    }
}

/**
 * Direct iterative pre-order DFS collector returning all values stored under [key] anywhere in [root].
 */
internal fun evalFindAllList(root: Any?, key: String): List<Any?> {
    if (root !is Map<*, *> && root !is List<*>) return emptyList()

    val results = ArrayList<Any?>()
    val stack = ArrayList<FindFrame>(8)
    pushFindContainer(stack, root)

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is FindFrame.MapFrame -> {
                val iter = frame.iterator
                var pushed = false
                while (iter.hasNext()) {
                    val entry = iter.next()
                    val v = entry.value
                    if (entry.key == key) results.add(v)
                    if (v is Map<*, *> || v is List<*>) {
                        val prevSize = stack.size
                        pushFindContainer(stack, v)
                        if (stack.size > prevSize) {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) stack.removeAt(stack.lastIndex)
            }
            is FindFrame.RandomListFrame -> {
                val items = frame.items
                val size = items.size
                var pushed = false
                while (frame.index < size) {
                    val v = items[frame.index++]
                    if (v is Map<*, *> || v is List<*>) {
                        val prevSize = stack.size
                        pushFindContainer(stack, v)
                        if (stack.size > prevSize) {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) stack.removeAt(stack.lastIndex)
            }
            is FindFrame.IterListFrame -> {
                val iter = frame.iterator
                var pushed = false
                while (iter.hasNext()) {
                    val v = iter.next()
                    if (v is Map<*, *> || v is List<*>) {
                        val prevSize = stack.size
                        pushFindContainer(stack, v)
                        if (stack.size > prevSize) {
                            pushed = true
                            break
                        }
                    }
                }
                if (!pushed) stack.removeAt(stack.lastIndex)
            }
        }
    }

    return results
}
