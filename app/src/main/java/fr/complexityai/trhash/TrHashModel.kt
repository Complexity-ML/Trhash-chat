package fr.complexityai.trhash

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.random.Random

data class GenConfig(
    val maxNewTokens: Int = 256,
    val temperature: Float = 0.7f,   // 0 = greedy
    val topP: Float = 0.9f,
    val repetitionPenalty: Float = 1.15f,
    val repetitionWindow: Int = 64,
)

/**
 * Inférence ONNX du TR-HASH MoE 200M (export q4f16) avec cache KV.
 * Entrées : input_ids, attention_mask, position_ids, past_key_values.{i}.key/value (fp16, [1, 2, past, 64]).
 * Sorties : logits (fp16, [1, seq, 32000]), present.{i}.key/value.
 */
class TrHashModel(modelPath: String) : AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val numLayers: Int
    private val vocabSize = 32000
    private val kvHeads = 2
    private val headDim = 64

    @Volatile var stopRequested = false

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(modelPath, opts)
        numLayers = session.inputNames.count { it.startsWith("past_key_values.") && it.endsWith(".key") }
    }

    private fun longTensor(values: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(values), longArrayOf(1, values.size.toLong()))

    private fun emptyKv(): OnnxTensor {
        val buf = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
        return OnnxTensor.createTensor(env, buf, longArrayOf(1, kvHeads.toLong(), 0, headDim.toLong()), OnnxJavaType.FLOAT16)
    }

    /**
     * Génère une suite au prompt. [onToken] reçoit chaque nouvel id ; renvoyer false arrête la génération.
     */
    fun generate(prompt: IntArray, cfg: GenConfig, onToken: (Int) -> Boolean): List<Int> {
        stopRequested = false
        val rng = Random(System.nanoTime())
        val history = ArrayList<Int>(prompt.toList())
        val generated = ArrayList<Int>()

        val emptyPast = List(numLayers * 2) { emptyKv() }
        var prevResult: OrtSession.Result? = null
        var stepIds = prompt.map { it.toLong() }.toLongArray()
        var pastLen = 0

        try {
            for (step in 0 until cfg.maxNewTokens) {
                if (stopRequested) break
                val total = pastLen + stepIds.size
                val inputs = HashMap<String, OnnxTensor>()
                val ids = longTensor(stepIds)
                val mask = longTensor(LongArray(total) { 1L })
                val pos = longTensor(LongArray(stepIds.size) { (pastLen + it).toLong() })
                inputs["input_ids"] = ids
                inputs["attention_mask"] = mask
                inputs["position_ids"] = pos
                for (l in 0 until numLayers) {
                    if (prevResult == null) {
                        inputs["past_key_values.$l.key"] = emptyPast[2 * l]
                        inputs["past_key_values.$l.value"] = emptyPast[2 * l + 1]
                    } else {
                        inputs["past_key_values.$l.key"] = prevResult.get("present.$l.key").get() as OnnxTensor
                        inputs["past_key_values.$l.value"] = prevResult.get("present.$l.value").get() as OnnxTensor
                    }
                }

                val result = session.run(inputs)
                ids.close(); mask.close(); pos.close()
                prevResult?.close()
                prevResult = result

                val logitsTensor = result.get("logits").get() as OnnxTensor
                val logits = lastRowLogits(logitsTensor, stepIds.size)
                val next = sample(logits, history, cfg, rng)

                pastLen = total
                if (next == BpeTokenizer.EOS_ID) break
                history.add(next)
                generated.add(next)
                if (!onToken(next)) break
                stepIds = longArrayOf(next.toLong())
            }
        } finally {
            prevResult?.close()
            emptyPast.forEach { it.close() }
        }
        return generated
    }

    /** Lit la dernière ligne des logits fp16 et la convertit en float32. */
    private fun lastRowLogits(t: OnnxTensor, seqLen: Int): FloatArray {
        // getShortBuffer() renvoie une copie des valeurs fp16 brutes.
        val raw = t.shortBuffer
        val offset = (seqLen - 1) * vocabSize
        val out = FloatArray(vocabSize)
        for (i in 0 until vocabSize) out[i] = halfToFloat(raw.get(offset + i))
        return out
    }

    private fun sample(logits: FloatArray, history: List<Int>, cfg: GenConfig, rng: Random): Int {
        // Pénalité de répétition (style CTRL / HF) sur une fenêtre récente.
        if (cfg.repetitionPenalty != 1f) {
            val from = (history.size - cfg.repetitionWindow).coerceAtLeast(0)
            val seen = HashSet<Int>()
            for (i in from until history.size) seen.add(history[i])
            for (id in seen) {
                if (id !in logits.indices) continue
                val v = logits[id]
                logits[id] = if (v > 0) v / cfg.repetitionPenalty else v * cfg.repetitionPenalty
            }
        }
        if (cfg.temperature <= 0f) {
            var best = 0
            for (i in 1 until logits.size) if (logits[i] > logits[best]) best = i
            return best
        }
        var max = Float.NEGATIVE_INFINITY
        for (v in logits) if (v > max) max = v
        val probs = DoubleArray(logits.size)
        var sum = 0.0
        for (i in logits.indices) {
            val p = exp(((logits[i] - max) / cfg.temperature).toDouble())
            probs[i] = p; sum += p
        }
        // Top-p (nucleus) : on ne trie que les candidats non négligeables.
        val order = probs.indices.filter { probs[it] > 1e-5 }.sortedByDescending { probs[it] }
        var cum = 0.0
        val keep = ArrayList<Int>()
        for (i in order) {
            keep.add(i)
            cum += probs[i] / sum
            if (cum >= cfg.topP) break
        }
        var keptSum = 0.0
        for (i in keep) keptSum += probs[i]
        var r = rng.nextDouble() * keptSum
        for (i in keep) {
            r -= probs[i]
            if (r <= 0) return i
        }
        return keep.last()
    }

    override fun close() {
        session.close()
    }

    companion object {
        fun halfToFloat(h: Short): Float {
            val bits = h.toInt() and 0xFFFF
            val sign = (bits ushr 15) and 0x1
            val exp = (bits ushr 10) and 0x1F
            val mant = bits and 0x3FF
            val f = when {
                exp == 0 -> if (mant == 0) 0f else (mant / 1024f) * Math.pow(2.0, -14.0).toFloat()
                exp == 31 -> if (mant == 0) Float.POSITIVE_INFINITY else Float.NaN
                else -> Float.fromBits(((exp - 15 + 127) shl 23) or (mant shl 13))
            }
            return if (sign == 1) -f else f
        }
    }
}
