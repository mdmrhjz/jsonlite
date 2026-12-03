# jsonlite Examples

Production-scale recipes demonstrating how `jsonlite` handles messy real-world JSON without boilerplate data classes. All examples are pure Kotlin Multiplatform (`commonMain`).

---

## 1. Real-Time E-Commerce Cart Sync & Financial Ledger (`NumberMode.EXACT` + `LCS` + `matchBy`)

**Problem:** A mobile client caches a shopping cart with exact decimal prices and 128-bit transaction IDs. The server returns an updated cart where a promo item was prepended, an item's quantity changed, and out-of-stock items were removed. We need:
1. Zero floating-point drift on currency values.
2. Minimal, human-readable change events (not a cascade of index-shifted diffs), even on large carts.
3. An atomic in-place patch that brings the client cache into exact parity with the server—or leaves it untouched on conflict.

```kotlin
val parseOpts = JsonParseOptions(numberMode = NumberMode.EXACT)

val clientCart = parseJsonObject(
    """
    {
      "cartId": 999999999999999999999999999104,
      "currency": "USD",
      "subtotal": 149.90,
      "items": [
        { "sku": "MOUSE-01", "name": "Wireless Mouse", "qty": 1, "unitPrice": 49.95 },
        { "sku": "KB-MECH",  "name": "Mechanical Keyboard", "qty": 1, "unitPrice": 99.95 },
        { "sku": "CABLE-02", "name": "USB-C Cable", "qty": 2, "unitPrice": 12.50 }
      ]
    }
    """.trimIndent(),
    parseOpts
)

val serverCart = parseJsonObject(
    """
    {
      "cartId": 999999999999999999999999999104,
      "currency": "USD",
      "subtotal": 199.90,
      "items": [
        { "sku": "PROMO-STICKER", "name": "Free Sticker Pack", "qty": 1, "unitPrice": 0.00 },
        { "sku": "KB-MECH", "name": "Mechanical Keyboard", "qty": 2, "unitPrice": 99.95 }
      ]
    }
    """.trimIndent(),
    parseOpts
)

// 1. Align line items by `sku` via linear-space Myers LCS so surviving items produce fine-grained field diffs
val diffs = clientCart.diff(
    serverCart,
    listMode = ListDiffMode.LCS,
    matchBy = { it["sku"] }
)

println("=== Cart Sync Audit Log ===")
for (d in diffs) {
    println("  [${d.kind}] ${d.path}: ${d.oldValue} -> ${d.newValue}")
}
// Output:
//   [CHANGED]  subtotal: 149.90 -> 199.90
//   [REMOVED]  items[0]: {sku=MOUSE-01, ...} -> null
//   [REMOVED]  items[2]: {sku=CABLE-02, ...} -> null
//   [INSERTED] items[0]: null -> {sku=PROMO-STICKER, ...}
//   [CHANGED]  items[1].qty: 1 -> 2

// 2. Patch the local cache atomically (all-or-nothing) and verify exact parity
val syncedCart = clientCart.deepCopy().applyDiff(diffs)
check(syncedCart == serverCart)

// 3. Exact decimal arithmetic with zero Double drift
val delta = syncedCart.num("subtotal")!! - clientCart.num("subtotal")!! // JsonNumber("50.00")
val exactCartId = syncedCart.num("cartId")?.raw                         // "999999999999999999999999999104"
println("Subtotal delta=$delta, cartId=$exactCartId")
```

---

## 2. Relational JSON Analytics: Joins, Filtering & Exact Revenue Rollups (`query` + `groupBy`)

**Problem:** A BFF endpoint receives raw `customers` and `orders` arrays in a single JSON payload. We need to:
1. Build a prioritized order feed joining customer metadata, filtering with `anyOf`/`allOf`, and sorting descending with nulls last.
2. Detect orphan orders whose `customerId` has no matching customer (`LEFT JOIN` anti-join).
3. Aggregate exact revenue per customer tier using `groupBy`, `having`, and lossless `sumExact`.

