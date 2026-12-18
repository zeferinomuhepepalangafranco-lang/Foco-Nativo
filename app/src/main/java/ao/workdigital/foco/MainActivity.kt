package ao.workdigital.foco

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private class Res(val key: String, val label: String, val quality: Quality, val defaultMb: Int)

    private val resList = listOf(
        Res("480", "480p SD", Quality.SD, 4),
        Res("720", "720p HD", Quality.HD, 9),
        Res("1080", "1080p Full HD", Quality.FHD, 19),
        Res("4k", "4K Ultra HD", Quality.UHD, 60)
    )

    // cores
    private val cBg = Color.parseColor("#0E1013")
    private val cPanel = Color.parseColor("#171A1F")
    private val cBtn = Color.parseColor("#22262D")
    private val cYellow = Color.parseColor("#F5C84B")
    private val cGreen = Color.parseColor("#1F5A45")
    private val cText = Color.parseColor("#EDEFF2")
    private val cMuted = Color.parseColor("#8A919C")
    private val cRed = Color.parseColor("#E5484D")

    private lateinit var prefs: SharedPreferences

    // camara
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var cameraOn = false
    private var useFront = true
    private var isRecording = false
    private var isPaused = false
    private var recElapsedMs = 0L
    private var recBytes = 0L

    // views
    private lateinit var previewView: PreviewView
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var btnCamera: Button
    private lateinit var btnRecord: Button
    private lateinit var btnPause: Button
    private lateinit var btnStop: Button
    private lateinit var btnFlip: Button
    private lateinit var btnSettings: Button
    private lateinit var btnFull: Button
    private lateinit var header: View
    private lateinit var panel: View
    private lateinit var nav: View
    private lateinit var promptScroll: ScrollView
    private lateinit var promptText: TextView
    private lateinit var promptBox: View
    private lateinit var pages: List<View>
    private lateinit var navItems: List<LinearLayout>
    private lateinit var recList: LinearLayout
    private lateinit var stateText: TextView
    private lateinit var root: FrameLayout
    private var currentPage = 0
    private var fullscreen = false

    // teleponto
    private var scrolling = false
    private var scrollPos = 0f
    private var lastFrame = 0L
    private val scrollRunnable = object : Runnable {
        override fun run() {
            if (!scrolling) return
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrame == 0L) 16L else now - lastFrame
            lastFrame = now
            scrollPos += prefs.getInt("speed", 40) * dp(1) * dt / 1000f
            promptScroll.scrollTo(0, scrollPos.toInt())
            promptScroll.postOnAnimation(this)
        }
    }

    private val permLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasCameraPermission()) startCamera() else {
            toast("Sem permissão de câmara não consigo iniciar.")
        }
        refreshUi()
    }

    // ---------------------------------------------------------------- ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("foco", MODE_PRIVATE)
        useFront = prefs.getBoolean("front", true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        buildUi()
        showPage(0)
        refreshUi()
    }

    override fun onDestroy() {
        scrolling = false
        recording?.stop()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- UI

    private fun dp(v: Int): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    )

    private fun dpi(v: Int): Int = dp(v).toInt()

    private fun round(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun makeButton(text: String, bg: Int, fg: Int = cText): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextColor(fg)
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        stateListAnimator = null
        background = round(bg, 16)
        setPadding(dpi(4), 0, dpi(4), 0)
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
    }

    private fun row(vararg views: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { v ->
            addView(v, LinearLayout.LayoutParams(0, dpi(44), 1f).apply {
                setMargins(dpi(3), dpi(3), dpi(3), dpi(3))
            })
        }
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(cBg) }
        setContentView(root)

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))

        val content = FrameLayout(this)
        column.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        // ---- pagina 0: camara
        val camPage = FrameLayout(this)
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        camPage.addView(previewView, FrameLayout.LayoutParams(-1, -1))

        // teleponto (nao e gravado: e apenas uma View por cima da pre-visualizacao)
        promptBox = FrameLayout(this).apply { background = round(Color.parseColor("#88000000"), 20) }
        promptScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) {
                    post { scrollPos = scrollY.toFloat() }
                }
                false
            }
        }
        promptText = TextView(this).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_HORIZONTAL
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            setPadding(dpi(16), dpi(16), dpi(16), dpi(220))
        }
        promptScroll.addView(promptText, ViewGroup.LayoutParams(-1, -2))
        (promptBox as FrameLayout).addView(promptScroll, FrameLayout.LayoutParams(-1, -1))
        val screenH = resources.displayMetrics.heightPixels
        camPage.addView(promptBox, FrameLayout.LayoutParams(-1, (screenH * 0.36f).toInt()).apply {
            setMargins(dpi(12), dpi(70), dpi(12), 0)
        })

        // cabecalho
        header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
            val logo = FrameLayout(this@MainActivity).apply { background = round(cYellow, 10) }
            val dot = View(this@MainActivity).apply { background = round(Color.parseColor("#111111"), 6) }
            logo.addView(dot, FrameLayout.LayoutParams(dpi(12), dpi(12), Gravity.CENTER))
            addView(logo, LinearLayout.LayoutParams(dpi(34), dpi(34)))
            val title = TextView(this@MainActivity).apply {
                text = "FOCO / câmera"
                setTextColor(cText)
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dpi(10), 0, 0, 0)
            }
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            val pill = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = round(Color.parseColor("#CC171A1F"), 20)
                setPadding(dpi(12), dpi(7), dpi(12), dpi(7))
            }
            statusDot = View(this@MainActivity)
            pill.addView(statusDot, LinearLayout.LayoutParams(dpi(8), dpi(8)).apply { rightMargin = dpi(8) })
            statusText = TextView(this@MainActivity).apply { setTextColor(cText); textSize = 12f }
            pill.addView(statusText)
            addView(pill)
        }
        camPage.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // painel de controlos
        btnCamera = makeButton("Iniciar câmera", cYellow, Color.parseColor("#1A1300"))
        btnRecord = makeButton("● Gravar", cGreen)
        btnPause = makeButton("❚❚ Pausar", cBtn)
        btnStop = makeButton("■ Parar", cBtn)
        btnFlip = makeButton("↻ Virar", cBtn)
        btnSettings = makeButton("⚙ Ajustes", cBtn)
        btnFull = makeButton("⛶ Ecrã inteiro", cBtn)
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Color.parseColor("#EE171A1F"), 26)
            setPadding(dpi(8), dpi(8), dpi(8), dpi(8))
            addView(row(btnCamera, btnRecord, btnPause, btnStop))
            addView(row(btnFlip, btnSettings, btnFull, View(this@MainActivity)))
        }
        camPage.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dpi(10), 0, dpi(10), dpi(8))
        })

        btnCamera.setOnClickListener { onCameraButton() }
        btnRecord.setOnClickListener { showRecordDialog() }
        btnPause.setOnClickListener { togglePauseRecording() }
        btnStop.setOnClickListener { recording?.stop() }
        btnFlip.setOnClickListener {
            useFront = !useFront
            prefs.edit().putBoolean("front", useFront).apply()
            if (cameraOn) bindCamera()
        }
        btnSettings.setOnClickListener { showSettingsDialog() }
        btnFull.setOnClickListener { setFullscreen(!fullscreen) }

        // ---- pagina 1: teleponto
        val promptPage = buildPromptPage()
        // ---- pagina 2: gravacoes
        val recPage = ScrollView(this)
        recList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(16), dpi(70), dpi(16), dpi(16))
        }
        recPage.addView(recList, ViewGroup.LayoutParams(-1, -2))
        // ---- pagina 3: estado
        val statePage = ScrollView(this)
        stateText = TextView(this).apply {
            setTextColor(cText)
            textSize = 15f
            setLineSpacing(0f, 1.3f)
            setPadding(dpi(20), dpi(80), dpi(20), dpi(20))
        }
        statePage.addView(stateText, ViewGroup.LayoutParams(-1, -2))

        pages = listOf(camPage, promptPage, recPage, statePage)
        pages.forEach { content.addView(it, FrameLayout.LayoutParams(-1, -1)) }

        // ---- navegacao inferior
        val labels = listOf("Câmara" to "●", "Teleponto" to "☰", "Gravações" to "▣", "Estado" to "⚡")
        navItems = labels.mapIndexed { i, (label, icon) ->
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                tag = label
                addView(TextView(this@MainActivity).apply {
                    text = icon; textSize = 16f; gravity = Gravity.CENTER; setTextColor(cText)
                })
                addView(TextView(this@MainActivity).apply {
                    text = label; textSize = 11f; gravity = Gravity.CENTER; setTextColor(cText)
                })
                setOnClickListener { showPage(i) }
            }
        }
        nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(cPanel, 26)
            setPadding(dpi(6), dpi(6), dpi(6), dpi(6))
            navItems.forEach { addView(it, LinearLayout.LayoutParams(0, dpi(56), 1f).apply { setMargins(dpi(3), 0, dpi(3), 0) }) }
        }
        column.addView(nav, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dpi(10), dpi(4), dpi(10), dpi(6)) })

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }

        applyPromptStyle()
    }

    private fun buildPromptPage(): View {
        val sv = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(16), dpi(70), dpi(16), dpi(16))
        }
        sv.addView(box, ViewGroup.LayoutParams(-1, -2))

        box.addView(label("Texto do teleponto"))
        val edit = EditText(this).apply {
            setText(prefs.getString("text", DEFAULT_TEXT))
            setTextColor(cText)
            setHintTextColor(cMuted)
            hint = "Escreve ou cola aqui o teu texto"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP
            minLines = 6
            setPadding(dpi(12), dpi(12), dpi(12), dpi(12))
            background = round(cPanel, 16)
        }
        box.addView(edit, LinearLayout.LayoutParams(-1, -2))

        box.addView(label("Velocidade do texto"))
        val speed = SeekBar(this).apply { max = 190; progress = prefs.getInt("speed", 40) - 10 }
        box.addView(speed)
        val speedLbl = label("")
        box.addView(speedLbl)

        box.addView(label("Tamanho da letra"))
        val size = SeekBar(this).apply { max = 32; progress = prefs.getInt("size", 28) - 16 }
        box.addView(size)
        val sizeLbl = label("")
        box.addView(sizeLbl)

        fun upd() {
            speedLbl.text = "${speed.progress + 10} px/seg"
            sizeLbl.text = "${size.progress + 16} sp"
        }
        upd()
        val l = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { upd() }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        speed.setOnSeekBarChangeListener(l)
        size.setOnSeekBarChangeListener(l)

        val apply = makeButton("Aplicar texto", cYellow, Color.parseColor("#1A1300"))
        val test = makeButton("Testar na câmara", cBtn)
        box.addView(row(apply, test))
        apply.setOnClickListener {
            prefs.edit()
                .putString("text", edit.text.toString())
                .putInt("speed", speed.progress + 10)
                .putInt("size", size.progress + 16)
                .apply()
            applyPromptStyle()
            toast("Texto aplicado")
        }
        test.setOnClickListener {
            apply.performClick()
            resetPrompt()
            showPage(0)
            startPromptScroll()
        }
        return sv
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        setTextColor(cMuted)
        textSize = 13f
        setPadding(0, dpi(14), 0, dpi(4))
    }

    private fun applyPromptStyle() {
        promptText.text = prefs.getString("text", DEFAULT_TEXT)
        promptText.textSize = prefs.getInt("size", 28).toFloat()
        promptBox.visibility = if (prefs.getBoolean("prompt_on", true)) View.VISIBLE else View.GONE
    }

    private fun startPromptScroll() {
        if (scrolling) return
        scrolling = true
        lastFrame = 0L
        promptScroll.postOnAnimation(scrollRunnable)
    }

    private fun stopPromptScroll() {
        scrolling = false
    }

    private fun resetPrompt() {
        scrolling = false
        scrollPos = 0f
        promptScroll.scrollTo(0, 0)
    }

    private fun showPage(i: Int) {
        currentPage = i
        pages.forEachIndexed { idx, v -> v.visibility = if (idx == i) View.VISIBLE else View.GONE }
        navItems.forEachIndexed { idx, item ->
            item.background = if (idx == i) round(Color.parseColor("#2B2F37"), 18) else null
            item.alpha = if (idx == i) 1f else 0.6f
        }
        if (i == 2) loadRecordings()
        if (i == 3) refreshState()
    }

    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        val c = WindowInsetsControllerCompat(window, window.decorView)
        if (on) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
        nav.visibility = if (on) View.GONE else View.VISIBLE
        header.visibility = if (on) View.GONE else View.VISIBLE
        btnFull.text = if (on) "⛶ Sair" else "⛶ Ecrã inteiro"
    }

    private fun setEnabledLook(b: Button, enabled: Boolean) {
        b.isEnabled = enabled
        b.alpha = if (enabled) 1f else 0.4f
    }

    private fun refreshUi() {
        val perm = hasCameraPermission()
        when {
            isRecording && isPaused -> setStatus(Color.parseColor("#F5A623"), "Em pausa · ${fmtTime(recElapsedMs)}")
            isRecording -> setStatus(cRed, "A gravar · ${fmtTime(recElapsedMs)} · ${fmtMb(recBytes)}")
            cameraOn -> setStatus(Color.parseColor("#3DD68C"), "Câmara pronta")
            !perm -> setStatus(cMuted, "Permissão necessária")
            else -> setStatus(cMuted, "Câmara desligada")
        }
        btnCamera.text = if (cameraOn) "Parar câmera" else "Iniciar câmera"
        setEnabledLook(btnCamera, !isRecording)
        setEnabledLook(btnRecord, cameraOn && !isRecording)
        setEnabledLook(btnPause, isRecording)
        btnPause.text = if (isPaused) "▶ Retomar" else "❚❚ Pausar"
        setEnabledLook(btnStop, isRecording)
        setEnabledLook(btnFlip, cameraOn && !isRecording)
        if (currentPage == 3) refreshState()
    }

    private fun setStatus(color: Int, text: String) {
        statusDot.background = round(color, 4)
        statusText.text = text
    }

    // ---------------------------------------------------------------- camara

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasMicPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun onCameraButton() {
        if (cameraOn) {
            cameraProvider?.unbindAll()
            cameraOn = false
            camera = null
            refreshUi()
            return
        }
        val need = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT <= 28) need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startCamera() else permLauncher.launch(missing.toTypedArray())
    }

    private fun startCamera() {
        bindCamera()
    }

    private fun selectedRes(): Res =
        resList[prefs.getInt("sel_res", 2).coerceIn(0, resList.size - 1)]

    private fun mbFor(r: Res): Int = prefs.getInt("mb_" + r.key, r.defaultMb)

    /** 1 MB = 1 048 576 bytes. O audio ocupa ~96 kbps do total. */
    private fun videoBitrate(mbPerMin: Int): Int {
        val total = mbPerMin * 1048576L * 8L / 60L
        return max(150_000L, total - 96_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun bindCamera(onBound: (() -> Unit)? = null) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val res = selectedRes()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(res.quality, FallbackStrategy.lowerQualityOrHigherThan(res.quality))
                    )
                    .setTargetVideoEncodingBitRate(videoBitrate(mbFor(res)))
                    .build()
                videoCapture = VideoCapture.withOutput(recorder)
                val selector = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview, videoCapture)
                cameraOn = true
                refreshUi()
                onBound?.invoke()
            } catch (e: Exception) {
                cameraOn = false
                toast("Erro ao iniciar a câmera: ${e.message}")
                refreshUi()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------------------------------------------------------------- gravacao

    private fun showRecordDialog() {
        if (!cameraOn) {
            toast("Inicia a câmera primeiro.")
            return
        }
        val info = camera?.cameraInfo
        fun supported(r: Res) = info == null || QualitySelector.isQualitySupported(info, r.quality)

        val mbs = resList.map { mbFor(it) }.toMutableList()
        var sel = prefs.getInt("sel_res", 2).coerceIn(0, resList.size - 1)
        if (!supported(resList[sel])) {
            sel = resList.indices.lastOrNull { supported(resList[it]) && it <= sel }
                ?: resList.indices.firstOrNull { supported(resList[it]) } ?: sel
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(22), dpi(10), dpi(22), dpi(4))
        }
        box.addView(TextView(this).apply {
            text = "Escolhe a qualidade. O tamanho por minuto é uma estimativa."
            setTextColor(cMuted); textSize = 13f
        })

        val group = RadioGroup(this)
        val radios = ArrayList<RadioButton>()
        val summary = TextView(this).apply { setTextColor(cText); textSize = 13f; setPadding(0, dpi(10), 0, 0) }
        val seekLbl = TextView(this).apply { setTextColor(cMuted); textSize = 13f; setPadding(0, dpi(14), 0, 0) }
        val seek = SeekBar(this).apply { max = 199 }

        fun radioText(i: Int) = "${resList[i].label}   ·   ~${mbs[i]} MB/min"
        fun updateSummary() {
            val mb = mbs[sel]
            val mbps = videoBitrate(mb) / 1_000_000.0
            val free = freeBytes()
            val mins = if (mb > 0) (free / 1048576.0 / mb).toInt() else 0
            seekLbl.text = "Ajustar tamanho: $mb MB por minuto"
            summary.text = "10 min ≈ ${mb * 10} MB   ·   1 hora ≈ ${mb * 60} MB\n" +
                "Bitrate de vídeo ≈ ${"%.2f".format(Locale.US, mbps)} Mbps\n" +
                "Espaço livre chega para ~$mins min"
        }

        resList.forEachIndexed { i, r ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = radioText(i)
                setTextColor(cText)
                isEnabled = supported(r)
                if (!isEnabled) { text = "${r.label}   ·   (não suportado)"; alpha = 0.4f }
            }
            radios.add(rb)
            group.addView(rb)
        }
        radios[sel].isChecked = true
        seek.progress = mbs[sel] - 1
        group.setOnCheckedChangeListener { _, id ->
            val idx = radios.indexOfFirst { it.id == id }
            if (idx >= 0) {
                sel = idx
                seek.progress = mbs[sel] - 1
                updateSummary()
            }
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                mbs[sel] = p + 1
                radios[sel].text = radioText(sel)
                updateSummary()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        box.addView(group)
        box.addView(seekLbl)
        box.addView(seek)
        box.addView(summary)
        updateSummary()

        AlertDialog.Builder(this)
            .setTitle("Como queres gravar?")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Gravar") { _, _ ->
                val e = prefs.edit().putInt("sel_res", sel)
                resList.forEachIndexed { i, r -> e.putInt("mb_" + r.key, mbs[i]) }
                e.apply()
                bindCamera { startRecording() }
            }
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        val vc = videoCapture ?: return
        val name = "Foco_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Foco")
        }
        val opts = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv)
            .build()
        var pending = vc.output.prepareRecording(this, opts)
        if (prefs.getBoolean("mic", true) && hasMicPermission()) pending = pending.withAudioEnabled()

        recElapsedMs = 0L
        recBytes = 0L
        recording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> {
                    isRecording = true
                    isPaused = false
                    resetPrompt()
                    startPromptScroll()
                    refreshUi()
                }
                is VideoRecordEvent.Pause -> { isPaused = true; stopPromptScroll(); refreshUi() }
                is VideoRecordEvent.Resume -> { isPaused = false; startPromptScroll(); refreshUi() }
                is VideoRecordEvent.Status -> {
                    recElapsedMs = ev.recordingStats.recordedDurationNanos / 1_000_000L
                    recBytes = ev.recordingStats.numBytesRecorded
                    refreshUi()
                }
                is VideoRecordEvent.Finalize -> {
                    isRecording = false
                    isPaused = false
                    recording = null
                    stopPromptScroll()
                    if (ev.hasError()) {
                        toast("Erro ao gravar (código ${ev.error})")
                    } else {
                        toast("Gravação guardada · ${fmtMb(recBytes)}")
                    }
                    refreshUi()
                    if (currentPage == 2) loadRecordings()
                }
                else -> {}
            }
        }
    }

    private fun togglePauseRecording() {
        val r = recording ?: return
        if (isPaused) r.resume() else r.pause()
    }

    // ---------------------------------------------------------------- ajustes

    private fun showSettingsDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(22), dpi(10), dpi(22), dpi(4))
        }
        box.addView(TextView(this).apply {
            text = "Tamanho alvo por minuto de cada resolução (MB/min). Valores baixos = ficheiros pequenos, mas menos qualidade."
            setTextColor(cMuted); textSize = 13f
        })
        val values = resList.map { mbFor(it) }.toMutableList()
        resList.forEachIndexed { i, r ->
            val lbl = TextView(this).apply { setTextColor(cText); textSize = 14f; setPadding(0, dpi(14), 0, 0) }
            fun upd() { lbl.text = "${r.label}: ${values[i]} MB/min" }
            upd()
            val sb = SeekBar(this).apply { max = 199; progress = values[i] - 1 }
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { values[i] = p + 1; upd() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
            box.addView(lbl); box.addView(sb)
        }
        val mic = CheckBox(this).apply {
            text = "Gravar áudio (microfone)"
            setTextColor(cText)
            isChecked = prefs.getBoolean("mic", true)
        }
        val tele = CheckBox(this).apply {
            text = "Mostrar teleponto na câmara"
            setTextColor(cText)
            isChecked = prefs.getBoolean("prompt_on", true)
        }
        box.addView(mic, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(16) })
        box.addView(tele)

        AlertDialog.Builder(this)
            .setTitle("Ajustes")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val e = prefs.edit()
                resList.forEachIndexed { i, r -> e.putInt("mb_" + r.key, values[i]) }
                e.putBoolean("mic", mic.isChecked).putBoolean("prompt_on", tele.isChecked).apply()
                applyPromptStyle()
                toast("Ajustes guardados")
            }
            .show()
    }

    // ---------------------------------------------------------------- gravacoes

    private fun loadRecordings() {
        recList.removeAllViews()
        recList.addView(TextView(this).apply {
            text = "Gravações"
            setTextColor(cText); textSize = 20f; typeface = Typeface.DEFAULT_BOLD
        })
        var count = 0
        try {
            val proj = arrayOf(
                MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DURATION
            )
            contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj,
                MediaStore.Video.Media.DISPLAY_NAME + " LIKE ?", arrayOf("Foco_%"),
                MediaStore.Video.Media.DATE_ADDED + " DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    count++
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                    addRecordingRow(uri, c.getString(1) ?: "video", c.getLong(2), c.getLong(3))
                }
            }
        } catch (e: Exception) {
            toast("Não consegui listar as gravações")
        }
        if (count == 0) {
            recList.addView(TextView(this).apply {
                text = "Ainda não tens gravações. Elas ficam na galeria, na pasta Movies/Foco."
                setTextColor(cMuted); textSize = 14f; setPadding(0, dpi(16), 0, 0)
            })
        }
    }

    private fun addRecordingRow(uri: android.net.Uri, name: String, size: Long, durMs: Long) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(cPanel, 18)
            setPadding(dpi(14), dpi(12), dpi(14), dpi(12))
        }
        card.addView(TextView(this).apply { text = name; setTextColor(cText); textSize = 14f; typeface = Typeface.DEFAULT_BOLD })
        card.addView(TextView(this).apply {
            text = "${fmtMb(size)}  ·  ${fmtTime(durMs)}"
            setTextColor(cMuted); textSize = 13f
        })
        val open = makeButton("Ver", cBtn)
        val share = makeButton("Partilhar", cBtn)
        card.addView(row(open, share))
        open.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
        share.setOnClickListener {
            val i = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Partilhar vídeo"))
        }
        recList.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
    }

    // ---------------------------------------------------------------- estado

    private fun freeBytes(): Long = try {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    } catch (e: Exception) { 0L }

    private fun refreshState() {
        val r = selectedRes()
        val mb = mbFor(r)
        val mins = if (mb > 0) (freeBytes() / 1048576.0 / mb).toInt() else 0
        stateText.text = buildString {
            append("Estado\n\n")
            append("Permissão de câmara: ${if (hasCameraPermission()) "OK" else "em falta"}\n")
            append("Permissão de microfone: ${if (hasMicPermission()) "OK" else "em falta"}\n")
            append("Câmera: ${if (cameraOn) "ligada (${if (useFront) "frontal" else "traseira"})" else "desligada"}\n")
            append("Gravação: ${if (isRecording) (if (isPaused) "em pausa" else "a gravar") else "parada"}\n\n")
            append("Qualidade escolhida: ${r.label}\n")
            append("Tamanho alvo: ~$mb MB/min\n")
            append("Espaço livre: ${fmtMb(freeBytes())}\n")
            append("Dá para gravar ~$mins min nesta qualidade\n")
        }
    }

    // ---------------------------------------------------------------- utilitarios

    private fun fmtTime(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(Locale.US, s / 60, s % 60)
    }

    private fun fmtMb(bytes: Long): String {
        val mb = bytes / 1048576.0
        return if (mb >= 1024) "%.2f GB".format(Locale.US, mb / 1024) else "%.1f MB".format(Locale.US, mb)
    }

    companion object {
        private const val DEFAULT_TEXT =
            "Olá! Estou a gravar com o Foco. O texto passa no ecrã para eu conseguir ler, mas não aparece no vídeo final."
    }
}
