package tests

import jsonlite.pick
import jsonlite.shape
import jsonlite.toJsonString

/**
 * Sample runnable tests for `JsonBuilder.kt`:
 * - Building structured JSON maps with the `shape { ... }` DSL
 * - Combining dot paths, array index paths, and nested `shape` blocks
 */
fun main() = runJsonBuilderTests()

fun runJsonBuilderTests() {
    println("=== JsonBuilder Tests ===")

    // 1. Construct a complete payload with flat keys, dot paths, and list indices
    val order = shape {
        "orderId" to "ORD-1042"
        "customer.name" to "Nadia"
        "customer.tier" to "gold"
        "items[0].sku" to "KB-01"
        "items[0].qty" to 1
        "items[1].sku" to "MS-02"
        "items[1].qty" to 2
        "shipping" to shape {
            "express" to true
            "country" to "US"
        }
    }

    println("Built with shape { ... }:\n${order.toJsonString(pretty = true)}")

    // 2. Verify structure using query accessors
    check(order.pick("orderId") == "ORD-1042")
    check(order.pick("customer.name") == "Nadia")
    check(order.pick("items[*].sku") == listOf("KB-01", "MS-02"))
    check(order.pick("shipping.express") == true)
    check(order.pick("shipping.country") == "US")

    println("[PASS] JsonBuilder tests completed\n")
}
