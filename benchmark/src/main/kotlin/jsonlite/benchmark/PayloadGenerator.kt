package jsonlite.benchmark

import jsonlite.shape
import jsonlite.toJsonString
import java.io.File

object PayloadGenerator {
    fun loadOrGenerate(dataDir: File?): Pair<String, String> {
        if (dataDir == null) return generate()
        dataDir.mkdirs()
        val fMain = File(dataDir, "telemetry.json")
        val fJoin = File(dataDir, "orders.json")
        if (fMain.exists() && fJoin.exists()) {
            return fMain.readText() to fJoin.readText()
        }
        return generate().also { (main, join) ->
            fMain.writeText(main)
            fJoin.writeText(join)
        }
    }

    fun generate(): Pair<String, String> {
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

        return mainDoc.toJsonString() to joinDoc.toJsonString()
    }
}
