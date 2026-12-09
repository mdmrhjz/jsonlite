[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · **Examples** · [Comparison](COMPARISON.md)

# jsonlite Examples

Production-grade recipes showing how `jsonlite` pairs schemaless JSON operations with idiomatic Kotlin standard library collections (`filter`, `map`, `groupBy`, `sortedByDescending`, and `Sequence`). Every example is pure Kotlin Multiplatform (`commonMain`).

### Recipes
1. [E-Commerce Cart Sync & Financial Ledger](#1-real-time-e-commerce-cart-sync--financial-ledger-numbermodeexact--myers-lcs--matchby)
2. [Relational JSON Analytics & Exact Revenue Rollups](#2-relational-json-analytics-fluent-joins-stdlib-grouping--exact-revenue-rollups)
3. [Polymorphic & Root-Array Responses (`withJson`)](#3-handling-polymorphic--root-array-responses-jsonparseany--withjson)
4. [Kubernetes Config Merging & Drift Detection](#4-multi-environment-kubernetes-config-merging--drift-detection)
5. [Observability Telemetry Auditing & PII Redaction](#5-observability-telemetry-auditing--pii-redaction-pipeline)
6. [Webhook Normalization & Reshaping (`shape`)](#6-webhook-normalization--reshaping-list--shapedeepcopy--true)
7. [Snapshot Testing & Golden-File Assertions](#7-snapshot-testing--golden-file-assertions)
8. [High-Throughput Lazy Pipelines & Streaming Serialization](#8-high-throughput-lazy-pipelines-joins--streaming-serialization-objs--sequence)
9. [Lazy Tree Walking & Short-Circuiting Log Triage](#9-lazy-tree-walking--short-circuiting-log-triage-walk-findallseq-objs)
10. [Typed Domain Classes at the Boundaries (`obj` + Extension Mappers)](#10-working-with-typed-domain-classes-at-the-boundaries-obj--extension-mappers)
11. [Dictionary-Shaped JSON Trees & Sibling Lookups (`objMap`, `strMap`, `numMap`)](#11-dictionary-shaped-json-trees--sibling-lookups-objmap-strmap-nummap)

---

## 1. Real-Time E-Commerce Cart Sync & Financial Ledger (`NumberMode.EXACT` + Myers `LCS` + `matchBy`)

**Scenario:** A mobile client caches a shopping cart with exact decimal prices and 128-bit transaction IDs. The server returns an updated cart where a promo item was prepended, an item's quantity changed, and out-of-stock items were removed.

**Goals:**
1. Preserve exact currency precision and 128-bit integers with zero `Double` drift.
2. Emit minimal, field-level change events instead of cascading index-shifted diffs.
3. Patch the local cache atomically (all-or-nothing) to match the server state.

```kotlin
val exactOpts = JsonParseOptions(numberMode = NumberMode.EXACT)

val clientCart = Json.parseObject(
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
    exactOpts
)

val serverCart = Json.parseObject(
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
    exactOpts
)

// 1. Align line items by `sku` via linear-space Myers LCS for minimal diffs at any cart size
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

// 2. Apply the patch atomically (staged on a working copy before commit)
val syncedCart = clientCart.deepCopy().applyDiff(diffs)
check(syncedCart == serverCart)

// 3. Exact decimal arithmetic with zero floating-point drift
val delta = syncedCart.num("subtotal")!! - clientCart.num("subtotal")!! // JsonNumber("50.00")
val exactCartId = syncedCart.num("cartId")?.raw                         // "999999999999999999999999999104"
println("Subtotal delta=$delta, cartId=$exactCartId")
```

---

## 2. Relational JSON Analytics: Fluent Joins, Stdlib Grouping & Exact Revenue Rollups

**Scenario:** A backend-for-frontend (BFF) endpoint receives raw `customers` and `orders` arrays in one payload.

**Goals:**
1. Build a prioritized order feed joining customer metadata, filtering with standard Kotlin, and sorting descending with nulls last.
2. Detect orphan orders whose `customerId` has no matching customer (`leftJoin` anti-join).
3. Roll up exact decimal revenue per customer tier using Kotlin's `groupBy` and `sumExact`.

```kotlin
val payload = Json.parseObject(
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

val customers = payload.objs("customers")
val orders = payload.objs("orders")

// 1. Joined order feed using fluent innerJoin + standard Kotlin filter / sortedByDescending / shape
val activeFeed = orders
    .innerJoin(customers, leftPath = "customerId", rightPath = "id", asKey = "customer")
    .filter {
        it.str("status") == "paid" ||
                (it.str("status") == "pending" && it.str("customer.tier") == "free")
    }
    .sortedByDescending { it.num("amount") }
    .map { order ->
        shape(deepCopy = true) {
            "id" to order.int("orderId")
            "buyer" to order.str("customer.name")
            "amount" to order.num("amount")
            "vip" toIfNotNull if (order.str("customer.tier") == "pro") true else null
        }
    }

// 2. Anti-join via leftJoin to find orphan orders
val orphanOrders = orders
    .leftJoin(customers, leftPath = "customerId", rightPath = "id", asKey = "customer")
    .filter { it["customer"] == null }
    .map { order -> shape { "orphanOrderId" to order.int("orderId") } }
// -> [{"orphanOrderId": 104}]

// 3. Exact revenue rollup by tier (19.95 + 0.05 == 20.00 with zero float drift)
// Tip: when grouping by untyped numeric fields (where 1, 1L, 1.0, JsonNumber("1.00") may mix),
// use `groupBy { Json.key(it["customerId"]) }` so numerically equal values share the same bucket.
val revenueByTier = orders
    .filter { it.str("status") != "refunded" }
    .innerJoin(customers, leftPath = "customerId", rightPath = "id", asKey = "customer")
    .groupBy { it.str("customer.tier") ?: "unknown" }
    .map { (tier, rows) ->
        shape {
            "tier" to tier
            "orderCount" to rows.size
            "totalExact" to rows.sumExact("amount")
            "maxOrder" to rows.mapNotNull { it.num("amount") }.maxOrNull()
        }
    }
    .sortedByDescending { it.num("totalExact") }

println(revenueByTier.toJsonString(pretty = true))
```

---

## 3. Handling Polymorphic & Root-Array Responses (`Json.parseAny` + `withJson`)

**Scenario:** A legacy endpoint returns a JSON array (`[...]`) on success, an error object (`{"error": ...}`) on failure, or `null` when empty. Because `Json.parseAny` returns `Any?`, we opt into `withJson { ... }` locally without polluting global IDE autocomplete.

```kotlin
fun inspectLegacyResponse(rawBody: String): String {
    val parsed: Any? = Json.parseAny(rawBody)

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

**Scenario:** Platform manifests layer `base` and `production` overrides, use annotation keys containing dots and slashes (such as `kubernetes.io/ingress.class`), and must be audited for live cluster drift before reconciliation.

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
    """metadata.annotations."prometheus.io/scrape"""" to null // ignored below when ignoreNulls = true
    "spec.replicas" to 6
    "spec.containers[0].image" to "registry.internal/payments:1.5.0"
}

// 1. Iterative deep override merge: ignoreNulls = true keeps base values when override has null
//    and strips null keys from newly added nested maps (pass deepCopy = false for fast shallow branch cloning)
val desiredProd = baseDeployment.mergeWith(prodOverride, ignoreNulls = true)
desiredProd.putAt("spec.containers[0].env[0].value", "WARN")

// 2. Compare live cluster state against desired manifest
val liveCluster = desiredProd.deepCopy().apply {
    putAt("spec.replicas", 4) // Manual hotfix drift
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

**Scenario:** A microservice gateway receives deeply nested telemetry events with IP-keyed node metrics, hyphenated HTTP headers, and sensitive user PII. Before forwarding to an analytics sink, we extract summary metrics and redact PII on an isolated clone.

```kotlin
val rawEvent = Json.parseObject(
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

## 6. Webhook Normalization & Reshaping (`list` + `shape(deepCopy = true)`)

**Scenario:** A third-party payment webhook delivers a verbose, deeply nested payload. Instead of maintaining 6 intermediate `@Serializable` DTOs just to publish a clean internal event, extract and reshape it directly with `shape(deepCopy = true)` so nested lists/maps never alias the original webhook.

```kotlin
val webhook = Json.parseObject(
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

val internalEvent = shape(deepCopy = true) {
    "eventId" to webhook.str("id")
    "kind" to "BILLING_PAID"
    "customer.id" to webhook.str("data.object.customer")
    "customer.email" to webhook.str("data.object.customer_email")
    "payment.cents" to webhook.int("data.object.amount_paid")
    "payment.currency" to webhook.str("data.object.currency")?.uppercase()
    "payment.coupon" toIfNotNull webhook.str("data.object.discount.coupon.id")
    "plans" to webhook.list("data.object.lines.data[*].plan.id")
}

println(internalEvent.toJsonString(pretty = true))
```

---

## 7. Snapshot Testing & Golden-File Assertions

**Scenario:** When an integration test fails on a large JSON response, `assertEquals(expected, actual)` dumps two massive strings and forces manual inspection. Use `diff` with `ListDiffMode.LCS` to pinpoint only the paths that changed.

```kotlin
fun assertJsonMatches(expectedJson: String, actualJson: String) {
    val expected = Json.parseObject(expectedJson)
    val actual = Json.parseObject(actualJson)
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

## 8. High-Throughput Lazy Pipelines, Joins & Streaming Serialization (`objs` + `Sequence`)

**Scenario:** A large payload contains thousands of `customers` and `orders`. We want to filter `customers` lazily, join `orders` against that filtered `Sequence`, and serialize or short-circuit with `.take(n)`—without allocating intermediate `List` buffers or deep-copying filtered-out rows.

```kotlin
val db = Json.parseObject(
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

// 1. Lazy Sequence of pro customers (zero intermediate list copied)
val proCustomers = db.objs("customers").asSequence()
    .filter { it.str("tier") == "pro" }

// 2. Lazy join (JoinedRowView overlays) — nothing runs until a terminal executes
val proPaidOrders = db.objs("orders").asSequence()
    .filter { it.str("status") == "paid" }
    .innerJoin(proCustomers, leftPath = "cid", rightPath = "id", asKey = "cust")

// 3. Stream directly to JSON text without allocating a List or deep-copying rows
println(proPaidOrders.take(2).toJsonString())

// 4. Or aggregate into exact totals per customer
val summaryJson = proPaidOrders
    .groupBy { it.str("cust.name")!! }
    .map { (name, rows) ->
        shape {
            "name" to name
            "count" to rows.size
            "total" to rows.sumExact("amount")
        }
    }
    .toJsonString()
// -> [{"name":"Ada","count":2,"total":20.00}]
```

---

## 9. Lazy Tree Walking & Short-Circuiting Log Triage (`walk`, `findAllSeq`, `objs`)

**Scenario:** A deeply nested diagnostic dump contains `logs` arrays scattered across dozens of services. We want to find the first `"error"` entry—and its exact JSON path—and stop walking immediately without scanning the rest of the tree or allocating paths for skipped nodes.

```kotlin
val dump = Json.parseObject(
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

// 1. Lazy DFS walk — `.path` is formatted on demand only for the matched node
//    (iterates live without snapshotting; materialize via `.toList()` before mutating the document)
val firstErrNode = dump.walk().firstOrNull { it.key == "level" && it.value == "error" }
println("First error at: ${firstErrNode?.path}")
// -> services."auth.v2".logs[1].level

// 2. Compose lazy `findAllSeq` with `withJson` and standard Sequence operators to short-circuit on match #1
val firstErrEntry = withJson {
    dump.findAllSeq("logs")
        .flatMap { it.objs().asSequence() }
        .firstOrNull { it.str("level") == "error" }
}
println("First error message: ${firstErrEntry?.str("msg")}")
// -> token expired

// 3. Flatten across nested arrays lazily with `flatMap` — stops before visiting untouched branches
val org = Json.parseObject(
    """{"depts":[{"employees":[{"id":1,"lead":false},{"id":2,"lead":true}]},{"employees":[{"id":3,"lead":true},{"id":4,"lead":true}]}]}"""
)
val firstTwoLeads = org.objs("depts").asSequence()
    .flatMap { it.objs("employees").asSequence() }
    .filter { it.bool("lead") == true }
    .take(2)
    .map { it.int("id") }
    .toList()
// -> [2, 3] (employee 4 is never visited)
```

---

## 10. Working with Typed Domain Classes at the Boundaries (`obj` + Extension Mappers)

**Scenario:** A service discovery registry keeps typed Kotlin objects (`Endpoint`, `ServiceNode`) in memory for fast `Map<Endpoint, ServiceNode>` routing lookups, while syncing cluster snapshots, layering overrides, and auditing field-level drift over JSON.

Because `jsonlite` uses zero reflection, placing a `data class` directly inside a `JMap` treats it as an opaque leaf (`diff` reports whole-object replacement and `Json.stringify` falls back to `toString()`). Keep intermediate documents as plain `JMap`s and write small Kotlin extension mappers at the boundaries—giving you full control over laziness, validation, and messy inputs with zero framework boilerplate.

```kotlin
data class Endpoint(val host: String, val port: Int)
data class ServiceNode(val id: String, val endpoint: Endpoint, val region: String, val weight: Int)

// 1. Define boundary mappers once as plain Kotlin extensions
fun Endpoint.toJson(): JMMap = shape {
    "host" to host
    "port" to port
}

fun JMap.toEndpoint(): Endpoint? = Endpoint(
    host = str("host") ?: return null,
    port = int("port") ?: return null
)

fun ServiceNode.toJson(): JMMap = shape {
    "id" to id
    "endpoint" to endpoint.toJson()
    "region" to region
    "weight" to weight
}

fun JMap.toServiceNode(): ServiceNode? = ServiceNode(
    id = str("id") ?: return null,
    endpoint = obj("endpoint")?.toEndpoint() ?: return null, // obj() avoids unchecked `pick(...) as? JMap`
    region = str("region") ?: return null,
    weight = int("weight") ?: return null
)

// 2. Enter jsonlite as pure JMaps to unlock field-level Myers LCS diff, atomic patch & mergeWith
val currentCluster = shape {
    "service" to "checkout-api"
    "nodes" to listOf(
        ServiceNode("n1", Endpoint("10.0.1.10", 8080), "us-east-1", weight = 50),
        ServiceNode("n2", Endpoint("10.0.1.11", 8080), "us-east-1", weight = 50)
    ).map { it.toJson() }
}

val targetCluster = shape {
    "service" to "checkout-api"
    "nodes" to listOf(
        ServiceNode("n1", Endpoint("10.0.1.10", 8443), "us-east-1", weight = 70), // port & weight changed
        ServiceNode("n2", Endpoint("10.0.1.11", 8080), "us-east-1", weight = 50),
        ServiceNode("n3", Endpoint("10.0.2.15", 8443), "eu-west-1", weight = 30)  // new node added
    ).map { it.toJson() }
}

val diffs = currentCluster.diff(targetCluster, listMode = ListDiffMode.LCS, matchBy = { it["id"] })
// -> [INSERTED] nodes[2]: null -> {id=n3, endpoint={host=10.0.2.15, port=8443}, region=eu-west-1, weight=30}
// -> [CHANGED]  nodes[0].endpoint.port: 8080 -> 8443
// -> [CHANGED]  nodes[0].weight: 50 -> 70

val syncedJson = currentCluster.deepCopy().applyDiff(diffs).toJsonString()
val received = Json.parseObject(syncedJson)

// 3. Map back to typed objects—and typed-key Map<Endpoint, ServiceNode>—at the boundary
val updatedEndpoint: Endpoint? = received.obj("nodes[0].endpoint")?.toEndpoint()
// -> Endpoint(host="10.0.1.10", port=8443)

// Lazy decode skipping malformed entries, then index by Endpoint key
val routingTable: Map<Endpoint, ServiceNode> = received.objs("nodes")
    .asSequence()
    .mapNotNull { it.toServiceNode() }
    .associateBy { it.endpoint }

val primaryNode: ServiceNode? = routingTable[Endpoint("10.0.1.10", 8443)]
// -> ServiceNode(id="n1", endpoint=Endpoint(host="10.0.1.10", port=8443), region="us-east-1", weight=70)

// Or fail fast when strict schema validation is required:
val strictNodes: List<ServiceNode> = received.objs("nodes").map { node ->
    node.toServiceNode() ?: error("Malformed service node: ${node.toJsonString()}")
}

// 4. Optional local helper when an upstream sends stringified ports (e.g., "port": "8443")
//    while keeping jsonlite's core `int()` strict and fast
private fun JMap.intOrString(path: String): Int? =
    int(path) ?: str(path)?.trim()?.toIntOrNull()

fun JMap.toEndpointLenient(): Endpoint? = Endpoint(
    host = str("host") ?: return null,
    port = intOrString("port") ?: return null
)
```

---

## 11. Dictionary-Shaped JSON Trees & Sibling Lookups (`objMap`, `strMap`, `numMap`)

**Scenario:** Service manifests, Firebase/Realtime DB exports, and localization (i18n) bundles commonly encode collections as keyed objects (`{"services": {"auth": {"env": {"LOG_LEVEL": "INFO"}}}}`) rather than JSON arrays. Using `objMap`, `strMap`, and `numMap` eliminates manual `as? JMap` and `as? String` casts while preserving $O(1)$ key lookups across sibling dictionaries and lazy `Sequence` streaming.

```kotlin
val manifest = Json.parseObject(
    """
    {
      "services": {
        "auth": {
          "region": "us-east-1",
          "env": {
            "LOG_LEVEL": "INFO",
            "JWT_ISSUER": "https://auth.example.com"
          }
        },
        "billing": {
          "region": "eu-west-1",
          "env": {
            "LOG_LEVEL": "WARN"
          }
        }
      },
      "quotas": {
        "auth":    { "maxRps": 1200 },
        "billing": { "maxRps": 400 }
      },
      "monthlyCostUsd": {
        "auth": 19.95,
        "billing": 30.05
      }
    }
    """.trimIndent(),
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

// 1. Nested dictionary traversal + O(1) sibling lookup
val quotas = manifest.objMap("quotas")
for ((serviceName, service) in manifest.objMap("services")) {
    val maxRps = quotas[serviceName]?.int("maxRps") ?: 0
    for ((envKey, envVal) in service.strMap("env")) {
        println("$serviceName [maxRps=$maxRps] $envKey=$envVal")
    }
}

// 2. Lazy streaming across nested dictionaries with early short-circuit
val preview = manifest.objMap("services").asSequence()
    .flatMap { (serviceName, service) ->
        service.strMap("env").asSequence()
            .map { (k, v) -> "$serviceName:$k=$v" }
    }
    .take(2)
    .toList()

// 3. Exact numeric dictionary totals via numMap + JsonNumber.sum()
val totalCost = manifest.numMap("monthlyCostUsd").values.sum() // JsonNumber("50.00")
check(totalCost.numericallyEquals(JsonNumber("50")))

// 4. Strict all-fields validation when malformed entries must fail fast
val rawEnv = manifest.obj("services.auth.env") ?: error("Missing env")
val typedEnv = rawEnv.strMap()
require(typedEnv.size == rawEnv.size) {
    val badKey = rawEnv.keys.first { it !in typedEnv }
    "Expected String at services.auth.env.$badKey, got ${rawEnv[badKey]}"
}
```

---

[README](../README.md) · [Quick Start](QUICK_START.md) · [Path Syntax](PATH_SYNTAX.md) · [Numbers & Equality](NUMBERS_AND_EQUALITY.md) · [Mutation & Diff](MUTATION_AND_DIFF.md) · [Joins & Streams](JOINS_AND_STREAMS.md) · [API Reference](API_REFERENCE.md) · **Examples** · [Comparison](COMPARISON.md)
