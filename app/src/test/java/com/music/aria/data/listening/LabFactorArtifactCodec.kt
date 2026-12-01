package com.music.aria.data.listening

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest

/** Lab-only canonical frozen item model. Digest is integrity, not authenticity. */
internal object LabFactorArtifactCodec {
    private const val MAGIC = 0x41524941
    private const val FORMAT = 1
    private const val DIGEST_BYTES = 32
    private const val MAX_ITEMS = 20_000
    private const val MAX_ID_CHARS = 512
    private const val MAX_BYTES = 8 * 1024 * 1024

    fun encode(model: LabLatentFactorModel): ByteArray {
        require(model.trainedBefore >= 0)
        require(model.itemFactors.size <= MAX_ITEMS)
        require(model.itemFactors.keys.all { it.isNotBlank() && it.length <= MAX_ID_CHARS })
        require(model.itemSupport.values.sumOf { it.toLong() } <= model.observedSamples.toLong())
        // Reject coefficients for which the imported fold-in step is numerically unsafe.
        require(model.itemFactors.values.all { factors ->
            model.policy.learningRate * (factors.sumOf { it * it } + model.policy.regularization) <= 1.0
        })
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(FORMAT)
            out.writeInt(model.algorithmVersion)
            out.writeLong(model.catalogKey.seed)
            out.writeInt(model.catalogKey.version)
            out.writeLong(model.trainedBefore)
            val policy = model.policy
            out.writeInt(policy.dimensions)
            out.writeInt(policy.epochs)
            out.writeInt(policy.foldInEpochs)
            out.writeDouble(policy.learningRate)
            out.writeDouble(policy.regularization)
            out.writeInt(policy.minimumListeners)
            out.writeLong(policy.seed)
            out.writeInt(model.observedSamples)
            fun metric(value: Double?) {
                out.writeBoolean(value != null)
                if (value != null) out.writeDouble(value)
            }
            metric(model.initialWeightedMse)
            metric(model.finalWeightedMse)
            out.writeInt(model.itemFactors.size)
            for ((id, factors) in model.itemFactors.toSortedMap()) {
                out.writeUTF(id)
                out.writeInt(model.itemSupport.getValue(id))
                factors.forEach(out::writeDouble)
                require(bytes.size() <= MAX_BYTES - DIGEST_BYTES)
            }
        }
        val body = bytes.toByteArray()
        require(body.size <= MAX_BYTES - DIGEST_BYTES)
        return body + digest(body)
    }

    /** Callers must supply the exact expected synthetic world and evaluation cutoff. */
    fun decode(bytes: ByteArray, expectedCatalog: LabSharedCatalogKey, cutoff: Long,
        expectedRecordingIds: Set<String>): LabLatentFactorModel {
        require(expectedRecordingIds.isNotEmpty() && expectedRecordingIds.none { it.isBlank() })
        require(bytes.size in (DIGEST_BYTES + 1)..MAX_BYTES)
        val body = bytes.copyOfRange(0, bytes.size - DIGEST_BYTES)
        require(MessageDigest.isEqual(digest(body), bytes.copyOfRange(body.size, bytes.size)))
        val model = try {
            DataInputStream(ByteArrayInputStream(body)).use { input ->
                require(input.readInt() == MAGIC && input.readInt() == FORMAT)
                val algorithm = input.readInt()
                require(algorithm == 1)
                val catalog = LabSharedCatalogKey(input.readLong(), input.readInt())
                val trainedBefore = input.readLong()
                require(catalog == expectedCatalog && trainedBefore in 0..cutoff)
                val policy = LabLatentFactorPolicy(
                    dimensions = input.readInt(), epochs = input.readInt(), foldInEpochs = input.readInt(),
                    learningRate = input.readDouble(), regularization = input.readDouble(),
                    minimumListeners = input.readInt(), seed = input.readLong(),
                )
                val observed = input.readInt()
                require(observed >= 0)
                fun metric(): Double? = if (input.readBoolean()) input.readDouble() else null
                val initial = metric()
                val final = metric()
                val count = input.readInt()
                require(count in 0..MAX_ITEMS)
                require(count.toLong() * (2L + 4L + 8L * policy.dimensions) <= input.available())
                val factors = linkedMapOf<String, List<Double>>()
                val support = linkedMapOf<String, Int>()
                var previous: String? = null
                repeat(count) {
                    val id = input.readUTF()
                    require(id.isNotBlank() && id.length <= MAX_ID_CHARS && id in expectedRecordingIds)
                    require(previous?.let { it < id } ?: true)
                    previous = id
                    support[id] = input.readInt()
                    factors[id] = List(policy.dimensions) { input.readDouble() }
                }
                require(input.available() == 0)
                LabLatentFactorModel(catalog, trainedBefore, policy, factors, support, observed, initial, final, algorithm)
            }
        } catch (e: IOException) {
            throw IllegalArgumentException("Malformed lab factor artifact", e)
        }
        // Reject noncanonical encodings even if a digest was recomputed.
        require(encode(model).contentEquals(bytes))
        return model
    }

    private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
