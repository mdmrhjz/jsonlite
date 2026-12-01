package tests

/**
 * Convenience entry point that executes every feature's sample test suite in order.
 */
fun main() {
    println("Running all JsonLite sample test suites...\n")
    runJsonParserTests()
    runJsonSerializerTests()
    runJsonQueryTests()
    runJsonMutateTests()
    runJsonBuilderTests()
    runJsonDiffTests()
    println("=== ALL JSONLITE TESTS PASSED ===")
}
