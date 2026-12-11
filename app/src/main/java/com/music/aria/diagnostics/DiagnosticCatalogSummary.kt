package com.music.aria.diagnostics

/** Bounded aggregation of observations, not a count of unique catalog entities. */
internal class DiagnosticCatalogSummary {
    private data class Key(val provider: String, val operation: String, val stage: String, val reason: String)
    private data class Counts(var events: Long = 0, var input: Long = 0, var output: Long = 0,
                              var inputSamples: Long = 0, var outputSamples: Long = 0)
    private val groups = linkedMapOf<Key, Counts>()
    private var omitted = 0L

    fun observe(name: String, a: Map<String, String>) {
        if (name != "catalog_decision_v1" && name != "metadata_http") return
        val key = Key(a["catalogProvider"] ?: a["provider"] ?: "unknown",
            a["operation"] ?: "http", a["stage"] ?: a["endpoint"] ?: "unknown",
            a["reason"] ?: a["outcome"] ?: "unknown")
        val count = groups[key] ?: if (groups.size < 512) Counts().also { groups[key] = it }
            else { omitted++; return }
        count.events++
        a["inputCount"]?.toLongOrNull()?.takeIf { it >= 0 }?.let { count.input += it; count.inputSamples++ }
        a["outputCount"]?.toLongOrNull()?.takeIf { it >= 0 }?.let { count.output += it; count.outputSamples++ }
    }

    fun render(): String = buildString {
        appendLine("Aria catalog observations")
        appendLine("Repeated snapshots and stages are NOT unique entities; do not add stages together.")
        appendLine("Missing counts are unknown, not zero. Use events.jsonl for individual operations.")
        appendLine("omitted_group_observations=$omitted")
        for ((key, c) in groups.entries.sortedBy { (k, _) -> "${k.provider}/${k.operation}/${k.stage}/${k.reason}" }) {
            appendLine("provider=${key.provider} operation=${key.operation} stage=${key.stage} reason=${key.reason} events=${c.events} input_sum=${if (c.inputSamples == 0L) "unknown" else c.input} output_sum=${if (c.outputSamples == 0L) "unknown" else c.output} input_samples=${c.inputSamples} output_samples=${c.outputSamples}")
        }
    }
}
