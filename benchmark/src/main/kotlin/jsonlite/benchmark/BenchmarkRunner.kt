package jsonlite.benchmark

import com.sun.management.ThreadMXBean
import jsonlite.Json
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale
import kotlin.time.measureTime

@Volatile
private var objBlackhole: Any? = null

@Volatile
private var longBlackhole: Long = 0L

object BenchDefaults {
    // Quick defaults when clicking Run directly in IntelliJ (overridden by CLI args / -P properties in `benchAll`)
    val profiles: Set<String> = emptySet() // empty = run all profiles: tiny, medium, utf8, large
    val suites: Set<Int> = emptySet()      // empty = run all suites in active profiles
    val targets: Set<String> = emptySet()  // empty = run all targets in this JVM
    val warmupMs: Long = 600L
    val batches: Int = 5
}

fun main(args: Array<String>) {
    var dataDir: File? = null
    var outFile: File? = null
    var label = System.getProperty("jsonlite.bench.label") ?: "jsonlite (local)"
    var targetFilter = BenchDefaults.targets
    var profileFilter = BenchDefaults.profiles
    var suiteFilter = BenchDefaults.suites
    var warmupMs = BenchDefaults.warmupMs
    var batches = BenchDefaults.batches

    for (arg in args) {
        when {
            arg.startsWith("--dataDir=") -> dataDir = File(arg.substringAfter("="))
            arg.startsWith("--out=") -> outFile = File(arg.substringAfter("="))
            arg.startsWith("--label=") -> label = arg.substringAfter("=")
            arg.startsWith("--targets=") -> {
                targetFilter = arg.substringAfter("=").split(",")
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            }
            arg.startsWith("--profiles=") -> {
                profileFilter = arg.substringAfter("=").split(",")
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() && it != "all" }
                    .toSet()
            }
            arg.startsWith("--suites=") -> {
                suiteFilter = arg.substringAfter("=").split(",")
                    .mapNotNull { it.trim().toIntOrNull() }
                    .toSet()
            }
            arg.startsWith("--warmup=") -> warmupMs = arg.substringAfter("=").toLongOrNull() ?: warmupMs
            arg.startsWith("--batches=") -> batches = arg.substringAfter("=").toIntOrNull() ?: batches
        }
    }

    val payloads = PayloadGenerator.loadOrGenerate(dataDir)

    val allFactories = linkedMapOf<String, () -> BenchTarget>(
        "jsonlite" to { JsonliteTarget(label, payloads) },
        "jackson-map" to { JacksonMapTarget(payloads) },
        "jackson-dto" to { JacksonDtoTarget(payloads) },
        "kotlinx-elem" to { KotlinxElementTarget(payloads) },
        "kotlinx-dto" to { KotlinxDtoTarget(payloads) },
        "gson-map" to { GsonMapTarget(payloads) },
        "org-json" to { OrgJsonTarget(payloads) }
    )

    val activeNames = if (targetFilter.isEmpty()) allFactories.keys else allFactories.keys.filter { it in targetFilter }
    val targets = activeNames.map { allFactories.getValue(it).invoke() }

    // -------------------------------------------------------------------------
    // Full Behavioral Parity Verification across ALL 4 profiles (semantic JSON equality)
    // -------------------------------------------------------------------------
    val ref = JsonliteTarget("ref", payloads)
    val refTinyDoc = Json.parseObject(payloads.tinyJson)
    val refMediumDoc = Json.parseObject(payloads.mediumJson)
    val refUtf8Doc = Json.parseObject(payloads.utf8Json)
    val refLargeDoc = Json.parseObject(payloads.largeJson)
    val refFullScan = ref.fullScanAndAggregate()
    val refPaths = ref.nestedAndWildcardPaths()
    val refQuoted = ref.quotedPathLoop()
    val refScalar = ref.typedScalarArraySum()
    val refJoin = Json.parseAny(ref.lazyJoinTop5())
    val verifySink = StringBuilder(payloads.largeJson.length + 64)

    for (t in targets) {
        // Tiny parity (String, UTF-8 ByteArray parse & serialize)
        check(Json.equals(Json.parseAny(t.serializeTiny()), refTinyDoc)) { "${t.name} tiny serialize mismatch" }
        check(Json.equals(Json.parseAny(t.serializeTinyBytes().decodeToString()), refTinyDoc)) {
            "${t.name} tiny UTF-8 byte serialize mismatch"
        }
        check(Json.equals(Json.parseAny(t.serializeParsed(t.parseTinyBytes(payloads.tinyBytes))), refTinyDoc)) {
            "${t.name} tiny UTF-8 byte parse mismatch"
        }
        // Medium parity
        check(Json.equals(Json.parseAny(t.serializeMedium()), refMediumDoc)) { "${t.name} medium serialize mismatch" }
        check(Json.equals(Json.parseAny(t.serializeMediumBytes().decodeToString()), refMediumDoc)) {
            "${t.name} medium UTF-8 byte serialize mismatch"
        }
        check(Json.equals(Json.parseAny(t.serializeParsed(t.parseMediumBytes(payloads.mediumBytes))), refMediumDoc)) {
            "${t.name} medium UTF-8 byte parse mismatch"
        }
        // Multilingual UTF-8 + escapes parity
        check(Json.equals(Json.parseAny(t.serializeUtf8()), refUtf8Doc)) { "${t.name} utf8 serialize mismatch" }
        check(Json.equals(Json.parseAny(t.serializeUtf8Bytes().decodeToString()), refUtf8Doc)) {
            "${t.name} utf8 UTF-8 byte serialize mismatch"
        }
        check(Json.equals(Json.parseAny(t.serializeParsed(t.parseUtf8Bytes(payloads.utf8Bytes))), refUtf8Doc)) {
            "${t.name} utf8 UTF-8 byte parse mismatch"
        }
        // Large parity (Serialize, UTF-8 bytes, Streaming, Queries, Views, Join)
        check(Json.equals(Json.parseAny(t.serializeLarge()), refLargeDoc)) { "${t.name} large serialize mismatch" }
        check(Json.equals(Json.parseAny(t.serializeLargeBytes().decodeToString()), refLargeDoc)) {
            "${t.name} large UTF-8 byte serialize mismatch"
        }
        check(Json.equals(Json.parseAny(t.serializeParsed(t.parseLargeBytes(payloads.largeBytes))), refLargeDoc)) {
            "${t.name} large UTF-8 byte parse mismatch"
        }
        t.streamLargeToAppendable(verifySink)
        check(Json.equals(Json.parseAny(verifySink.toString()), refLargeDoc)) { "${t.name} stream output mismatch" }
        check(t.fullScanAndAggregate() == refFullScan) { "${t.name} fullScan mismatch" }
        check(t.nestedAndWildcardPaths() == refPaths) { "${t.name} path mismatch" }
        check(t.quotedPathLoop() == refQuoted) { "${t.name} quoted path mismatch" }
        check(t.typedScalarArraySum() == refScalar) { "${t.name} scalar array mismatch" }
        t.lazyJoinTop5()?.let { j ->
            check(Json.equals(Json.parseAny(j), refJoin)) { "${t.name} join mismatch" }
        }
    }

    val threadBean = ManagementFactory.getThreadMXBean() as ThreadMXBean
    val tid = Thread.currentThread().id
    val warmupNanos = warmupMs * 1_000_000L
    outFile?.parentFile?.mkdirs()

    fun shouldRun(id: Int, profile: String): Boolean {
        if (profileFilter.isNotEmpty() && profile !in profileFilter) return false
        if (suiteFilter.isNotEmpty() && id !in suiteFilter) return false
        return true
    }

    fun recordAndPrint(
        fullTitle: String,
        profile: String,
        targetName: String,
        batchUs: DoubleArray,
        batchKb: DoubleArray,
        payloadBytes: Int
    ) {
        batchUs.sort()
        batchKb.sort()
        val mid = batches / 2
        val medianUs = batchUs[mid]
        val medianKb = batchKb[mid]
        val usStr = String.format(Locale.US, "%.2f", medianUs)
        val kbStr = String.format(Locale.US, "%.2f", medianKb)
        val mbpsStr = if (payloadBytes > 0 && medianUs > 0.0) {
            val mbPerSec = (payloadBytes / (1024.0 * 1024.0)) / (medianUs / 1_000_000.0)
            String.format(Locale.US, "%.1f", mbPerSec)
        } else {
            "-"
        }
        val extra = if (mbpsStr != "-") " | %7s MB/s".format(Locale.US, mbpsStr) else ""
        println(String.format(Locale.US, "%-22s | %9s µs/op | %9s KB/op%s", targetName, usStr, kbStr, extra))
        outFile?.appendText("$fullTitle\t$profile\t$targetName\t$usStr\t$kbStr\t$mbpsStr\n")
    }

    fun runObjSuite(
        id: Int,
        profile: String,
        title: String,
        opsPerBatch: Int,
        payloadBytes: Int = 0,
        op: (BenchTarget) -> Any?
    ) {
        if (!shouldRun(id, profile)) return
        val fullTitle = "$id. [$profile] $title"
        println("\n=== $fullTitle ===")
        for (target in targets) {
            if (op(target) == null) continue

            val warmupStart = System.nanoTime()
            while (System.nanoTime() - warmupStart < warmupNanos) {
                objBlackhole = op(target)
            }

            val batchUs = DoubleArray(batches)
            val batchKb = DoubleArray(batches)
            for (b in 0 until batches) {
                System.gc()
                Thread.sleep(15)
                val allocBefore = threadBean.getThreadAllocatedBytes(tid)
                val elapsed = measureTime {
                    repeat(opsPerBatch) {
                        objBlackhole = op(target)
                    }
                }
                val allocAfter = threadBean.getThreadAllocatedBytes(tid)
                batchUs[b] = elapsed.inWholeNanoseconds / (opsPerBatch * 1000.0)
                batchKb[b] = ((allocAfter - allocBefore).coerceAtLeast(0L) / opsPerBatch.toDouble()) / 1024.0
            }
            recordAndPrint(fullTitle, profile, target.name, batchUs, batchKb, payloadBytes)
        }
    }

    /** Zero-boxing runner for primitive `Long`-returning read/query suites. */
    fun runLongSuite(
        id: Int,
        profile: String,
        title: String,
        opsPerBatch: Int,
        payloadBytes: Int = 0,
        supported: (BenchTarget) -> Boolean = { true },
        op: (BenchTarget) -> Long
    ) {
        if (!shouldRun(id, profile)) return
        if (targets.none(supported)) return
        val fullTitle = "$id. [$profile] $title"
        println("\n=== $fullTitle ===")
        for (target in targets) {
            if (!supported(target)) continue

            var acc = 0L
            val warmupStart = System.nanoTime()
            while (System.nanoTime() - warmupStart < warmupNanos) {
                acc = acc xor op(target)
            }
            longBlackhole = acc

            val batchUs = DoubleArray(batches)
            val batchKb = DoubleArray(batches)
            for (b in 0 until batches) {
                System.gc()
                Thread.sleep(15)
                var batchAcc = 0L
                val allocBefore = threadBean.getThreadAllocatedBytes(tid)
                val elapsed = measureTime {
                    repeat(opsPerBatch) {
                        batchAcc = batchAcc xor op(target)
                    }
                }
                val allocAfter = threadBean.getThreadAllocatedBytes(tid)
                longBlackhole = batchAcc
                batchUs[b] = elapsed.inWholeNanoseconds / (opsPerBatch * 1000.0)
                batchKb[b] = ((allocAfter - allocBefore).coerceAtLeast(0L) / opsPerBatch.toDouble()) / 1024.0
            }
            recordAndPrint(fullTitle, profile, target.name, batchUs, batchKb, payloadBytes)
        }
    }

    val jsonliteTarget = targets.filterIsInstance<JsonliteTarget>().firstOrNull()
    val utf8ParseModeLabel = jsonliteTarget?.let {
        if (it.usesNativeUtf8Bytes) "native UTF-8 ByteArray" else "fallback (decodeToString)"
    }
    val utf8SerializeModeLabel = jsonliteTarget?.let {
        if (it.usesNativeUtf8SerializeBytes) "native UTF-8 ByteArray" else "fallback (toJsonString + encodeToByteArray)"
    }

    println("==========================================================================")
    println(" jsonlite Multi-Profile Benchmark (warmup=${warmupMs}ms, batches=$batches)")
    println("  tiny   : ${payloads.tinyBytes.size} B  (flat 9-field webhook / RPC object)")
    println("  medium : ${payloads.mediumBytes.size / 1024} KB (${payloads.mediumBytes.size} B — 45 nested catalog items)")
    println("  utf8   : ${payloads.utf8Bytes.size / 1024} KB (${payloads.utf8Bytes.size} B — 75 Arabic/CJK/Cyrillic/emoji + escapes)")
    println("  large  : ${payloads.largeBytes.size / 1024} KB (6,000 wide 14-key telemetry events + 20k orders)")
    if (utf8ParseModeLabel != null) {
        println("  jsonlite byte parser    : $utf8ParseModeLabel")
        println("  jsonlite byte serializer: $utf8SerializeModeLabel")
    }
    println("==========================================================================")

    // -------------------------------------------------------------------------
    // Profile 1: TINY (~170 B flat webhook / RPC)
    // -------------------------------------------------------------------------
    runObjSuite(1, "tiny", "Parse JSON String (${payloads.tinyBytes.size} B)", 20_000, payloads.tinyBytes.size) {
        it.parseTinyString(payloads.tinyJson)
    }
    runObjSuite(2, "tiny", "Parse UTF-8 ByteArray (${payloads.tinyBytes.size} B)", 20_000, payloads.tinyBytes.size) {
        it.parseTinyBytes(payloads.tinyBytes)
    }
    runObjSuite(3, "tiny", "Serialize to JSON String (${payloads.tinyBytes.size} B)", 20_000, payloads.tinyBytes.size) {
        it.serializeTiny()
    }
    runObjSuite(4, "tiny", "Serialize to UTF-8 ByteArray (${payloads.tinyBytes.size} B)", 20_000, payloads.tinyBytes.size) {
        it.serializeTinyBytes()
    }
    runObjSuite(5, "tiny", "DeepCopy + Merge (jsonlite-only)", 10_000) { it.tinyDeepCopyAndMerge() }
    runLongSuite(6, "tiny", "Structural Diff (jsonlite-only)", 10_000, supported = { it.supportsJsonliteOnly }) {
        (it.tinyDiff() ?: 0).toLong()
    }

    // -------------------------------------------------------------------------
    // Profile 2: MEDIUM (~14 KB nested REST API response)
    // -------------------------------------------------------------------------
    runObjSuite(7, "medium", "Parse JSON String (${payloads.mediumBytes.size / 1024} KB)", 1_000, payloads.mediumBytes.size) {
        it.parseMediumString(payloads.mediumJson)
    }
    runObjSuite(8, "medium", "Parse UTF-8 ByteArray (${payloads.mediumBytes.size / 1024} KB)", 1_000, payloads.mediumBytes.size) {
        it.parseMediumBytes(payloads.mediumBytes)
    }
    runObjSuite(9, "medium", "Serialize to JSON String (${payloads.mediumBytes.size / 1024} KB)", 1_000, payloads.mediumBytes.size) {
        it.serializeMedium()
    }
    runObjSuite(10, "medium", "Serialize to UTF-8 ByteArray (${payloads.mediumBytes.size / 1024} KB)", 1_000, payloads.mediumBytes.size) {
        it.serializeMediumBytes()
    }

    // -------------------------------------------------------------------------
    // Profile 3: UTF-8 (~25 KB multilingual Arabic/CJK/emojis + escapes)
    // -------------------------------------------------------------------------
    runObjSuite(11, "utf8", "Parse JSON String (${payloads.utf8Bytes.size / 1024} KB multilingual + escapes)", 800, payloads.utf8Bytes.size) {
        it.parseUtf8String(payloads.utf8Json)
    }
    runObjSuite(12, "utf8", "Parse UTF-8 ByteArray (${payloads.utf8Bytes.size / 1024} KB multilingual + escapes)", 800, payloads.utf8Bytes.size) {
        it.parseUtf8Bytes(payloads.utf8Bytes)
    }
    runObjSuite(13, "utf8", "Serialize to JSON String (${payloads.utf8Bytes.size / 1024} KB multilingual + escapes)", 800, payloads.utf8Bytes.size) {
        it.serializeUtf8()
    }
    runObjSuite(14, "utf8", "Serialize to UTF-8 ByteArray (${payloads.utf8Bytes.size / 1024} KB multilingual + escapes)", 800, payloads.utf8Bytes.size) {
        it.serializeUtf8Bytes()
    }

    // -------------------------------------------------------------------------
    // Profile 4: LARGE (2.3 MB telemetry + 20k orders)
    // -------------------------------------------------------------------------
    runObjSuite(15, "large", "Parse JSON String (2.3 MB, 6,000 events)", 50, payloads.largeBytes.size) {
        it.parseLargeString(payloads.largeJson)
    }
    runObjSuite(16, "large", "Parse UTF-8 ByteArray (2.3 MB, 6,000 events)", 50, payloads.largeBytes.size) {
        it.parseLargeBytes(payloads.largeBytes)
    }
    runObjSuite(17, "large", "Serialize to JSON String (2.3 MB)", 50, payloads.largeBytes.size) {
        it.serializeLarge()
    }
    runObjSuite(18, "large", "Serialize to UTF-8 ByteArray (2.3 MB)", 50, payloads.largeBytes.size) {
        it.serializeLargeBytes()
    }
    // Pre-allocated reusable Appendable isolates pure serializer streaming overhead
    val reusableSink = StringBuilder(payloads.largeJson.length + 64)
    runLongSuite(19, "large", "Streaming Output into Reusable Appendable (2.3 MB)", 50, payloads.largeBytes.size) {
        it.streamLargeToAppendable(reusableSink).toLong()
    }
    runObjSuite(20, "large", "Full Scan & Aggregation (6,000 events)", 200) {
        it.fullScanAndAggregate()
    }
    runLongSuite(21, "large", "Nested Paths + Wildcard Projection (`events[*].statusCode`)", 200) {
        it.nestedAndWildcardPaths()
    }
    runLongSuite(22, "large", "Quoted Path in Hot Loop (`geo.\"region.code\"[0]`)", 200) {
        it.quotedPathLoop()
    }
    runLongSuite(23, "large", "Typed Scalar List View (`intList` over 6,000 mixed items)", 2_000) {
        it.typedScalarArraySum()
    }
    runObjSuite(24, "large", "Lazy Inner Join + Filter + Top-5 Short-Circuit (20k orders)", 500) {
        it.lazyJoinTop5()
    }
    runLongSuite(25, "large", "EXACT Mode Numeric Reads (6,000 events, jsonlite-only)", 500, supported = { it.supportsJsonliteOnly }) {
        it.exactModeReads()
    }
    runObjSuite(26, "large", "EXACT Mode Decimal `sumExact` (6,000 decimals, jsonlite-only)", 50) {
        it.exactDecimalSum()
    }
    runObjSuite(27, "large", "DeepCopy + Merge (2.3 MB, jsonlite-only)", 80) {
        it.largeDeepCopyAndMerge()
    }
    runLongSuite(28, "large", "Linear Myers LCS Diff + matchBy (6,000 objects, jsonlite-only)", 60, supported = { it.supportsJsonliteOnly }) {
        (it.largeLcsDiff() ?: 0).toLong()
    }
}
