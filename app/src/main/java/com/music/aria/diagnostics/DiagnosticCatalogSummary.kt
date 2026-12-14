package com.music.aria.diagnostics

/** Bounded aggregation of observations, not a count of unique catalog entities. */
internal class DiagnosticCatalogSummary {
    private data class Key(val provider: String, val operation: String, val stage: String, val reason: String,
                           val surface: String, val scope: String)
    private data class Metric(var sum: Long = 0, var samples: Long = 0, var max: Long = 0) {
        fun add(value: Long) {
            if (value < 0) return
            sum = if (Long.MAX_VALUE - sum < value) Long.MAX_VALUE else sum + value
            samples++
            max = maxOf(max, value)
        }
    }
    private data class Counts(var events: Long = 0, val input: Metric = Metric(), val output: Metric = Metric(),
                              val metrics: MutableMap<String, Metric> = linkedMapOf())
    private val groups = linkedMapOf<Key, Counts>()
    private var omitted = 0L
    private var omittedMetrics = 0L

    fun observe(name: String, a: Map<String, String>) {
        if (name != "catalog_decision_v1" && name != "metadata_http") return
        val key = Key(a["catalogProvider"] ?: a["provider"] ?: "unknown",
            a["operation"] ?: "http", a["stage"] ?: a["endpoint"] ?: "unknown",
            a["reason"] ?: a["outcome"] ?: "unknown", a["surface"] ?: "unspecified",
            a["genreLabel"] ?: a["genreRef"] ?: "unspecified")
        val count = groups[key] ?: if (groups.size < 2048) Counts().also { groups[key] = it }
            else { omitted++; return }
        count.events++
        a["inputCount"]?.toLongOrNull()?.let(count.input::add)
        a["outputCount"]?.toLongOrNull()?.let(count.output::add)
        for ((metric, raw) in a) {
            if (!metric.startsWith("count_") && metric !in setOf("evidenceKnown", "evidenceUnknown",
                    "parsedRows", "selectedRows", "moduleCount", "rejectedCount", "pendingCount", "unresolvedReferences",
                    "durationMs", "artworkDeclared", "cards")) continue
            val value = raw.toLongOrNull()?.takeIf { it >= 0 } ?: continue
            val aggregate = count.metrics[metric] ?: if (count.metrics.size < 24)
                Metric().also { count.metrics[metric] = it }
                else { omittedMetrics++; continue }
            aggregate.add(value)
        }
    }

    fun render(): String = buildString {
        appendLine("Aria catalog observations")
        appendLine("Repeated snapshots and stages are NOT unique entities; do not add stages together.")
        appendLine("Missing counts are unknown, not zero. Use events.jsonl for individual operations.")
        appendLine("Scope: fixed public corpus label where known, otherwise process-local opaque genre reference.")
        appendLine("omitted_group_observations=$omitted")
        appendLine("omitted_metric_observations=$omittedMetrics")
        fun total(m: Metric): String = if (m.samples == 0L) "unknown" else m.sum.toString()
        for ((key, c) in groups.entries.sortedBy { (k, _) -> "${k.provider}/${k.surface}/${k.scope}/${k.operation}/${k.stage}/${k.reason}" }) {
            append("provider=${key.provider} surface=${key.surface} scope=${key.scope} operation=${key.operation} stage=${key.stage} reason=${key.reason} events=${c.events} input_sum=${total(c.input)} output_sum=${total(c.output)} input_samples=${c.input.samples} output_samples=${c.output.samples}")
            for ((metric, m) in c.metrics.toSortedMap()) append(" ${metric}_sum=${m.sum} ${metric}_samples=${m.samples} ${metric}_max=${m.max}")
            appendLine()
        }
    }
}
