package jsonlite

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

/**
 * Generates `JSONTestSuite` HTML conformance reports (`parsing.html`,
 * `parsing_pruned.html`, `style.css`, and `logs.txt`).
 *
 * Usage:
 *   ConformanceReportGenerator <parsingDir> <outputDir> [--all]
 */
object ConformanceReportGenerator {

    private data class ParserSpec(
        val id: String,
        val name: String,
        val useStringParser: Boolean = false,
        val options: JsonParseOptions = JsonParseOptions()
    )

    private class ParserStats {
        var yPass = 0
        var yFail = 0
        var nPass = 0
        var nFail = 0
        var iPass = 0
        var iFail = 0
        var crash = 0
    }

    private val DEFAULT_PARSERS = listOf(
        ParserSpec("byteArray", "Kotlin jsonlite (ByteArray)"),
        ParserSpec("string", "Kotlin jsonlite (String)", useStringParser = true)
    )

    private val EXTRA_PARSERS = listOf(
        ParserSpec(
            "lenientSurrogates",
            "Kotlin jsonlite (ByteArray, lenient surrogates)",
            options = JsonParseOptions(strictSurrogates = false)
        ),
        ParserSpec(
            "noDuplicateKeys",
            "Kotlin jsonlite (ByteArray, no duplicate keys)",
            options = JsonParseOptions(allowDuplicateKeys = false)
        )
    )

