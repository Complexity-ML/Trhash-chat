package fr.complexityai.trhash

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fournit le chemin local du modèle ONNX :
 *  1. s'il est embarqué dans l'APK (app/src/main/assets/model_q4f16.onnx), il est copié une fois dans le stockage de l'app ;
 *  2. sinon, il est téléchargé depuis Hugging Face au premier lancement, puis gardé en cache.
 */
class ModelManager(private val context: Context) {

    val modelFile: File get() = File(context.filesDir, MODEL_NAME)

    fun isReady(): Boolean = modelFile.exists() && modelFile.length() > 1_000_000

    /** [onProgress] reçoit (octets reçus, taille totale ou -1). */
    fun ensureModel(onStatus: (String) -> Unit, onProgress: (Long, Long) -> Unit): File {
        if (isReady()) return modelFile
        if (copyFromAssets(onStatus, onProgress)) return modelFile
        download(onStatus, onProgress)
        return modelFile
    }

    private fun copyFromAssets(onStatus: (String) -> Unit, onProgress: (Long, Long) -> Unit): Boolean {
        val bundled = try {
            context.assets.list("")?.contains(MODEL_NAME) == true
        } catch (e: Exception) { false }
        if (!bundled) return false
        onStatus("Préparation du modèle embarqué…")
        val tmp = File(context.filesDir, "$MODEL_NAME.part")
        val total = try { context.assets.openFd(MODEL_NAME).length } catch (e: Exception) { -1L }
        context.assets.open(MODEL_NAME).use { input ->
            FileOutputStream(tmp).use { out -> copyStream(input, out, total, onProgress) }
        }
        tmp.renameTo(modelFile)
        return true
    }

    private fun download(onStatus: (String) -> Unit, onProgress: (Long, Long) -> Unit) {
        onStatus("Téléchargement du modèle depuis Hugging Face (~138 Mo)…")
        val tmp = File(context.filesDir, "$MODEL_NAME.part")
        val conn = openFollowingRedirects(URL(MODEL_URL))
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            FileOutputStream(tmp).use { out -> copyStream(input, out, total, onProgress) }
        }
        conn.disconnect()
        if (total > 0 && tmp.length() != total) {
            tmp.delete()
            error("Téléchargement incomplet, réessaie.")
        }
        tmp.renameTo(modelFile)
    }

    private fun openFollowingRedirects(start: URL): HttpURLConnection {
        var url = start
        repeat(6) {
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: error("Redirection sans Location")
                url = URL(url, loc)
                conn.disconnect()
            } else if (code == 200) {
                return conn
            } else {
                conn.disconnect()
                error("Téléchargement impossible (HTTP $code)")
            }
        }
        error("Trop de redirections")
    }

    private fun copyStream(input: java.io.InputStream, out: java.io.OutputStream, total: Long, onProgress: (Long, Long) -> Unit) {
        val buf = ByteArray(1 shl 16)
        var done = 0L
        var lastReport = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            done += n
            if (done - lastReport > 1_000_000) { onProgress(done, total); lastReport = done }
        }
        onProgress(done, total)
    }

    fun loadTokenizerJson(): String =
        context.assets.open("tokenizer.json").bufferedReader(Charsets.UTF_8).use { it.readText() }

    companion object {
        const val MODEL_NAME = "model_q4f16.onnx"
        const val MODEL_URL =
            "https://huggingface.co/aethoria-ai/TR-HASH-MoE-200M-160B-SFT/resolve/main/onnx/model_q4f16.onnx"
    }
}
