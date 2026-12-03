package jsonlite

// -----------------------------------------------------------------------------
// Top-level lazy tree walking & recursive search on Map and List
// -----------------------------------------------------------------------------

/**
 * Lazily walks every node in this JSON object tree in iterative pre-order DFS.
 *
 * Path strings are constructed lazily only when [JsonNode.path] is accessed, avoiding
 * string allocations for skipped nodes.
 *
 * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
 */
fun Map<*, *>.walk(): Sequence<JsonNode> = evalWalkSequence(this)

/**
 * Lazily walks every node in this JSON array tree in iterative pre-order DFS.
 *
 * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
 */
fun List<*>.walk(): Sequence<JsonNode> = evalWalkSequence(this)

/**
 * Lazily yields all values associated with [key] anywhere in this map in pre-order DFS,
 * stopping immediately when downstream stops pulling.
 *
 * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
 */
fun Map<*, *>.findAllSeq(key: String): Sequence<Any?> = evalFindAllSequence(this, key)

/**
 * Lazily yields all values associated with [key] anywhere in this list in pre-order DFS.
 *
 * @throws IllegalArgumentException if a circular reference or [MAX_TRAVERSAL_DEPTH] is exceeded.
 */
fun List<*>.findAllSeq(key: String): Sequence<Any?> = evalFindAllSequence(this, key)

/**
 * Recursively collects all values associated with [key] anywhere in this map
 * in pre-order depth-first order.
 *
 * @param key Exact object key name to search for.
 * @return All matched values (including explicit `null` values), or an empty list if none are found.
 * @throws IllegalArgumentException if a circular reference or the maximum traversal depth is exceeded.
 */
fun Map<*, *>.findAll(key: String): List<Any?> = evalFindAllSequence(this, key).toList()

/**
 * Recursively collects all values associated with [key] anywhere in this list
 * in pre-order depth-first order.
 *
 * @param key Exact object key name to search for.
 * @return All matched values (including explicit `null` values), or an empty list if none are found.
 * @throws IllegalArgumentException if a circular reference or the maximum traversal depth is exceeded.
 */
fun List<*>.findAll(key: String): List<Any?> = evalFindAllSequence(this, key).toList()

// -----------------------------------------------------------------------------
// Lightweight Node & Immutable Path Chain
// -----------------------------------------------------------------------------

internal class PathLink(
    val parent: PathLink?,
    val key: String?,
    val index: Int?
) {
    fun format(): String {
        val chain = ArrayList<PathLink>()
        var cur: PathLink? = this
        while (cur != null) {
            chain += cur
            cur = cur.parent
        }
        var out = ""
        for (i in chain.lastIndex downTo 0) {
            val link = chain[i]
            out = if (link.key != null) {
                appendKeyPath(out, link.key)
            } else {
                "$out[${link.index}]"
            }
        }
        return out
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
// Unified Iterative Lazy Traversal Engine
// -----------------------------------------------------------------------------

private sealed interface WalkFrame {
    val container: Any
    val link: PathLink?

    class MapFrame(
        override val container: Any,
        override val link: PathLink?,
        val entries: List<Map.Entry<*, *>>,
        var index: Int = 0
    ) : WalkFrame

    class ListFrame(
        override val container: Any,
        override val link: PathLink?,
        val items: List<*>,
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
                for (frame in stack) {
                    if (frame.container === node) {
                        throw IllegalArgumentException("Circular reference detected during walk")
                    }
                }
                if (node.isNotEmpty()) {
                    stack += WalkFrame.MapFrame(node, link, node.entries.toList())
                }
            }
            is List<*> -> {
                if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum walk nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                for (frame in stack) {
                    if (frame.container === node) {
                        throw IllegalArgumentException("Circular reference detected during walk")
                    }
                }
                if (node.isNotEmpty()) {
                    stack += WalkFrame.ListFrame(node, link, node)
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
                if (frame.index == frame.entries.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val entry = frame.entries[frame.index++]
                    val k = entry.key?.toString()
                    val childLink = if (k != null) PathLink(frame.link, key = k, index = null) else frame.link
                    yield(JsonNode(childLink, key = k, index = null, depth = depth, value = entry.value))
                    pushIfContainer(entry.value, childLink)
                }
            }
            is WalkFrame.ListFrame -> {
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
        }
    }
}

private sealed interface FindFrame {
    val container: Any

    class MapFrame(
        override val container: Any,
        val entries: List<Map.Entry<*, *>>,
        var index: Int = 0
    ) : FindFrame

    class ListFrame(
        override val container: Any,
        val items: List<*>,
        var index: Int = 0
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
                for (frame in stack) {
                    if (frame.container === node) {
                        throw IllegalArgumentException("Circular reference detected during findAll")
                    }
                }
                if (node.isNotEmpty()) {
                    stack += FindFrame.MapFrame(node, node.entries.toList())
                }
            }
            is List<*> -> {
                if (stack.size >= MAX_TRAVERSAL_DEPTH) {
                    throw IllegalArgumentException(
                        "Maximum findAll nesting depth ($MAX_TRAVERSAL_DEPTH) exceeded"
                    )
                }
                for (frame in stack) {
                    if (frame.container === node) {
                        throw IllegalArgumentException("Circular reference detected during findAll")
                    }
                }
                if (node.isNotEmpty()) {
                    stack += FindFrame.ListFrame(node, node)
                }
            }
        }
    }

    pushContainer(root)

    while (stack.isNotEmpty()) {
        when (val frame = stack.last()) {
            is FindFrame.MapFrame -> {
                if (frame.index == frame.entries.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    val entry = frame.entries[frame.index++]
                    if (entry.key == key) yield(entry.value)
                    pushContainer(entry.value)
                }
            }
            is FindFrame.ListFrame -> {
                if (frame.index == frame.items.size) {
                    stack.removeAt(stack.lastIndex)
                } else {
                    pushContainer(frame.items[frame.index++])
                }
            }
        }
    }
}

/**
 * Lazily yields all [JMap] objects found under [key] anywhere in [root], automatically
 * unpacking lists stored under [key] so [streamAll] can fuse tree search with relational queries.
 */
@Suppress("UNCHECKED_CAST")
internal fun evalFindAllObjectsSequence(root: Any?, key: String): Sequence<JMap> = sequence {
    for (found in evalFindAllSequence(root, key)) {
        when (found) {
            is Map<*, *> -> yield(found as JMap)
            is List<*> -> {
                for (item in found) {
                    if (item is Map<*, *>) yield(item as JMap)
                }
            }
        }
    }
}