```kotlin
val payload = parseJsonObject(
    """
    {
      "customers": [
        { "id": 1, "name": "Ada",   "tier": "pro" },
        { "id": 2, "name": "Grace", "tier": "free" },
        { "id": 3, "name": "Linus", "tier": "pro" }
      ],
      "orders": [
        { "orderId": 101, "customerId": 1,  "amount": 19.95,  "status": "paid" },
        { "orderId": 102, "customerId": 1,  "amount": 0.05,   "status": "paid" },
        { "orderId": 103, "customerId": 2,  "amount": 50.00,  "status": "pending" },
        { "orderId": 104, "customerId": 99, "amount": null,   "status": "paid" },
        { "orderId": 105, "customerId": 3,  "amount": 100.00, "status": "refunded" }
      ]
    }
    """.trimIndent(),
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

// 1. Joined order feed with composable AND/OR filtering and clean projection
val activeFeed = payload.query("orders") {
    innerJoin(
        doc = payload,
        rightPath = "customers",
        onLeft = { it.int("customerId") },
        onRight = { it.int("id") },
        asKey = "customer"
    )
    anyOf {
        where { it.str("status") == "paid" }
        allOf {
            where { it.str("status") == "pending" }
            where { it.str("customer.tier") == "free" }
        }
    }
    orderByDesc { it.num("amount") }
    select {
        "id" alias "orderId"
        "buyer" alias "customer.name"
        "amount" alias "amount"
        "vip" toIfNotNull if (item.str("customer.tier") == "pro") true else null
    }
}

// 2. LEFT JOIN anti-join to find orphan orders
val orphanOrders = payload.query("orders") {
    leftJoin(
        doc = payload,
        rightPath = "customers",
        onLeft = { it.int("customerId") },
        onRight = { it.int("id") },
        asKey = "customer"
    )
    where { it.pick("customer") == null }
    select { "orphanOrderId" alias "orderId" }
}
// -> [{"orphanOrderId": 104}]

// 3. Revenue rollup by tier with lossless exact decimal totals
val revenueByTier = payload.groupBy("orders", { it.str("customer.tier") ?: "unknown" }) {
    innerJoin(
        doc = payload,
        rightPath = "customers",
        onLeft = { it.int("customerId") },
        onRight = { it.int("id") },
        asKey = "customer"
    )
    where { it.str("status") != "refunded" }
    having { it.count >= 1 }
    orderByDesc { it.sumExact("amount") }
    select {
        "tier" to group.key
        "orderCount" to group.count
        "totalExact" to group.sumExact("amount") // 19.95 + 0.05 = 20.00 (no float drift)
        "maxOrder" to group.maxOf { it.num("amount") }
    }
}

println(revenueByTier.toJsonString(pretty = true))
```

---

## 3. Handling Polymorphic & Root-Array Responses with `withJson` (`JsonScope`)

**Problem:** A legacy endpoint returns a JSON array (`[...]`) on success, a JSON object (`{"error": ...}`) on failure, or `null` when empty. Because `parseJsonAny` returns `Any?`, we want seamless path queries without polluting global IDE autocomplete on every `Any?` in the codebase.

```kotlin
fun inspectLegacyResponse(rawBody: String): String {
    val parsed: Any? = parseJsonAny(rawBody)

    return withJson {
        val errorMessage = parsed.str("error.message")
        if (errorMessage != null) {
            return@withJson "Error: $errorMessage"
        }

        val firstTitle = parsed.str("[0].title")
        val allIds = parsed.pick("[*].id")
        if (firstTitle != null) {
            "First='$firstTitle', ids=$allIds"
        } else {
            "Empty or unrecognized payload"
        }
    }
}

println(inspectLegacyResponse("""[{"id": 1, "title": "Launch"}, {"id": 2, "title": "Scale"}]"""))
// -> First='Launch', ids=[1, 2]

println(inspectLegacyResponse("""{"error": {"code": 429, "message": "Rate limit exceeded"}}"""))
// -> Error: Rate limit exceeded
```

---

## 4. Multi-Environment Kubernetes Config Merging & Drift Detection

**Problem:** Platform configs layer `base` -> `production` overrides, contain keys with literal dots and slashes (like `kubernetes.io/ingress.class`), and must be audited for drift against the live cluster state before applying.

