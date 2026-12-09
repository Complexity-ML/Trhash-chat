package fr.complexityai.trhash

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.regex.Pattern

/**
 * Tokenizer BPE "byte-level" (style GPT-2), compatible avec TR-HASH-Tokenizer-32K :
 * normaliseur NFC, pré-tokenizer ByteLevel (regex GPT-2, sans espace préfixe), décodeur ByteLevel.
 */
class BpeTokenizer(json: String) {

    private val vocab = HashMap<String, Int>(40_000)
    private val idToToken = HashMap<Int, String>(40_000)
    private val mergeRanks = HashMap<String, Int>(40_000)
    private val cache = HashMap<String, IntArray>()

    private val byteEncoder = CharArray(256)
    private val byteDecoder = HashMap<Char, Int>(256)

    private val pattern: Pattern = Pattern.compile(
        // Sur Android (ICU), \\s et \\p{L} sont déjà Unicode : le flag UNICODE_CHARACTER_CLASS
        // n'y est pas supporté et ferait planter l'app au démarrage.
        "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+"
    )

    init {
        buildByteMaps()
        val root = JSONObject(json)
        val model = root.getJSONObject("model")
        val v = model.getJSONObject("vocab")
        val keys = v.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val id = v.getInt(k)
            vocab[k] = id
            idToToken[id] = k
        }
        val merges = model.getJSONArray("merges")
        for (i in 0 until merges.length()) {
            val m = merges.get(i)
            val key = if (m is JSONArray) m.getString(0) + " " + m.getString(1) else m as String
            mergeRanks[key] = i
        }
        root.optJSONArray("added_tokens")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                idToToken[t.getInt("id")] = t.getString("content")
            }
        }
    }

    private fun buildByteMaps() {
        val bs = ArrayList<Int>()
        for (b in '!'.code..'~'.code) bs.add(b)
        for (b in '¡'.code..'¬'.code) bs.add(b)
        for (b in '®'.code..'ÿ'.code) bs.add(b)
        val cs = ArrayList<Int>(bs)
        var n = 0
        for (b in 0 until 256) {
            if (!bs.contains(b)) {
                bs.add(b); cs.add(256 + n); n++
            }
        }
        for (i in bs.indices) {
            byteEncoder[bs[i]] = cs[i].toChar()
            byteDecoder[cs[i].toChar()] = bs[i]
        }
    }

    fun encode(text: String): IntArray {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        val out = ArrayList<Int>()
        val m = pattern.matcher(normalized)
        while (m.find()) {
            val piece = m.group()
            val mapped = StringBuilder()
            for (b in piece.toByteArray(Charsets.UTF_8)) mapped.append(byteEncoder[b.toInt() and 0xFF])
            for (id in bpe(mapped.toString())) out.add(id)
        }
        return out.toIntArray()
    }

    private fun bpe(word: String): IntArray {
        cache[word]?.let { return it }
        var parts = ArrayList<String>(word.length)
        for (c in word) parts.add(c.toString())
        while (parts.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (i in 0 until parts.size - 1) {
                val r = mergeRanks[parts[i] + " " + parts[i + 1]] ?: continue
                if (r < bestRank) { bestRank = r; bestIdx = i }
            }
            if (bestIdx < 0) break
            val a = parts[bestIdx]
            val b = parts[bestIdx + 1]
            val merged = ArrayList<String>(parts.size)
            var i = 0
            while (i < parts.size) {
                if (i < parts.size - 1 && parts[i] == a && parts[i + 1] == b) {
                    merged.add(a + b); i += 2
                } else {
                    merged.add(parts[i]); i += 1
                }
            }
            parts = merged
        }
        val ids = IntArray(parts.size) { vocab[parts[it]] ?: UNK_ID }
        if (cache.size < 50_000) cache[word] = ids
        return ids
    }

    /** Décode une liste d'ids (les tokens spéciaux sont ignorés). */
    fun decode(ids: List<Int>): String {
        val bytes = ByteArrayOutputStream()
        for (id in ids) {
            if (id in SPECIAL_IDS) continue
            val tok = idToToken[id] ?: continue
            for (c in tok) {
                val b = byteDecoder[c]
                if (b != null) bytes.write(b) else bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    companion object {
        const val EOS_ID = 0
        const val PAD_ID = 1
        const val BOS_ID = 2
        const val UNK_ID = 3
        val SPECIAL_IDS = setOf(EOS_ID, PAD_ID, BOS_ID, UNK_ID)
    }
}
