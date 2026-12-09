package jsonlite.benchmark

import com.sun.management.ThreadMXBean
import jsonlite.Json
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale
import kotlin.time.measureTime

@Volatile
private var blackhole: Any? = null

object BenchDefaults {
    // Quick defaults when clicking Run directly in IntelliJ (overridden by CLI args in `benchAll`)
    val suites: Set<Int> = emptySet()      // empty = run all 11 suites
    val targets: Set<String> = emptySet()  // empty = run all targets in this JVM
    val warmupMs: Long = 600L
    val batches: Int = 5
}

fun main(args: Array<String>) {
    var dataDir: File? = null
    var outFile: File? = null
    var label = System.getProperty("jsonlite.bench.label") ?: "jsonlite (local)"
    var targetFilter = BenchDefaults.targets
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
            arg.startsWith("--suites=") -> {
                suiteFilter = arg.substringAfter("=").split(",")
                    .mapNotNull { it.trim().toIntOrNull() }
                    .toSet()
            }
            arg.startsWith("--warmup=") -> warmupMs = arg.substringAfter("=").toLongOrNull() ?: warmupMs
            arg.startsWith("--batches=") -> batches = arg.substringAfter("=").toIntOrNull() ?: batches
        }
    }

    val (rawJson, joinJson) = PayloadGenerator.loadOrGenerate(dataDir)

    val allFactories = linkedMapOf<String, () -> BenchTarget>(
        "jsonlite" to { JsonliteTarget(label, rawJson, joinJson) },
        "jackson-map" to { JacksonMapTarget(rawJson, joinJson) },
        "jackson-dto" to { JacksonDtoTarget(rawJson, joinJson) },
        "kotlinx-elem" to { KotlinxElementTarget(rawJson, joinJson) },
        "kotlinx-dto" to { KotlinxDtoTarget(rawJson, joinJson) },
        "gson-map" to { GsonMapTarget(rawJson, joinJson) },
        "org-json" to { OrgJsonTarget(rawJson, joinJson) }
    )

    val activeNames = if (targetFilter.isEmpty()) allFactories.keys else allFactories.keys.filter { it in targetFilter }
    val targets = activeNames.map { allFactories.getValue(it).invoke() }

    // Behavioral parity verification against jsonlite reference (semantic JSON equality)
    val ref = JsonliteTarget("ref", rawJson, joinJson)
    val refDoc = Json.parseObject(rawJson)
    val refFullScan = ref.fullScanAndAggregate()
    val refPaths = ref.nestedAndWildcardPaths()
    val refQuoted = ref.quotedPathLoop()
    val refScalar = ref.typedScalarArraySum()
    val refJoin = Json.parseAny(ref.lazyJoinTop5())
    val verifySink = StringBuilder(rawJson.length + 64)

    for (t in targets) {
        check(t.fullScanAndAggregate() == refFullScan) { "${t.name} fullScan mismatch" }
        check(t.nestedAndWildcardPaths() == refPaths) { "${t.name} path mismatch" }
        check(t.quotedPathLoop() == refQuoted) { "${t.name} quoted path mismatch" }
        check(t.typedScalarArraySum() == refScalar) { "${t.name} scalar array mismatch" }
        check(Json.equals(Json.parseAny(t.serialize()), refDoc)) { "${t.name} serialize output mismatch" }
        t.streamToAppendable(verifySink)
        check(Json.equals(Json.parseAny(verifySink.toString()), refDoc)) { "${t.name} stream output mismatch" }
        t.lazyJoinTop5()?.let { j ->
            check(Json.equals(Json.parseAny(j), refJoin)) { "${t.name} join mismatch" }
        }
    }

    val threadBean = ManagementFactory.getThreadMXBean() as ThreadMXBean
    val tid = Thread.currentThread().id
    val warmupNanos = warmupMs * 1_000_000L
    outFile?.parentFile?.mkdirs()

    fun runSuite(id: Int, title: String, opsPerBatch: Int, op: (BenchTarget) -> Any?) {
        if (suiteFilter.isNotEmpty() && id !in suiteFilter) return
        val fullTitle = "$id. $title"
        println("\n=== $fullTitle ===")
        for (target in targets) {
            if (op(target) == null) continue

            val warmupStart = System.nanoTime()
            while (System.nanoTime() - warmupStart < warmupNanos) {
                blackhole = op(target)
            }

            val batchUs = DoubleArray(batches)
            val batchKb = DoubleArray(batches)
            for (b in 0 until batches) {
                System.gc()
                Thread.sleep(15)
                val allocBefore = threadBean.getThreadAllocatedBytes(tid)
                val elapsed = measureTime {
                    repeat(opsPerBatch) {
                        blackhole = op(target)
                    }
                }
                val allocAfter = threadBean.getThreadAllocatedBytes(tid)
                batchUs[b] = elapsed.inWholeNanoseconds / (opsPerBatch * 1000.0)
                batchKb[b] = ((allocAfter - allocBefore).coerceAtLeast(0L) / opsPerBatch.toDouble()) / 1024.0
            }
            batchUs.sort()
            batchKb.sort()
            val mid = batches / 2
            val usStr = String.format(Locale.US, "%.2f", batchUs[mid])
            val kbStr = String.format(Locale.US, "%.2f", batchKb[mid])
            println(String.format(Locale.US, "%-14s | %9s µs/op (median) | %9s KB alloc/op", target.name, usStr, kbStr))
            outFile?.appendText("$fullTitle\t${target.name}\t$usStr\t$kbStr\n")
        }
    }

    println("Payload size: ${rawJson.length / 1024} KB (6,000 wide 14-key telemetry events + 20k e-commerce orders)")

    runSuite(1, "Parse JSON String (14-key objects + floats + strings)", 100) { it.parseStandard(rawJson) }
    runSuite(2, "Serialize to JSON String", 100) { it.serialize() }
    runSuite(3, "Full Scan & Aggregation", 200) { it.fullScanAndAggregate() }
    runSuite(4, "Nested Paths + Wildcard Projection (`events[*].statusCode`)", 200) { it.nestedAndWildcardPaths() }
    runSuite(5, "EXACT Mode Numeric Reads (jsonlite-only)", 500) { it.exactModeReads() }
    runSuite(6, "DeepCopy + Merge (jsonlite-only)", 100) { it.deepCopyAndMerge() }
    runSuite(7, "Linear Myers LCS Diff + matchBy (6,000 objects, jsonlite-only)", 100) { it.lcsDiff() }
    runSuite(8, "Lazy Inner Join + Filter + Top-5 Short-Circuit (20k orders)", 300) { it.lazyJoinTop5() }
    runSuite(9, "Quoted Path in Hot Loop (`geo.\"region.code\"`)", 200) { it.quotedPathLoop() }
    runSuite(10, "Typed Scalar List View (`intList` over 6,000 mixed items)", 500) { it.typedScalarArraySum() }
    runSuite(11, "Streaming Appendable Output", 100) {
        val sink = StringBuilder(rawJson.length + 64)
        it.streamToAppendable(sink)
    }
}
