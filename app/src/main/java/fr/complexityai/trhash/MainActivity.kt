package fr.complexityai.trhash

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private data class Turn(val role: String, var text: String)

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var scroll: ScrollView
    private lateinit var messages: LinearLayout
    private lateinit var input: EditText
    private lateinit var send: Button
    private lateinit var modeBtn: Button

    private var tokenizer: BpeTokenizer? = null
    private var model: TrHashModel? = null
    private val turns = ArrayList<Turn>()
    private var generating = false
    private var precise = false // false = créatif (T=0.7), true = précis (greedy)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        loadModel()
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F6F6F4"))
            fitsSystemWindows = true
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(8), dp(8))
        }
        header.addView(TextView(this).apply {
            text = "TR-HASH 200M"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1F1F1F"))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        modeBtn = Button(this).apply {
            isAllCaps = false
            setOnClickListener {
                precise = !precise
                updateModeLabel()
            }
        }
        header.addView(modeBtn)
        header.addView(Button(this).apply {
            text = "Nouveau"
            isAllCaps = false
            setOnClickListener { if (!generating) { turns.clear(); messages.removeAllViews() } }
        })
        root.addView(header)
        updateModeLabel()

        status = TextView(this).apply {
            setPadding(dp(16), 0, dp(16), dp(4))
            setTextColor(Color.parseColor("#6B6B6B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        root.addView(status)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            visibility = View.GONE
            setPadding(dp(16), 0, dp(16), 0)
        }
        root.addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(12)))

        messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        scroll = ScrollView(this).apply { addView(messages) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
            gravity = Gravity.CENTER_VERTICAL
        }
        input = EditText(this).apply {
            hint = "Écris ton message (en anglais)…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            imeOptions = EditorInfo.IME_ACTION_SEND
            isEnabled = false
        }
        bar.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        send = Button(this).apply {
            text = "Envoyer"
            isAllCaps = false
            isEnabled = false
            setOnClickListener { onSendOrStop() }
        }
        bar.addView(send)
        root.addView(bar)

        setContentView(root)
    }

    private fun updateModeLabel() {
        modeBtn.text = if (precise) "Précis" else "Créatif"
    }

    private fun loadModel() {
        status.text = "Chargement…"
        worker.execute {
            try {
                val mm = ModelManager(this)
                val file = mm.ensureModel(
                    onStatus = { s -> ui.post { status.text = s } },
                    onProgress = { done, total ->
                        ui.post {
                            progress.visibility = View.VISIBLE
                            if (total > 0) {
                                progress.isIndeterminate = false
                                progress.progress = (done * 1000 / total).toInt()
                                status.text = "Modèle : ${done / 1_000_000} / ${total / 1_000_000} Mo"
                            } else {
                                progress.isIndeterminate = true
                            }
                        }
                    }
                )
                ui.post { status.text = "Initialisation du modèle…"; progress.visibility = View.GONE }
                tokenizer = BpeTokenizer(mm.loadTokenizerJson())
                model = TrHashModel(file.absolutePath)
                ui.post {
                    status.text = "Prêt · hors ligne · q4f16"
                    input.isEnabled = true
                    send.isEnabled = true
                }
            } catch (e: Throwable) {
                ui.post {
                    progress.visibility = View.GONE
                    status.text = "Erreur : ${e.message}. Relance l'app pour réessayer."
                }
            }
        }
    }

    private fun onSendOrStop() {
        if (generating) {
            model?.stopRequested = true
            return
        }
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        turns.add(Turn("user", text))
        addBubble(text, user = true)
        val assistant = Turn("assistant", "")
        turns.add(assistant)
        val bubble = addBubble("…", user = false)
        runGeneration(assistant, bubble)
    }

    private fun buildPrompt(maxPromptTokens: Int): IntArray {
        var start = 0
        while (true) {
            val ids = encodeTurns(start)
            if (ids.size <= maxPromptTokens || start >= turns.size - 2) return ids.takeLast(maxPromptTokens).toIntArray()
            start += 2 // on retire l'échange le plus ancien
        }
    }

    /**
     * Applique le chat_template du modèle à turns[start..] :
     *   "User:\n{msg}\n\n"  "Assistant:\n{msg}</s>"  …  puis "Assistant:\n" pour la réponse à générer.
     * Le texte est encodé en un seul bloc entre deux </s>, comme le fait le tokenizer HF.
     */
    private fun encodeTurns(start: Int): List<Int> {
        val tok = tokenizer!!
        val out = ArrayList<Int>()
        out.add(BpeTokenizer.BOS_ID)
        val segment = StringBuilder()
        for (i in start until turns.size) {
            val t = turns[i]
            val isPending = i == turns.size - 1 && t.role == "assistant"
            when {
                isPending -> segment.append("Assistant:\n")
                t.role == "user" -> segment.append("User:\n").append(t.text.trim()).append("\n\n")
                else -> {
                    segment.append("Assistant:\n").append(t.text.trim())
                    out.addAll(tok.encode(segment.toString()).toList())
                    out.add(BpeTokenizer.EOS_ID)
                    segment.setLength(0)
                }
            }
        }
        if (segment.isNotEmpty()) out.addAll(tok.encode(segment.toString()).toList())
        return out
    }

    private fun runGeneration(turn: Turn, bubble: TextView) {
        val tok = tokenizer ?: return
        val m = model ?: return
        generating = true
        send.text = "Stop"
        input.isEnabled = false
        val cfg = if (precise) GenConfig(temperature = 0f, repetitionPenalty = 1.2f) else GenConfig()
        worker.execute {
            val t0 = System.currentTimeMillis()
            val ids = ArrayList<Int>()
            var shown = ""
            var count = 0
            try {
                val prompt = buildPrompt(CONTEXT - cfg.maxNewTokens)
                m.generate(prompt, cfg) { id ->
                    ids.add(id)
                    count++
                    var text = tok.decode(ids)
                    val cut = text.indexOf("\nUser:")
                    val stop = cut >= 0
                    if (stop) text = text.substring(0, cut)
                    if (!text.endsWith("�")) {
                        shown = text
                        val snapshot = shown
                        ui.post { bubble.text = snapshot.trimStart(); scrollDown() }
                    }
                    !stop
                }
            } catch (e: Throwable) {
                shown += "\n[Erreur : ${e.message}]"
            }
            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1)
            val finalText = shown.trim()
            turn.text = finalText
            ui.post {
                bubble.text = if (finalText.isEmpty()) "(pas de réponse)" else finalText
                status.text = "Prêt · $count tokens · %.1f tok/s".format(count * 1000.0 / dt)
                generating = false
                send.text = "Envoyer"
                input.isEnabled = true
                scrollDown()
            }
        }
    }

    private fun addBubble(text: String, user: Boolean): TextView {
        val tv = TextView(this).apply {
            this.text = text
            setTextIsSelectable(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (user) Color.WHITE else Color.parseColor("#1F1F1F"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (user) Color.parseColor("#3B5BDB") else Color.WHITE)
            }
        }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = if (user) Gravity.END else Gravity.START
            topMargin = dp(6)
            if (user) leftMargin = dp(48) else rightMargin = dp(48)
        }
        messages.addView(tv, lp)
        scrollDown()
        return tv
    }

    private fun scrollDown() {
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        model?.stopRequested = true
        worker.shutdown()
        try { model?.close() } catch (_: Throwable) {}
        super.onDestroy()
    }

    companion object {
        const val CONTEXT = 2048
    }
}
