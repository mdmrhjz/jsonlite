package tests

import jsonlite.pick
import jsonlite.shape
import jsonlite.toJsonString

/**
 * Sample runnable tests for `JsonBuilder.kt`:
 * - Building structured JSON maps with `shape { ... }`, including dotted/quoted keys and arrays
 */
fun main() = runJsonBuilderTests()

fun runJsonBuilderTests() {
    println("=== JsonBuilder Tests ===")

    val config = shape {
        "service" to "gateway"
        """routes."/api/v1.0".timeoutMs""" to 3000
        "routes['/api/v1.0'].methods[0]" to "GET"
        "routes['/api/v1.0'].methods[1]" to "POST"
        "tls" to shape {
            "enabled" to true
            "min.version" to "1.3"
        }
    }

    println("Built with shape { ... }:\n${config.toJsonString(pretty = true)}")

    check(config.pick("""routes."/api/v1.0".timeoutMs""") == 3000)
    check(config.pick("""routes["/api/v1.0"].methods""") == listOf("GET", "POST"))
    check(config.pick("tls.min.version") == "1.3") // nested maps created by unquoted dot
    // Wait: let's also demonstrate literal dotted key inside nested shape:
    val literalDotted = shape {
        "tls.\"min.version\"" to "1.3"
    }
    println("Literal dotted key: ${literalDotted.toJsonString()}")
    check(literalDotted.pick("""tls["min.version"]""") == "1.3")

    println("[PASS] JsonBuilder tests completed\n")
}
