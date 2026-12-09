package jsonlite.benchmark

import jsonlite.shape
import jsonlite.toJsonString
import java.io.File

data class BenchPayloads(
    val tinyJson: String,
    val tinyBytes: ByteArray,
    val mediumJson: String,
    val mediumBytes: ByteArray,
    val utf8Json: String,
    val utf8Bytes: ByteArray,
    val largeJson: String,
    val largeBytes: ByteArray,
    val joinJson: String
)

object PayloadGenerator {
    fun loadOrGenerate(dataDir: File?): BenchPayloads {
        if (dataDir == null) return generate()
        dataDir.mkdirs()
        val fTiny = File(dataDir, "tiny.json")
        val fMedium = File(dataDir, "medium.json")
        val fUtf8 = File(dataDir, "utf8.json")
        val fLarge = File(dataDir, "telemetry.json")
        val fJoin = File(dataDir, "orders.json")

        if (fTiny.exists() && fMedium.exists() && fUtf8.exists() && fLarge.exists() && fJoin.exists()) {
            val tiny = fTiny.readText(Charsets.UTF_8)
            val medium = fMedium.readText(Charsets.UTF_8)
            val utf8 = fUtf8.readText(Charsets.UTF_8)
            val large = fLarge.readText(Charsets.UTF_8)
            val join = fJoin.readText(Charsets.UTF_8)
            return BenchPayloads(
                tinyJson = tiny,
                tinyBytes = tiny.toByteArray(Charsets.UTF_8),
                mediumJson = medium,
                mediumBytes = medium.toByteArray(Charsets.UTF_8),
                utf8Json = utf8,
                utf8Bytes = utf8.toByteArray(Charsets.UTF_8),
                largeJson = large,
                largeBytes = large.toByteArray(Charsets.UTF_8),
                joinJson = join
            )
        }

        return generate().also { p ->
            fTiny.writeText(p.tinyJson, Charsets.UTF_8)
            fMedium.writeText(p.mediumJson, Charsets.UTF_8)
            fUtf8.writeText(p.utf8Json, Charsets.UTF_8)
            fLarge.writeText(p.largeJson, Charsets.UTF_8)
            fJoin.writeText(p.joinJson, Charsets.UTF_8)
        }
    }