    private val STATUS_DESCRIPTIONS = mapOf(
        "EXPECTED_RESULT" to "expected result",
        "SHOULD_HAVE_PASSED" to "parsing should have succeeded but failed",
        "SHOULD_HAVE_FAILED" to "parsing should have failed but succeeded",
        "IMPLEMENTATION_PASS" to "result undefined, parsing succeeded",
        "IMPLEMENTATION_FAIL" to "result undefined, parsing failed",
        "CRASH" to "parser crashed",
        "TIMEOUT" to "timeout"
    )

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size >= 2) {
            "Usage: ConformanceReportGenerator <parsingDir> <outputDir> [--all]"
        }
        val fixturesDir = File(args[0])
        val outputDir = File(args[1])
        val runAll = args.drop(2).any { arg ->
            when (arg) {
                "--all" -> true
                else -> error("Unknown argument: $arg")
            }
        }

        val selectedParsers = (if (runAll) DEFAULT_PARSERS + EXTRA_PARSERS else DEFAULT_PARSERS)
            .sortedBy { it.name }

        require(fixturesDir.isDirectory) { "Missing JSONTestSuite fixtures at ${fixturesDir.absolutePath}" }

        val allFiles = fixturesDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedWith(compareBy({ categoryOrder(it.name) }, { it.name }))
            ?: emptyList()
        require(allFiles.isNotEmpty()) { "No JSON fixtures found under ${fixturesDir.absolutePath}" }

        outputDir.mkdirs()
        val logLines = ArrayList<String>(allFiles.size * selectedParsers.size)
        val statusMatrix = LinkedHashMap<File, MutableMap<String, String>>(allFiles.size)
        val statsByParser = LinkedHashMap<String, ParserStats>(selectedParsers.size)

        var failures = 0
        for (parser in selectedParsers) {
            val st = ParserStats()
            statsByParser[parser.name] = st

            for (file in allFiles) {
                val fname = file.name
                val result = evaluate(file.readBytes(), parser)
                val code = classify(fname, result, st)
                if (code == "CRASH" || code == "SHOULD_HAVE_PASSED" || code == "SHOULD_HAVE_FAILED") {
                    failures++
                }
                val detail = statusDetail(code, fname)
                val line = "${parser.name}\t$code\t$fname\t$detail"
                logLines.add(line)
                statusMatrix.getOrPut(file) { LinkedHashMap() }[parser.name] = code
            }
        }

        val logsFile = File(outputDir, "logs.txt")
        val fullReport = File(outputDir, "parsing.html")
        val prunedReport = File(outputDir, "parsing_pruned.html")

        logsFile.writeText(logLines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        File(outputDir, "style.css").writeText(STYLE_CSS, Charsets.UTF_8)

        val parserNames = selectedParsers.map { it.name }
        writeHtmlReport(fullReport, parserNames, allFiles, statusMatrix, pruned = false)
        writeHtmlReport(prunedReport, parserNames, allFiles, statusMatrix, pruned = true)

        println("=== JSONTestSuite Report Summary ===")
        for (parser in selectedParsers) {
            val st = statsByParser.getValue(parser.name)
            val yTot = st.yPass + st.yFail
            val nTot = st.nPass + st.nFail
            val iTot = st.iPass + st.iFail
            println(
                "  ${parser.name}: " +
                    "y_*=${st.yPass}/$yTot | " +
                    "n_*=${st.nPass}/$nTot | " +
                    "i_*=${st.iPass} accepted, ${st.iFail} rejected ($iTot total) | " +
                    "crashes=${st.crash}"
            )
        }
        println("  logs   : ${logsFile.absolutePath}")
        println("  full   : ${fullReport.absolutePath}")
        println("  pruned : ${prunedReport.absolutePath}")

        if (failures > 0) {
            exitProcess(1)
        }
    }

    private fun evaluate(bytes: ByteArray, parser: ParserSpec): String =
        try {
            if (parser.useStringParser) {
                val text = try {
                    bytes.decodeToString(throwOnInvalidSequence = true)
                } catch (_: CharacterCodingException) {
                    return "FAIL"
                }
                Json.parseAny(text, parser.options)
            } else {
                Json.parseAny(bytes, parser.options)
            }
            "PASS"
        } catch (_: JsonParseException) {
            "FAIL"
        } catch (_: Throwable) {
            "CRASH"
        }

    private fun classify(fname: String, result: String, st: ParserStats): String = when {
        result == "CRASH" -> {
            st.crash++
            "CRASH"
        }
        fname.startsWith("y_") -> if (result == "PASS") {
            st.yPass++
            "EXPECTED_RESULT"
        } else {
            st.yFail++
            "SHOULD_HAVE_PASSED"
        }
        fname.startsWith("n_") -> if (result != "PASS") {
            st.nPass++
            "EXPECTED_RESULT"
        } else {
            st.nFail++
            "SHOULD_HAVE_FAILED"
        }
        fname.startsWith("i_") -> if (result == "PASS") {
            st.iPass++
            "IMPLEMENTATION_PASS"
        } else {
            st.iFail++
            "IMPLEMENTATION_FAIL"
        }
        else -> if (result == "PASS") "EXPECTED_RESULT" else "IMPLEMENTATION_FAIL"
    }

    private fun categoryOrder(name: String): Int = when {
        name.startsWith("y_") -> 0
        name.startsWith("n_") -> 1
        else -> 2
    }

    private fun statusDetail(status: String, filename: String): String {
        if (status == "EXPECTED_RESULT") {
            if (filename.startsWith("y_")) return "expected result (parsing succeeded)"
            if (filename.startsWith("n_")) return "expected result (parsing rejected)"
        }
        return STATUS_DESCRIPTIONS[status] ?: status
    }

    private fun writeHtmlReport(
        reportFile: File,
        libs: List<String>,
        allFiles: List<File>,
        statusMatrix: Map<File, Map<String, String>>,
        pruned: Boolean
    ) {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val title = if (pruned) "JSON Parsing Tests, Pruned" else "JSON Parsing Tests, Full"

        val rowsToRender = if (!pruned) {
            allFiles
        } else {
            val grouped = LinkedHashMap<String, File>()
            for (file in allFiles) {
                val prefix = file.name.take(2)
                val perLib = statusMatrix[file].orEmpty()
                val key = prefix + " || " + libs.joinToString(" || ") { lib ->
                    "${perLib[lib] ?: "EXPECTED_RESULT"}_$lib"
                }
                if (key !in grouped) grouped[key] = file
            }
            grouped.values.toList()
        }

        val sb = StringBuilder(allFiles.size * 220)
        sb.appendLine("<!DOCTYPE html>")
        sb.appendLine("<HTML>")
        sb.appendLine("<HEAD>")
        sb.appendLine("    <TITLE>JSON Parsing Tests</TITLE>")
        sb.appendLine("    <LINK rel=\"stylesheet\" type=\"text/css\" href=\"style.css\">")
        sb.appendLine("    <META charset=\"UTF-8\">")
        sb.appendLine("</HEAD>")
        sb.appendLine("<BODY>")
        sb.appendLine("<H1>$title</H1>")
        sb.appendLine("<P>jsonlite RFC 8259 / RFC 3629 Conformance Report — fixtures from <A HREF=\"https://github.com/nst/JSONTestSuite\">JSONTestSuite</A> (MIT)</P>")
        sb.appendLine("<PRE>$timestamp — ${allFiles.size} test files evaluated across ${libs.size} parser(s)</PRE>")

        sb.appendLine("<H4>Contents</H4>")
        sb.appendLine("<OL>")
        sb.appendLine("<LI><A HREF=\"#color_scheme\">Color Scheme</A>")
        sb.appendLine("<LI><A HREF=\"#summary\">Summary</A>")
        sb.appendLine("<LI><A HREF=\"#all_results\">Full Results</A>")
        sb.appendLine("</OL>")

        sb.appendLine()
        sb.appendLine("<A NAME=\"color_scheme\"></A>")
        sb.appendLine("<H4>1. Color scheme:</H4>")
        sb.appendLine("<TABLE>")
        sb.appendLine("    <TR><TD class=\"status-cell EXPECTED_RESULT\">expected result</TD></TR>")
        sb.appendLine("    <TR><TD class=\"status-cell SHOULD_HAVE_PASSED\">parsing should have succeeded but failed</TD></TR>")
        sb.appendLine("    <TR><TD class=\"status-cell SHOULD_HAVE_FAILED\">parsing should have failed but succeeded</TD></TR>")
        sb.appendLine("    <TR><TD class=\"status-cell IMPLEMENTATION_PASS\">result undefined, parsing succeeded</TD></TR>")
        sb.appendLine("    <TR><TD class=\"status-cell IMPLEMENTATION_FAIL\">result undefined, parsing failed</TD></TR>")
        sb.appendLine("    <TR><TD class=\"status-cell CRASH\">parser crashed</TD></TR>")
        sb.appendLine("    <TR><TD class=\"status-cell TIMEOUT\">timeout</TD></TR>")
        sb.appendLine("</TABLE>")

        sb.appendLine("<A NAME=\"summary\"></A>")
        sb.appendLine("<H4>2. Summary</H4>")
        sb.appendLine("<TABLE>")
        sb.appendLine("    <TR><TH>Parser</TH><TH>y_* (Must Accept)</TH><TH>n_* (Must Reject)</TH><TH>i_* (Accepted)</TH><TH>i_* (Rejected)</TH><TH>Failures</TH><TH>Crashes / Timeouts</TH><TH>Total</TH></TR>")
        for (lib in libs) {
            var yPass = 0; var yTot = 0
            var nPass = 0; var nTot = 0
            var iPass = 0; var iFail = 0
            var failCnt = 0; var crashCnt = 0
            for (file in allFiles) {
                val st = statusMatrix[file]?.get(lib) ?: "EXPECTED_RESULT"
                when {
                    file.name.startsWith("y_") -> { yTot++; if (st == "EXPECTED_RESULT") yPass++ }
                    file.name.startsWith("n_") -> { nTot++; if (st == "EXPECTED_RESULT") nPass++ }
                    file.name.startsWith("i_") -> {
                        if (st == "IMPLEMENTATION_PASS") iPass++
                        else if (st == "IMPLEMENTATION_FAIL") iFail++
                    }
                }
                if (st == "SHOULD_HAVE_PASSED" || st == "SHOULD_HAVE_FAILED") failCnt++
                if (st == "CRASH" || st == "TIMEOUT") crashCnt++
            }
            val yCls = if (yPass == yTot) "EXPECTED_RESULT" else "SHOULD_HAVE_PASSED"
            val nCls = if (nPass == nTot) "EXPECTED_RESULT" else "SHOULD_HAVE_FAILED"
            val fCls = if (failCnt == 0) "EXPECTED_RESULT" else "SHOULD_HAVE_PASSED"
            val cCls = if (crashCnt == 0) "EXPECTED_RESULT" else "CRASH"
            sb.appendLine(
                "    <TR><TD>${escHtml(lib)}</TD>" +
                    "<TD class=\"status-cell $yCls\">$yPass / $yTot</TD>" +
                    "<TD class=\"status-cell $nCls\">$nPass / $nTot</TD>" +
                    "<TD class=\"status-cell IMPLEMENTATION_PASS\">$iPass</TD>" +
                    "<TD class=\"status-cell IMPLEMENTATION_FAIL\">$iFail</TD>" +
                    "<TD class=\"status-cell $fCls\">$failCnt</TD>" +
                    "<TD class=\"status-cell $cCls\">$crashCnt</TD>" +
                    "<TD>${allFiles.size}</TD></TR>"
            )
        }
        sb.appendLine("</TABLE>")

        sb.appendLine("<A NAME=\"all_results\"></A>")
        sb.appendLine("<H4>3. Full Results</H4>")
        sb.appendLine("<TABLE>")
        sb.appendLine("    <TR>")
        sb.appendLine("        <TH>Test File</TH>")
        for (lib in libs) {
            sb.appendLine("        <TH class=\"vertical\"><DIV>${escHtml(lib)}</DIV></TH>")
        }
        sb.appendLine("        <TH>Input Content</TH>")
        sb.appendLine("    </TR>")

        for (file in rowsToRender) {
            val fname = file.name
            val rawBytes = file.readBytes()
            val perLib = statusMatrix[file].orEmpty()
            sb.appendLine("    <TR>")
            sb.append("        <TD>${escHtml(fname)}</TD>")
            for (lib in libs) {
                val st = perLib[lib] ?: "EXPECTED_RESULT"
                val detail = statusDetail(st, fname)
                sb.append("        <TD class=\"status-square $st\" title=\"${escHtml(detail)}\"></TD>")
            }
            sb.append("        <TD class=\"content-cell\">${formatBytesHtml(rawBytes)}</TD>")
            sb.appendLine("    </TR>")
        }

        sb.appendLine("</TABLE>")
        sb.appendLine("</BODY>")
        sb.appendLine("</HTML>")

        reportFile.writeText(sb.toString(), Charsets.UTF_8)
    }

    /** Formats up to 36 bytes matching Nicolas Seriot's `f_underline_non_printable_bytes` (`errors="ignore"`). */
    private fun formatBytesHtml(rawBytes: ByteArray): String {
        val truncated = rawBytes.size > 36
        val sampleLen = minOf(rawBytes.size, 36)
        val out = StringBuilder(sampleLen * 4)
        var hasNonPrintable = false
        for (i in 0 until sampleLen) {
            val b = rawBytes[i].toInt() and 0xFF
            if (b < 0x20 || b > 0x7E) {
                hasNonPrintable = true
                out.append("<U>").append("%02X".format(b)).append("</U>")
            } else {
                appendEscapedChar(out, Char(b))
            }
        }
        if (hasNonPrintable) {
            val decoded = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.IGNORE)
                .onUnmappableCharacter(CodingErrorAction.IGNORE)
                .decode(ByteBuffer.wrap(rawBytes, 0, sampleLen))
                .toString()
            out.append(" &lt;=&gt; ").append(escHtml(decoded))
        }
        if (truncated) out.append("(...)")
        return out.toString()
    }

    private fun escHtml(s: String): String = buildString(s.length) {
        for (c in s) appendEscapedChar(this, c)
    }

    private fun appendEscapedChar(sb: StringBuilder, c: Char) {
        when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#x27;")
            else -> sb.append(c)
        }
    }

    private const val STYLE_CSS = """body {
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
    font-size: 13px;
    color: #222;
    margin: 24px;
    line-height: 1.45;
}

h1 {
    font-size: 22px;
    margin-bottom: 6px;
}

h4 {
    font-size: 15px;
    margin-top: 22px;
    margin-bottom: 8px;
}

table {
    border-collapse: collapse;
    margin-top: 8px;
    margin-bottom: 16px;
}

th, td {
    border: 1px solid #d4d4d4;
    padding: 5px 8px;
    font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
    font-size: 12px;
    vertical-align: middle;
}

th {
    background-color: #f7f7f7;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
    font-weight: 600;
    text-align: left;
}

th.vertical {
    height: 190px;
    white-space: nowrap;
    vertical-align: bottom;
    padding: 8px 6px;
    background-color: #f7f7f7;
    text-align: center;
}

th.vertical > div {
    writing-mode: vertical-rl;
    transform: rotate(180deg);
    margin: 0 auto;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
    font-weight: 600;
}

td.status-cell {
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
    font-size: 11px;
    font-weight: 600;
    white-space: nowrap;
}

td.status-square {
    min-width: 26px;
    width: 28px;
    padding: 4px;
}

td.EXPECTED_RESULT {
    background-color: #b7e4c7;
    color: #14532d;
}

td.SHOULD_HAVE_PASSED {
    background-color: #f28482;
    color: #7f1d1d;
}

td.SHOULD_HAVE_FAILED {
    background-color: #f6bd60;
    color: #78350f;
}

td.IMPLEMENTATION_PASS {
    background-color: #a8dadc;
    color: #1e3a5f;
}

td.IMPLEMENTATION_FAIL {
    background-color: #e9edc9;
    color: #4d5318;
}

td.CRASH {
    background-color: #2b2d42;
    color: #ffffff;
}

td.TIMEOUT {
    background-color: #cdb4db;
    color: #3b0764;
}

td.content-cell {
    max-width: 460px;
    word-break: break-all;
}

u {
    color: #9b2226;
    text-decoration: underline;
    font-weight: 600;
}
"""
}