```kotlin
val baseDeployment = shape {
    "apiVersion" to "apps/v1"
    "metadata.name" to "payments-api"
    """metadata.annotations."kubernetes.io/ingress.class"""" to "nginx"
    """metadata.annotations."prometheus.io/scrape"""" to "true"
    "spec.replicas" to 2
    "spec.containers[0]" to shape {
        "name" to "api"
        "image" to "registry.internal/payments:1.4.0"
        "env[0]" to shape { "name" to "LOG_LEVEL"; "value" to "INFO" }
        "env[1]" to shape { "name" to "TIMEOUT_MS"; "value" to "3000" }
    }
}

val prodOverride = shape {
    """metadata.annotations."kubernetes.io/ingress.class"""" to "alb"
    "spec.replicas" to 6
    "spec.containers[0].image" to "registry.internal/payments:1.5.0"
}

// 1. Iterative deep-merge base + prod without mutating either template
val desiredProd = baseDeployment.mergeWith(prodOverride)
desiredProd.putAt("spec.containers[0].env[0].value", "WARN")

// 2. Compare against what is currently running in the cluster
val liveCluster = desiredProd.deepCopy().apply {
    putAt("spec.replicas", 4) // Someone manually scaled replicas down!
    putAt("""metadata.annotations."manual.hotfix/by"""", "oncall-sre")
}

val drift = liveCluster.diff(desiredProd)
println("=== Cluster Drift Detected (${drift.size} changes) ===")
drift.forEach { d ->
    println("  [${d.kind}] ${d.path}: ${d.oldValue} -> ${d.newValue}")
}
// Dotted annotation keys are automatically quoted in diff paths:
//   [REMOVED] metadata.annotations."manual.hotfix/by": oncall-sre -> null
//   [CHANGED] spec.replicas: 4 -> 6

// 3. Reconcile live state atomically to match desiredProd
val reconciled = liveCluster.deepCopy().applyDiff(drift)
check(reconciled == desiredProd)
```

---

## 5. Observability Telemetry Auditing & PII Redaction Pipeline

**Problem:** A microservice gateway receives deeply nested telemetry payloads containing IP-keyed node stats, HTTP headers with dots/hyphens, and sensitive user fields. Before shipping the event to an external analytics sink, we want to:
1. Extract key metrics using wildcards, slices, and iterative `findAll`.
2. Strip or mask PII fields safely on a cloned payload.

```kotlin
val rawEvent = parseJsonObject(
    """
    {
      "traceId": "tr-99812a",
      "nodes": {
        "10.0.1.14": { "region": "eu-west", "latencyMs": 38, "status": 200 },
        "10.0.1.15": { "region": "eu-west", "latencyMs": 215, "status": 502, "error": "upstream_timeout" }
      },
      "request": {
        "headers": {
          "x-forwarded-for": "203.0.113.42",
          "authorization": "Bearer secret-jwt-token"
        },
        "user": {
          "id": "usr_882",
          "contact.email": "ada@example.com",
          "ssn": "000-00-0000"
        }
      },
      "hops": [
        { "service": "edge", "ms": 4 },
        { "service": "auth", "ms": 12 },
        { "service": "billing", "ms": 199, "error": "db_pool_exhausted" }
      ]
    }
    """.trimIndent()
)

// 1. Audit telemetry in one-liners
val errors      = rawEvent.findAll("error")                       // ["upstream_timeout", "db_pool_exhausted"]
val hopServices = rawEvent.pick("hops[*].service")                // ["edge", "auth", "billing"]
val lastTwoHops = rawEvent.pick("hops[-2..-1].ms")                // [12, 199]
val slowNodeMs  = rawEvent.int("""nodes."10.0.1.15".latencyMs""") // 215

println("Errors: $errors | Hops: $hopServices | Last 2 latencies: $lastTwoHops | Slow node: ${slowNodeMs}ms")

// 2. Clone and redact sensitive fields before forwarding
val sanitized = rawEvent.deepCopy().apply {
    removeAt("request.headers.authorization")
    removeAt("request.user.ssn")
    putAt("""request.user."contact.email"""", "[REDACTED]")
    putAt("sanitized", true)
}

check(rawEvent.str("request.user.ssn") == "000-00-0000") // Original untouched
check(sanitized.str("request.user.ssn") == null)
check(sanitized.str("""request.user["contact.email"]""") == "[REDACTED]")
```

---

## 6. Webhook Normalization & Reshaping (`pick` + `shape`)

**Problem:** A third-party payment webhook delivers a noisy, deeply nested payload. Instead of writing 6 intermediate `@Serializable` classes just to forward a clean internal event to your message bus, extract and reshape it directly.

```kotlin
val webhook = parseJsonObject(
    """
    {
      "id": "evt_1092",
      "type": "invoice.payment_succeeded",
      "data": {
        "object": {
          "customer": "cus_441",
          "customer_email": "grace@example.com",
          "amount_paid": 4900,
          "currency": "usd",
          "lines": {
            "data": [
              { "plan": { "id": "pro_monthly" }, "quantity": 3 },
              { "plan": { "id": "addon_sso" },   "quantity": 1 }
            ]
          }
        }
      }
    }
    """.trimIndent()
)

val internalEvent = shape {
    "eventId" to webhook.str("id")
    "kind" to "BILLING_PAID"
    "customer.id" to webhook.str("data.object.customer")
    "customer.email" to webhook.str("data.object.customer_email")
    "payment.cents" to webhook.int("data.object.amount_paid")
    "payment.currency" to webhook.str("data.object.currency")?.uppercase()
    "plans" to webhook.pick("data.object.lines.data[*].plan.id")
}

println(internalEvent.toJsonString(pretty = true))
```