    fun generate(): BenchPayloads {
        // ---------------------------------------------------------------------
        // 1. TINY (~170 B): Flat REST / webhook / microservice RPC object
        //    Exposes fixed per-call setup costs (caches, ancestor arrays, stacks).
        // ---------------------------------------------------------------------
        val tinyDoc = shape {
            "id" to 9842103
            "event" to "payment.captured"
            "ok" to true
            "statusCode" to 200
            "latencyMs" to 18
            "amount" to 149.95
            "currency" to "USD"
            "region" to "me-central-1"
            "traceId" to "9f8e7d6c5b4a3210"
        }
        val tinyJson = tinyDoc.toJsonString()

        // ---------------------------------------------------------------------
        // 2. MEDIUM (~14 KB): Typical mobile / web REST API response
        //    45 nested catalog items with floats, nullable fields, nested objects & arrays.
        // ---------------------------------------------------------------------
        val categories = listOf("electronics", "home-office", "audio", "accessories", "storage")
        val warehouses = listOf("kw-1", "eu-west-1", "us-east-1", "ap-south-1")
        val mediumDoc = shape {
            "requestId" to "req-2026-12-09-7f3a9c"
            "page" to 1
            "pageSize" to 45
            "hasMore" to true
            "filters" to shape {
                "inStockOnly" to true
                "minRating" to 4.2
                "maxPrice" to 2500.0
                "note" to null
            }
            "items" to (1..45).map { i ->
                val cat = categories[i % categories.size]
                shape {
                    "sku" to "SKU-${1000 + i}"
                    "name" to "Pro Workspace Device Model $i"
                    "category" to cat
                    "price" to ((1995 + i * 1325) / 100.0)
                    "discount" to if (i % 3 == 0) null else ((5 * ((i % 4) + 1)) / 100.0)
                    "inStock" to (i % 5 != 0)
                    "rating" to ((40 + (i % 10)) / 10.0)
                    "inventory" to shape {
                        "warehouse" to warehouses[i % warehouses.size]
                        "available" to (10 + (i * 7) % 150)
                        "reserved" to (i % 9)
                    }
                    "tags" to listOf(
                        if (i % 2 == 0) "featured" else "standard",
                        cat,
                        "tier-${(i % 3) + 1}"
                    )
                    "specs" to shape {
                        "weightGrams" to (250 + i * 15)
                        "warrantyMonths" to if (i % 2 == 0) 24 else 12
                        "certified" to true
                    }
                }
            }
        }
        val mediumJson = mediumDoc.toJsonString()

        // ---------------------------------------------------------------------
        // 3. UTF-8 (~25 KB bytes): Multilingual text + emojis + JSON escapes
        //    Tests non-ASCII decoding (Arabic, Japanese, Chinese, Korean, Russian,
        //    French accents, UTF-16 surrogate-pair emojis) and escape-heavy strings.
        // ---------------------------------------------------------------------
        data class LocaleSample(val code: String, val titlePrefix: String, val address: String, val emoji: String)

        val locales = listOf(
            LocaleSample(
                "ar-KW",
                "مرحباً بكم في منصة التجارة السريعة — طلب رقم #",
                "الكويت، حولي\nشارع تونس \"برج الخليج\" \\ الدور 4\tمكتب 12",
                "\uD83D\uDE80\u2728"
            ),
            LocaleSample(
                "ja-JP",
                "高速データ処理パイプラインのステータス通知：",
                "東京都渋谷区\n道玄坂 \"スクランブル\" \\ ビル8階\t会議室A",
                "\uD83C\uDF38\u26A1"
            ),
            LocaleSample(
                "zh-CN",
                "实时订单同步已完成，系统运行正常 — 批次号：",
                "上海市浦东新区\n陆家嘴 \"环路100号\" \\ 22层\t研发部",
                "\uD83C\uDFAF\uD83D\uDD25"
            ),
            LocaleSample(
                "ko-KR",
                "실시간 결제 승인 및 정산 리포트가 생성되었습니다: ",
                "서울특별시 강남구\n테헤란로 \"타워B\" \\ 15층\t팀3",
                "\uD83D\uDC8E\u2705"
            ),
            LocaleSample(
                "ru-RU",
                "Обработка события телеметрии завершена успешно: ",
                "Москва, ул. Тверская\nд. 10 \"Корпус 2\" \\ офис 5\tотдел",
                "\uD83D\uDEF0\uFE0F\uD83D\uDCE1"
            ),
            LocaleSample(
                "fr-FR",
                "Résumé de livraison confirmé pour l'entrepôt n°",
                "Paris, 75008\nRue du Faubourg \"Saint-Honoré\" \\ Bât. C\tÉtage 2",
                "\uD83E\uDD50\uD83C\uDF0D"
            )
        )
        val utf8Doc = shape {
            "batchId" to "i18n-batch-2026-\uD83C\uDF0D"
            "generatedBy" to "edge-router \"primary\" \\ node-1"
            "entries" to (1..75).map { i ->
                val loc = locales[i % locales.size]
                shape {
                    "id" to i
                    "locale" to loc.code
                    "title" to "${loc.titlePrefix}${1000 + i} ${loc.emoji}"
                    "address" to loc.address
                    "note" to if (i % 4 == 0) {
                        null
                    } else {
                        "Line1: \"ok\"\\checked\nLine2:\tstatus=${200 + (i % 5)} ${loc.emoji}"
                    }
                    "score" to ((75 + (i % 20)) / 100.0)
                    "verified" to (i % 3 != 0)
                    "labels" to listOf(loc.code, "utf8-\u2713", "prio-${(i % 3) + 1}")
                }
            }
        }
        val utf8Json = utf8Doc.toJsonString()

        // ---------------------------------------------------------------------
        // 4. LARGE (2.3 MB): 6,000 wide 14-key telemetry events + 20k orders
        //    Identical to v0.9.x payloads for apples-to-apples historical tracking.
        // ---------------------------------------------------------------------
        val services = listOf("auth-gateway", "checkout-api", "inventory-sync", "search-index", "billing-worker")
        val regions = listOf("us-east-1", "eu-west-1", "ap-south-1", "me-central-1")

        val mainDoc = shape {
            "meta" to shape {
                "pipeline" to "prod-telemetry-v4"
                "schemaVersion" to 8
                "summary" to shape { "services" to services.size; "totalEvents" to 6000 }
            }
            "metrics" to shape {
                "latencies" to (1..6000).map { i -> if (i % 15 == 0) null else (12 + (i % 180)) }
            }
            "events" to (1..6000).map { i ->
                val svc = services[i % services.size]
                val reg = regions[i % regions.size]
                shape {
                    "id" to i
                    "service" to svc
                    "statusCode" to if (i % 25 == 0) 503 else 200
                    "message" to "Processed request trace_id=9f8e7d6c5b4a3210 for tenant_org_${i % 50} via edge-proxy"
                    "latencyMs" to (12 + (i % 180))
                    "bytesOut" to (512 + (i % 4096))
                    "cpuLoad" to 0.425
                    "errorRate" to 0.015
                    "shard" to (i % 16)
                    "attempt" to (i % 3) + 1
                    "sampled" to (i % 10 == 0)
                    "cacheHit" to (i % 4 != 0)
                    "protocol" to "HTTP/2"
                    "geo" to shape {
                        "region" to reg
                        "'region.code'" to listOf((i % 24) + 1)
                        "datacenterId" to (i % 24) + 1
                        "rackId" to (i % 64) + 1
                        "tags" to listOf("production", "pci-dss")
                    }
                }
            }
        }
        val largeJson = mainDoc.toJsonString()

        val joinDoc = shape {
            "customers" to (1..2_000).map { i ->
                shape {
                    "id" to i
                    "name" to "Acme Corp #$i"
                    "tier" to if (i % 3 == 0) "enterprise" else "starter"
                }
            }
            "orders" to (1..20_000).map { i ->
                shape {
                    "id" to i
                    "customerId" to (i % 2_000) + 1
                    "status" to if (i % 2 == 0) "paid" else "pending"
                    "totalUsd" to 149.95
                }
            }
        }
        val joinJson = joinDoc.toJsonString()

        return BenchPayloads(
            tinyJson = tinyJson,
            tinyBytes = tinyJson.toByteArray(Charsets.UTF_8),
            mediumJson = mediumJson,
            mediumBytes = mediumJson.toByteArray(Charsets.UTF_8),
            utf8Json = utf8Json,
            utf8Bytes = utf8Json.toByteArray(Charsets.UTF_8),
            largeJson = largeJson,
            largeBytes = largeJson.toByteArray(Charsets.UTF_8),
            joinJson = joinJson
        )
    }
}
