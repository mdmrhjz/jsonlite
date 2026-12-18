[README](../README.md) · [Getting Started](getting-started.md) · [Paths](paths.md) · [Mutation & Diff](mutation-and-diff.md) · [Streams & Joins](streams-and-joins.md) · [Numbers](numbers-and-equality.md) · **Recipes** · [Reference](reference.md)

# Recipes & Library Comparison

Practical, pure-KMP (`commonMain`) patterns for real-world schemaless JSON tasks, followed by a side-by-side comparison with Pure Kotlin, `kotlinx.serialization`, and Jackson.

### Jump To
- [1. Cart Sync & Exact Financial Ledger](#1-cart-sync--exact-financial-ledger)
- [2. Relational Analytics & Exact Revenue Rollups](#2-relational-analytics--exact-revenue-rollups)
- [3. Layered Config Merging & Drift Detection](#3-layered-config-merging--drift-detection)
- [4. Telemetry Auditing & PII Redaction](#4-telemetry-auditing--pii-redaction)
- [5. Webhook Normalization & Reshaping](#5-webhook-normalization--reshaping)
- [6. Polymorphic & Root-Array Payloads](#6-polymorphic--root-array-payloads)
- [7. Snapshot Testing with Structural Diffs](#7-snapshot-testing-with-structural-diffs)
- [8. Typed Domain Classes at the Boundaries](#8-typed-domain-classes-at-the-boundaries)
- [9. Dictionary-Shaped JSON Trees](#9-dictionary-shaped-json-trees)
- [Comparison vs. Other Libraries](#comparison-vs-other-libraries)

---

## 1. Cart Sync & Exact Financial Ledger

Preserve exact currency decimals and 128-bit IDs (`NumberMode.EXACT`), emit minimal field-level diffs (`ListDiffMode.LCS` + `matchBy`), and patch atomically:

```kotlin
val exact = JsonParseOptions(numberMode = NumberMode.EXACT)

val clientCart = Json.parseObject(
    """
    {
      "cartId": 999999999999999999999999999104,
      "subtotal": 149.90,
      "items": [
        { "sku": "MOUSE-01", "qty": 1, "unitPrice": 49.95 },
        { "sku": "KB-MECH",  "qty": 1, "unitPrice": 99.95 }
      ]
    }
    """.trimIndent(),
    exact
)

val serverCart = Json.parseObject(
    """
    {
      "cartId": 999999999999999999999999999104,
      "subtotal": 199.90,
      "items": [
        { "sku": "PROMO-01", "qty": 1, "unitPrice": 0.00 },
        { "sku": "KB-MECH",  "qty": 2, "unitPrice": 99.95 }
      ]
    }
    """.trimIndent(),
    exact
)

val diffs = clientCart.diff(serverCart, ListDiffMode.LCS) { it["sku"] }
// [CHANGED]  subtotal: 149.90 -> 199.90
// [REMOVED]  items[0]: {sku=MOUSE-01, ...} -> null
// [INSERTED] items[0]: null -> {sku=PROMO-01, ...}
// [CHANGED]  items[1].qty: 1 -> 2

val synced = clientCart.deepCopy().applyDiff(diffs)
check(synced == serverCart)

val delta = synced.num("subtotal")!! - clientCart.num("subtotal")!! // JsonNumber("50.00")
```

---

## 2. Relational Analytics & Exact Revenue Rollups

Join `orders` and `customers` with `innerJoin` / `leftJoin`, then group and aggregate using standard Kotlin plus `sumExact`:

```kotlin
val payload = Json.parseObject(
    """
    {
      "customers": [
        { "id": 1, "name": "Ada",   "tier": "pro" },
        { "id": 2, "name": "Grace", "tier": "free" }
      ],
      "orders": [
        { "orderId": 101, "customerId": 1,  "amount": 19.95, "status": "paid" },
        { "orderId": 102, "customerId": 1,  "amount": 0.05,  "status": "paid" },
        { "orderId": 103, "customerId": 2,  "amount": 50.00, "status": "paid" },
        { "orderId": 104, "customerId": 99, "amount": 12.00, "status": "paid" }
      ]
    }
    """.trimIndent(),
    JsonParseOptions(numberMode = NumberMode.EXACT)
)

val orders = payload.objList("orders")
val customers = payload.objList("customers")

// Exact revenue by tier (19.95 + 0.05 == 20.00, zero float drift)
val revenueByTier = orders
    .filter { it.str("status") == "paid" }
    .innerJoin(customers, leftPath = "customerId", rightPath = "id", asKey = "customer")
    .groupBy { it.str("customer.tier") ?: "unknown" }
    .map { (tier, rows) ->
        buildJsonObject {
            "tier" set tier
            "count" set rows.size
            "total" set rows.sumExact("amount")
        }
    }
    .sortedByDescending { it.num("total") }

// Anti-join: find orders with no matching customer
val orphanIds = orders
    .leftJoin(customers, leftPath = "customerId", rightPath = "id", asKey = "customer")
    .filter { it["customer"] == null }
    .mapNotNull { it.int("orderId") } // [104]
```

> **Tip:** When grouping on untyped mixed-numeric fields (`1`, `1L`, `1.0`, `JsonNumber("1.00")`), group by `Json.key(it["customerId"])`.

---

## 3. Layered Config Merging & Drift Detection

Layer environment manifests with dotted/slashed annotation keys and reconcile live drift atomically:

```kotlin
val base = buildJsonObject {
    "metadata.name" set "payments-api"
    """metadata.annotations."kubernetes.io/ingress.class"""" set "nginx"
    """metadata.annotations."prometheus.io/scrape"""" set "true"
    "spec.replicas" set 2
}

val prodOverride = buildJsonObject {
    """metadata.annotations."kubernetes.io/ingress.class"""" set "alb"
    """metadata.annotations."prometheus.io/scrape"""" set null // ignored below
    "spec.replicas" set 6
}

val desired = base.mergeWith(prodOverride, ignoreNulls = true)

val live = desired.deepCopy().apply {
    putAt("spec.replicas", 4)
    putAt("""metadata.annotations."manual.hotfix/by"""", "oncall-sre")
}

val drift = live.diff(desired)
val reconciled = live.deepCopy().applyDiff(drift)
check(reconciled == desired)
```

---

## 4. Telemetry Auditing & PII Redaction

Extract diagnostics with lazy tree walking and redact sensitive fields on an isolated copy:

```kotlin
val rawEvent = Json.parseObject(
    """
    {
      "nodes": { "10.0.1.15": { "latencyMs": 215, "error": "upstream_timeout" } },
      "request": {
        "headers": { "authorization": "Bearer secret-jwt" },
        "user": { "contact.email": "ada@example.com", "ssn": "000-00-0000" }
      },
      "hops": [
        { "service": "edge", "ms": 4 },
        { "service": "billing", "ms": 199, "error": "db_pool_exhausted" }
      ]
    }
    """.trimIndent()
)

val firstError = rawEvent.walk().firstOrNull { it.key == "error" } // stops on first match
val allErrors  = rawEvent.findAll("error")                         // ["upstream_timeout", "db_pool_exhausted"]
val slowMs     = rawEvent.int("""nodes."10.0.1.15".latencyMs""")  // 215

val sanitized = rawEvent.deepCopy().apply {
    removeAt("request.headers.authorization")
    removeAt("request.user.ssn")
    putAt("""request.user."contact.email"""", "[REDACTED]")
}
```

---

## 5. Webhook Normalization & Reshaping

Flatten a verbose third-party webhook into a clean internal event with `buildJsonObject(deepCopy = true)` so nested lists never alias the original payload:

```kotlin
val internalEvent = buildJsonObject(deepCopy = true) {
    "eventId" set webhook.str("id")
    "kind" set "BILLING_PAID"
    "customer.id" set webhook.str("data.object.customer")
    "payment.cents" set webhook.int("data.object.amount_paid")
    "payment.coupon" setIfNotNull webhook.str("data.object.discount.coupon.id")
    "plans" set webhook.list("data.object.lines.data[*].plan.id")
}
```

---

## 6. Polymorphic & Root-Array Payloads

Use `Json.parseAny` + `withJson { ... }` when an endpoint returns either an error object or a root array:

```kotlin
fun inspectResponse(rawBody: String): String {
    val parsed: Any? = Json.parseAny(rawBody)
    return withJson {
        parsed.str("error.message")?.let { return@withJson "Error: $it" }
        val firstTitle = parsed.str("[0].title") ?: return@withJson "Empty"
        "First='$firstTitle', ids=${parsed.pick("[*].id")}"
    }
}
```

---

## 7. Snapshot Testing with Structural Diffs

Pinpoint exact path differences in failing integration tests instead of dumping full JSON strings:

```kotlin
fun assertJsonMatches(expectedJson: String, actualJson: String) {
    val diffs = Json.parseObject(expectedJson)
        .diff(Json.parseObject(actualJson), ListDiffMode.LCS)
    if (diffs.isNotEmpty()) {
        val report = diffs.joinToString("\n") { d ->
            "  [${d.kind}] ${d.path}: expected=${d.oldValue}, actual=${d.newValue}"
        }
        throw AssertionError("JSON mismatch (${diffs.size} differences):\n$report")
    }
}
```

---

## 8. Typed Domain Classes at the Boundaries

Because `jsonlite` uses zero reflection, placing a `data class` directly inside a `JMap` treats it as an opaque leaf (`diff` reports whole-object replacement and `stringify` falls back to `toString()` by default, or throws `JsonSerializeException` under `JsonSerializeOptions(strictTypes = true)`). Keep JSON pipelines as plain `JMap`s and write tiny Kotlin extension mappers at your boundaries:

```kotlin
data class Endpoint(val host: String, val port: Int)
data class ServiceNode(val id: String, val endpoint: Endpoint, val weight: Int)

fun Endpoint.toJson(): JMMap = buildJsonObject { "host" set host; "port" set port }
fun JMap.toEndpoint(): Endpoint? = Endpoint(
    host = str("host") ?: return null,
    port = int("port") ?: return null
)

fun ServiceNode.toJson(): JMMap = buildJsonObject {
    "id" set id
    "endpoint" set endpoint.toJson()
    "weight" set weight
}
fun JMap.toServiceNode(): ServiceNode? = ServiceNode(
    id = str("id") ?: return null,
    endpoint = obj("endpoint")?.toEndpoint() ?: return null,
    weight = int("weight") ?: return null
)

// Decode lazily at the boundary (skipping malformed items) and index by Endpoint
val routingTable: Map<Endpoint, ServiceNode> = received.objList("nodes").asSequence()
    .mapNotNull { it.toServiceNode() }
    .associateBy { it.endpoint }
```

---

## 9. Dictionary-Shaped JSON Trees

Navigate keyed JSON dictionaries (service manifests, Firebase exports, i18n bundles) with `objMap`, `strMap`, and `numMap` without manual casting:

```kotlin
val quotas = manifest.objMap("quotas")
for ((serviceName, service) in manifest.objMap("services")) {
    val maxRps = quotas[serviceName]?.int("maxRps") ?: 0
    for ((envKey, envVal) in service.strMap("env")) {
        println("$serviceName [maxRps=$maxRps] $envKey=$envVal")
    }
}

val totalCost = manifest.numMap("monthlyCostUsd").values.sum()

// Fail fast if any entry has the wrong type
val rawEnv = manifest.obj("services.auth.env") ?: error("Missing env")
require(rawEnv.strMap().size == rawEnv.size) { "Non-string entry in services.auth.env" }
```

---

## Comparison vs. Other Libraries

`jsonlite` targets **dynamic, schemaless, and evolving JSON**. For fixed static contracts, `@Serializable` DTOs in `kotlinx.serialization` or Jackson data-binding remain the best fit.

### Feature Matrix

| Capability                                 | Pure Kotlin (`Map`/`List`) |  `kotlinx.serialization`   |   Jackson (`JsonNode`)    |  `jsonlite`  |
|:-------------------------------------------|:--------------------------:|:--------------------------:|:-------------------------:|:------------:|
| **Kotlin Multiplatform (`commonMain`)**    |            Yes             |            Yes             |         JVM only          |   **Yes**    |
| **Zero dependencies / no plugin**          |            Yes             |  Gradle plugin + runtime   |       Multiple JARs       |   **Yes**    |
| **Plain `Map` / `List` / `Sequence`**      |            Yes             | No (`JsonObject` wrappers) | No (`JsonNode` wrappers)  |   **Yes**    |
| **Quoted paths, slices & wildcards**       |           Manual           |           Manual           |  Partial (JSON Pointer)   | **Built-in** |
| **Direct UTF-8 byte & 4 KB streaming I/O** |           Manual           |          Partial           |        JVM streams        | **Built-in** |
| **Cycle-safe `deepCopy` & `mergeWith`**    |           Manual           |           Manual           | Partial (`deepCopy` only) | **Built-in** |
| **KMP exact decimals (`JsonNumber`)**      |             No             |             No             |   JVM `BigDecimal` only   | **Built-in** |
| **Lazy `Sequence` joins & tree `walk()`**  |           Manual           |             No             |            No             | **Built-in** |
| **Myers LCS `diff` & atomic `applyDiff`**  |           Manual           |             No             |     Separate library      | **Built-in** |
| **Static DTO codegen / schemas**           |             No             |        **Best fit**        |       **Best fit**        | Out of scope |

<details>
<summary><strong>Side-by-side snippet: extracting dotted keys & wildcards</strong></summary>

```kotlin
// Pure Kotlin
val hosts = doc["hosts"] as? Map<*, *>
val port  = ((hosts?.get("192.168.1.1") as? Map<*, *>)?.get("port") as? Number)?.toInt()
val names = (doc["users"] as? List<*>).orEmpty()
    .mapNotNull { (it as? Map<*, *>)?.get("first.name") as? String }

// kotlinx.serialization (JsonElement)
val root  = Json.parseToJsonElement(raw).jsonObject
val port2 = root["hosts"]?.jsonObject?.get("192.168.1.1")?.jsonObject?.get("port")?.jsonPrimitive?.intOrNull
val names2 = root["users"]?.jsonArray?.mapNotNull { it.jsonObject["first.name"]?.jsonPrimitive?.contentOrNull }.orEmpty()

// jsonlite
val parsed = Json.parseObject(raw)
val port3  = parsed.int("""hosts."192.168.1.1".port""")
val names3 = parsed.pick("""users[*]."first.name"""")
```

</details>
