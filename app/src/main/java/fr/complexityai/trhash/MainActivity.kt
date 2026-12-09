package fr.complexityai.trhash

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private data class Turn(val role: String, var text: String)

    // Palette (voir res/values/colors.xml)
    private val cBg = Color.parseColor("#0A0C10")
    private val cSurface = Color.parseColor("#12161D")
    private val cSurface2 = Color.parseColor("#1A1F29")
    private val cStroke = Color.parseColor("#252B37")
    private val cText = Color.parseColor("#ECEEF2")
    private val cMuted = Color.parseColor("#8B93A3")
    private val cAccent = Color.parseColor("#7C8CFF")
    private val cAccent2 = Color.parseColor("#B07CFF")
    private val cOk = Color.parseColor("#3DDC97")
    private val cWarn = Color.parseColor("#FFB454")
    private val cErr = Color.parseColor("#FF6B6B")
    private val cCode = Color.parseColor("#C9D1FF")

    private val ui = Handler(Looper.getMainLooper())
    private val worker get() = Engine.worker

    /** Poste sur le thread UI seulement si cet écran est toujours vivant. */
    private fun post(block: () -> Unit) {
        ui.post { if (!isFinishing && !isDestroyed) block() }
    }

    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var scroll: ScrollView
    private lateinit var messages: LinearLayout
    private lateinit var emptyState: View
    private lateinit var input: EditText
    private lateinit var sendBtn: ImageButton
    private lateinit var modeChip: TextView

    private val tokenizer: BpeTokenizer? get() = Engine.tokenizer
    private val model: TrHashModel? get() = Engine.model
    private val turns = ArrayList<Turn>()
    private var generating = false
    private var ready = false
    private var precise = false
    private var pendingPrompt: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingPrompt = intent?.getStringExtra("autoprompt")
        buildUi()
        loadModel()
    }

    // ---------- helpers UI ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

    private fun gradient(radiusDp: Int) = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(cAccent, cAccent2)).apply {
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun text(s: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    // ---------- construction de l'écran ----------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            fitsSystemWindows = true
        }

        // En-tête
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(12), dp(10))
        }
        header.addView(ImageView(this).apply { setImageResource(R.drawable.ic_logo) }, lp(dp(36), dp(36)))
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titles.addView(text("TR-HASH 200M", 17f, cText, bold = true))
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(this).apply { background = rounded(cWarn, 4) }
        statusRow.addView(statusDot, lp(dp(7), dp(7)).apply { rightMargin = dp(6) })
        statusText = text("Chargement…", 12f, cMuted)
        statusRow.addView(statusText)
        titles.addView(statusRow)
        header.addView(titles, lp(0, WRAP, 1f))

        modeChip = text("", 12.5f, cText, bold = true).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = rounded(cSurface2, 16, cStroke)
            setOnClickListener { precise = !precise; updateModeChip() }
        }
        header.addView(modeChip, lp(WRAP, WRAP).apply { rightMargin = dp(8) })
        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_plus)
            background = rounded(cSurface2, 18, cStroke)
            contentDescription = "Nouvelle conversation"
            setOnClickListener { newChat() }
        }, lp(dp(36), dp(36)))
        root.addView(header)
        updateModeChip()

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(cAccent)
            progressBackgroundTintList = ColorStateList.valueOf(cSurface2)
            visibility = View.GONE
        }
        root.addView(progress, lp(MATCH, dp(4)).apply { leftMargin = dp(16); rightMargin = dp(16) })

        root.addView(View(this).apply { setBackgroundColor(cStroke) }, lp(MATCH, dp(1)).apply { topMargin = dp(6) })

        // Zone centrale : messages + écran d'accueil
        val center = FrameLayout(this)
        messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(messages)
        }
        center.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
        emptyState = buildEmptyState()
        center.addView(emptyState, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(center, lp(MATCH, 0, 1f))

        // Barre de saisie
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(cSurface2, 26, cStroke)
            setPadding(dp(16), dp(4), dp(6), dp(4))
        }
        input = EditText(this).apply {
            hint = "Message à TR-HASH…"
            setHintTextColor(cMuted)
            setTextColor(cText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 5
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { onSendOrStop(); true } else false
            }
        }
        composer.addView(input, lp(0, WRAP, 1f))
        sendBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_send)
            background = gradient(22)
            contentDescription = "Envoyer"
            alpha = 0.4f
            setOnClickListener { onSendOrStop() }
        }
        composer.addView(sendBtn, lp(dp(42), dp(42)))
        root.addView(composer, lp(MATCH, WRAP).apply { setMargins(dp(12), dp(8), dp(12), dp(4)) })
        root.addView(text("Petit modèle de 200M, 100 % sur ton téléphone. Anglais uniquement, peut se tromper.", 11f, cMuted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(2), dp(16), dp(8))
        }, lp(MATCH, WRAP))

        setContentView(root)
    }

    private fun buildEmptyState(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }
        box.addView(ImageView(this).apply { setImageResource(R.drawable.ic_logo) }, lp(dp(68), dp(68)))
        box.addView(text("Complexity AI", 13f, cMuted).apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, 0) })
        box.addView(text("Que veux-tu demander ?", 24f, cText, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(6)) })
        box.addView(text("TR-HASH MoE · routage multi-hash · hors ligne", 13f, cMuted).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(22)) })
        val suggestions = listOf(
            "Write a Python function that reverses a string" to "Code",
            "Give me three tips to sleep better" to "Conseils",
            "Tell me a short story about a cat" to "Histoire",
        )
        for ((prompt, tag) in suggestions) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(cSurface, 16, cStroke)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isClickable = true
                setOnClickListener { if (ready && !generating) send(prompt) }
            }
            card.addView(text(tag.uppercase(), 10.5f, cAccent, bold = true).apply { letterSpacing = 0.08f })
            card.addView(text(prompt, 14.5f, cText).apply { setPadding(0, dp(3), 0, 0) })
            box.addView(card, lp(MATCH, WRAP).apply { bottomMargin = dp(10) })
        }
        return ScrollView(this).apply {
            isFillViewport = true
            addView(box, FrameLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun updateModeChip() {
        modeChip.text = if (precise) "◎ Précis" else "✦ Créatif"
        modeChip.setTextColor(if (precise) cText else cAccent)
    }

    private fun setStatus(s: String, color: Int) {
        statusText.text = s
        statusDot.background = rounded(color, 4)
    }

    private fun setSendState() {
        sendBtn.setImageResource(if (generating) R.drawable.ic_stop else R.drawable.ic_send)
        sendBtn.contentDescription = if (generating) "Arrêter" else "Envoyer"
        sendBtn.alpha = if (ready) 1f else 0.4f
    }

    // ---------- modèle ----------

    private fun loadModel() {
        if (Engine.model != null && Engine.tokenizer != null) { onModelReady(); return }
        setStatus("Chargement…", cWarn)
        worker.execute {
            try {
                if (Engine.model == null) {
                    val mm = ModelManager(applicationContext)
                    val file = mm.ensureModel(
                        onStatus = { s -> post { setStatus(s, cWarn) } },
                        onProgress = { done, total ->
                            post {
                                progress.visibility = View.VISIBLE
                                if (total > 0) {
                                    progress.isIndeterminate = false
                                    progress.progress = (done * 1000 / total).toInt()
                                    setStatus("Modèle : ${done / 1_000_000} / ${total / 1_000_000} Mo", cWarn)
                                } else progress.isIndeterminate = true
                            }
                        }
                    )
                    post { setStatus("Initialisation…", cWarn); progress.visibility = View.GONE }
                    Engine.tokenizer = BpeTokenizer(mm.loadTokenizerJson())
                    Engine.model = TrHashModel(file.absolutePath)
                }
                post { onModelReady() }
            } catch (e: Throwable) {
                android.util.Log.e("TrHash", "Échec du chargement", e)
                post {
                    progress.visibility = View.GONE
                    setStatus("Erreur : ${e.javaClass.simpleName}: ${e.message}", cErr)
                }
            }
        }
    }

    private fun onModelReady() {
        ready = true
        progress.visibility = View.GONE
        setStatus("Prêt · hors ligne", cOk)
        setSendState()
        pendingPrompt?.let { pendingPrompt = null; send(it) }
    }

    private fun newChat() {
        if (generating) return
        turns.clear()
        messages.removeAllViews()
        emptyState.visibility = View.VISIBLE
    }

    private fun onSendOrStop() {
        if (generating) { model?.stopRequested = true; return }
        if (!ready) return
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        input.setText("")
        send(t)
    }

    private fun send(textIn: String) {
        emptyState.visibility = View.GONE
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        turns.add(Turn("user", textIn))
        addUserBubble(textIn)
        val assistant = Turn("assistant", "")
        turns.add(assistant)
        val view = addAssistantMessage()
        runGeneration(assistant, view)
    }

    private fun buildPrompt(maxPromptTokens: Int): IntArray {
        var start = 0
        while (true) {
            val ids = encodeTurns(start)
            if (ids.size <= maxPromptTokens || start >= turns.size - 2) return ids.takeLast(maxPromptTokens).toIntArray()
            start += 2
        }
    }

    /** chat_template du modèle : "User:\n…\n\n" / "Assistant:\n…</s>" / "Assistant:\n" pour la réponse. */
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

    private fun runGeneration(turn: Turn, view: TextView) {
        val tok = tokenizer ?: return
        val m = model ?: return
        generating = true
        setSendState()
        setStatus("Génération…", cAccent)
        val cfg = if (precise) GenConfig(temperature = 0f, repetitionPenalty = 1.2f) else GenConfig()
        worker.execute {
            val t0 = System.currentTimeMillis()
            val ids = ArrayList<Int>()
            var shown = ""
            var count = 0
            var error: String? = null
            try {
                val prompt = buildPrompt(CONTEXT - cfg.maxNewTokens)
                m.generate(prompt, cfg) { id ->
                    ids.add(id)
                    count++
                    var t = tok.decode(ids)
                    val cut = t.indexOf("\nUser:")
                    val stop = cut >= 0
                    if (stop) t = t.substring(0, cut)
                    if (!t.endsWith("�")) {
                        shown = t
                        val snap = shown.trimStart()
                        post { view.text = render(snap, streaming = true); scrollDown() }
                    }
                    !stop
                }
            } catch (e: Throwable) {
                android.util.Log.e("TrHash", "Échec de la génération", e)
                error = "${e.javaClass.simpleName}: ${e.message}"
            }
            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1)
            val finalText = shown.trim()
            turn.text = finalText
            val err = error
            post {
                view.text = when {
                    err != null -> render("$finalText\n\n⚠ Erreur : $err", streaming = false)
                    finalText.isEmpty() -> render("(pas de réponse)", streaming = false)
                    else -> render(finalText, streaming = false)
                }
                generating = false
                setSendState()
                if (err != null) setStatus("Erreur pendant la génération", cErr)
                else setStatus("Prêt · $count tokens · %.1f tok/s".format(count * 1000.0 / dt), cOk)
                scrollDown()
            }
        }
    }

    // ---------- messages ----------

    private fun addUserBubble(t: String) {
        val tv = text(t, 15f, Color.WHITE).apply {
            setTextIsSelectable(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = gradient(18)
        }
        messages.addView(tv, lp(WRAP, WRAP).apply {
            gravity = Gravity.END
            topMargin = dp(14)
            leftMargin = dp(56)
        })
        scrollDown()
    }

    private fun addAssistantMessage(): TextView {
        val block = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(ImageView(this).apply { setImageResource(R.drawable.ic_logo) }, lp(dp(20), dp(20)))
        head.addView(text("TR-HASH", 12.5f, cMuted, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
        block.addView(head)
        val body = text("", 15.5f, cText).apply {
            setTextIsSelectable(true)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(2), dp(8), 0, 0)
            this.text = render("", streaming = true)
        }
        block.addView(body, lp(MATCH, WRAP))
        messages.addView(block, lp(MATCH, WRAP).apply { topMargin = dp(18); rightMargin = dp(8) })
        scrollDown()
        return body
    }

    /** Mini-rendu markdown : blocs ``` , `code`, **gras**, listes. */
    private fun render(src: String, streaming: Boolean): CharSequence {
        val sb = SpannableStringBuilder()
        val parts = src.split("```")
        for ((i, part) in parts.withIndex()) {
            if (i % 2 == 1) {
                // Bloc de code : on retire la ligne de langage
                val code = part.substringAfter('\n', part).trimEnd('\n')
                if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
                val s = sb.length
                sb.append(code.lines().joinToString("\n") { " $it " })
                val e = sb.length
                sb.setSpan(TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(BackgroundColorSpan(cSurface2), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(cCode), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RelativeSizeSpan(0.88f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append('\n')
            } else {
                appendInline(sb, part)
            }
        }
        if (streaming) {
            val s = sb.length
            sb.append(" ●")
            sb.setSpan(ForegroundColorSpan(cAccent), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private fun appendInline(sb: SpannableStringBuilder, text: String) {
        val lines = text.split('\n')
        for ((li, rawLine) in lines.withIndex()) {
            var line = rawLine
            val trimmed = line.trimStart()
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) line = "  •  " + trimmed.substring(2)
            var heading = false
            if (trimmed.startsWith("#")) { line = trimmed.trimStart('#').trim(); heading = true }
            val lineStart = sb.length
            var i = 0
            while (i < line.length) {
                when {
                    line.startsWith("**", i) -> {
                        val end = line.indexOf("**", i + 2)
                        if (end < 0) { sb.append(line.substring(i)); i = line.length } else {
                            val s = sb.length
                            sb.append(line.substring(i + 2, end))
                            sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            i = end + 2
                        }
                    }
                    line[i] == '`' -> {
                        val end = line.indexOf('`', i + 1)
                        if (end < 0) { sb.append(line.substring(i)); i = line.length } else {
                            val s = sb.length
                            sb.append(line.substring(i + 1, end))
                            sb.setSpan(TypefaceSpan("monospace"), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            sb.setSpan(BackgroundColorSpan(cSurface2), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            sb.setSpan(ForegroundColorSpan(cCode), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            i = end + 1
                        }
                    }
                    else -> { sb.append(line[i]); i++ }
                }
            }
            if (heading && sb.length > lineStart) {
                sb.setSpan(StyleSpan(Typeface.BOLD), lineStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RelativeSizeSpan(1.1f), lineStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (li < lines.size - 1) sb.append('\n')
        }
    }

    private fun scrollDown() {
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        // Le modèle et le thread restent vivants (Engine) ; on arrête juste une génération en cours.
        if (generating) model?.stopRequested = true
        super.onDestroy()
    }

    companion object {
        const val CONTEXT = 2048
    }
}