---

## 7. Snapshot Testing & Golden-File Assertions

**Problem:** When an integration test fails on a large JSON response, `assertEquals(expected, actual)` dumps two massive strings and forces you to hunt for the difference. Use `diff()` to print only the exact paths that broke.

```kotlin
fun assertJsonMatches(expectedJson: String, actualJson: String) {
    val expected = parseJsonObject(expectedJson)
    val actual = parseJsonObject(actualJson)
    val diffs = expected.diff(actual, listMode = ListDiffMode.LCS)

    if (diffs.isNotEmpty()) {
        val report = diffs.joinToString("\n") { d ->
            "  [${d.kind}] ${d.path}: expected=${d.oldValue}, actual=${d.newValue}"
        }
        throw AssertionError("JSON mismatch (${diffs.size} differences):\n$report")
    }
}
```

---

## 8. Fused Lazy Streaming, Stream-to-Stream Joins & Zero-Copy Serialization (`JsonStream`)

**Problem:** A large JSON payload contains thousands of `customers` and `orders`. We want to filter `customers` lazily, join `orders` against that filtered stream, aggregate by customer name, and serialize directly to JSON—without allocating intermediate `List<JMMap>` buffers or deep-copying rows that get filtered out.

```kotlin
val db = parseJsonObject(
    """
    {
      "customers": [
        { "id": 1, "name": "Ada",   "tier": "pro" },
        { "id": 2, "name": "Grace", "tier": "free" },
        { "id": 3, "name": "Linus", "tier": "pro" }
      ],
      "orders": [
        { "id": 10, "cid": 1, "amount": 19.95, "status": "paid" },
        { "id": 11, "cid": 1, "amount": 0.05,  "status": "paid" },
        { "id": 12, "cid": 2, "amount": 50.00, "status": "paid" },
        { "id": 13, "cid": 3, "amount": 99.00, "status": "refunded" }
      ]
    }
    """.trimIndent(),
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

// 1. Lazy stream of pro customers (no list allocated)
val proCustomers = db.stream("customers") {
    where { it.str("tier") == "pro" }
}

// 2. Join orders against the lazy stream and group — still zero work done until a terminal runs
val summaryStream = db.stream("orders") {
    where { it.str("status") == "paid" }
    innerJoin(proCustomers, { it.int("cid") }, { it.int("id") }, "cust")
}.groupBy({ it.str("cust.name")!! }) {
    select {
        "name" to group.key
        "count" to group.count
        "total" to group.sumExact("amount")
    }
}

// 3. Stream directly to JSON text with zero intermediate List or deepCopy allocations
println(summaryStream.toJsonString())
// -> [{"name":"Ada","count":2,"total":20.00}]

// Or short-circuit on the first 2 matching rows across nested wildcards
val topPaid = db.stream("orders") {
    where { it.str("status") == "paid" }
    limit(2)
}.toList()
```

---

## 9. Lazy Tree Walking & Short-Circuiting Log Triage (`walk`, `findAllSeq`, `streamAll`)

**Problem:** A deeply nested diagnostic dump contains `logs` arrays scattered across dozens of services. We want to locate the first `"error"` entry (and its exact JSON path) and stop walking the tree immediately—without scanning the rest of the document or pre-computing paths for skipped nodes.

```kotlin
val dump = parseJsonObject(
    """
    {
      "services": {
        "auth.v2": {
          "logs": [
            { "level": "info",  "msg": "started" },
            { "level": "error", "msg": "token expired" },
            { "level": "error", "msg": "never reached" }
          ]
        },
        "billing": {
          "logs": [
            { "level": "error", "msg": "timeout" }
          ]
        }
      }
    }
    """.trimIndent()
)

// 1. Lazy DFS walk — `.path` is only formatted for the matched node
val firstErrNode = dump.walk().firstOrNull { it.key == "level" && it.value == "error" }
println("First error at: ${firstErrNode?.path}")
// -> services."auth.v2".logs[1].level

// 2. Fuse recursive key search (`streamAll`) with relational filtering + short-circuiting `limit(1)`
val firstErrEntry = dump.streamAll("logs") {
    where { it.str("level") == "error" }
    limit(1)
}.firstOrNull()
println("First error message: ${firstErrEntry?.str("msg")}")
// -> token expired

// 3. Lazy sequence of values for a key without building a full List
val firstMessage = dump.findAllSeq("msg").firstOrNull() // "started"
```