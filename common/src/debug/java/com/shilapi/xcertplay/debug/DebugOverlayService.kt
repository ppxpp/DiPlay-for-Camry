package com.shilapi.xcertplay.debug

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.shilapi.xcertplay.StartupActivity
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.progress.ConnectionProgress
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Debug-only floating console (debug source set, never shipped). One floating window hosts a
 * list of debug panels; the first panel, "首页连接状态", pushes fabricated states into the
 * startup page so every state can be inspected on a phone without a car.
 *
 * Show / hide:
 *   adb shell appops set com.gtmc.app.fengyunyx.b819 SYSTEM_ALERT_WINDOW allow
 *   adb shell am broadcast -a com.shilapi.xcertplay.debug.OVERLAY \
 *     -p com.gtmc.app.fengyunyx.b819 --ez show true
 */
class DebugOverlayService : Service() {
    private enum class Screen { BALL, MENU, STARTUP_STATE }

    private lateinit var windowManager: WindowManager
    private var content: LinearLayout? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var screen = Screen.BALL
    private var scenario = StartupUiMock.IDLE
    private var step = 0
    private val playbackHandler = Handler(Looper.getMainLooper())
    private var playingTransport: CarPlayTransport? = null
    private var playbackFrames: List<StartupUiMock.PlaybackFrame> = emptyList()
    private var playbackIndex = 0
    private var playbackAttemptStartedAtMs: Long? = null
    private val playbackRunnable = Runnable { advancePlayback() }

    private companion object {
        const val PANEL_WIDTH_DP = 160
    }

    private val panelBg = 0xF2141C28.toInt()
    private val border = 0xFF2E3D52.toInt()
    private val buttonBg = 0xFF1F2A3A.toInt()
    private val accent = 0xFFA6C8FF.toInt()
    private val onAccent = 0xFF0C111B.toInt()
    private val textColor = 0xFFE6EDF7.toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (content == null) showOverlay()
        return START_STICKY
    }

    override fun onDestroy() {
        stopPlayback()
        content?.let { runCatching { windowManager.removeView(it) } }
        content = null
        windowParams = null
        super.onDestroy()
    }

    private fun showOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val view = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(24)
            y = dp(96)
        }
        windowManager.addView(view, params)
        content = view
        windowParams = params
        render()
    }

    // ------------------------------------------------------------------ rendering

    private fun render() {
        val root = content ?: return
        root.removeAllViews()
        when (screen) {
            Screen.BALL -> root.addView(buildBall())
            Screen.MENU -> root.addView(buildMenu())
            Screen.STARTUP_STATE -> root.addView(buildStartupStatePanel())
        }
        // The ball is tiny; panels are deliberately narrow and wrap their content so only a
        // small corner of the page is covered.
        windowParams?.let { params ->
            params.width = if (screen == Screen.BALL) WindowManager.LayoutParams.WRAP_CONTENT else dp(PANEL_WIDTH_DP)
            params.height = WindowManager.LayoutParams.WRAP_CONTENT
            runCatching { windowManager.updateViewLayout(root, params) }
        }
    }

    private fun buildBall(): View {
        val ball = TextView(this).apply {
            text = "调试"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(textColor)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = rounded(0xE61F2A3A.toInt(), accent, 13)
            contentDescription = "DiPlay 调试面板"
        }
        attachDrag(ball) { screen = Screen.MENU; render() }
        return ball
    }

    private fun buildMenu(): View {
        val column = panelColumn()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("调试面板", 12f, textColor, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(chip("—", textColor, buttonBg) {
            stopPlayback()
            screen = Screen.BALL
            render()
        })
        header.addView(
            chip("✕", textColor, buttonBg) { stopSelf() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
        )
        column.addView(header, LinearLayout.LayoutParams(-1, -2))

        column.addView(separator(), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(5)
            bottomMargin = dp(5)
        })

        val entry = rowButton("首页连接状态", chevron = true) {
            stopPlayback()
            scenario = StartupUiMock.IDLE
            step = 0
            screen = Screen.STARTUP_STATE
            render()
        }
        column.addView(entry, LinearLayout.LayoutParams(-1, -2))
        return column
    }

    private fun buildStartupStatePanel(): View {
        val column = panelColumn()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(chip("‹", textColor, buttonBg) {
            stopPlayback()
            screen = Screen.MENU
            render()
        })
        header.addView(label("连接状态", 12f, textColor, bold = true).apply {
            setPadding(dp(5), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(chip("✕", textColor, buttonBg) { stopSelf() })
        column.addView(header, LinearLayout.LayoutParams(-1, -2))

        column.addView(separator(), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        })

        // 7 single states + 2 scripted full-flow play buttons = a 3x3 compact grid.
        val cells = mutableListOf<Pair<String, () -> Unit>>()
        StartupUiMock.scenarios.forEach { (id, title) ->
            cells += title to { applyScenario(id) }
        }
        val wirelessPlaying = playingTransport == CarPlayTransport.WIRELESS
        val wiredPlaying = playingTransport == CarPlayTransport.WIRED
        cells += (if (wirelessPlaying) "■无线" else "▶无线") to { togglePlayback(CarPlayTransport.WIRELESS) }
        cells += (if (wiredPlaying) "■USB" else "▶USB") to { togglePlayback(CarPlayTransport.WIRED) }
        cells.chunked(3).forEachIndexed { rowIndex, rowCells ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                if (rowIndex > 0) setPadding(0, dp(3), 0, 0)
            }
            rowCells.forEachIndexed { index, (title, onClick) ->
                val selected = when (title) {
                    "■无线" -> true
                    "■USB" -> true
                    else -> scenario == StartupUiMock.scenarios.getOrNull(rowIndex * 3 + index)?.first
                }
                val button = stateButton(title, selected, onClick)
                row.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index > 0) marginStart = dp(3)
                })
            }
            repeat(3 - rowCells.size) { index ->
                row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f).apply {
                    if (rowCells.isNotEmpty() || index > 0) marginStart = dp(3)
                })
            }
            column.addView(row, LinearLayout.LayoutParams(-1, -2))
        }

        // One footer row: step navigation on the left (only while connecting), page actions on the right.
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, 0)
        }
        val stepTotal = StartupUiMock.stepCount(scenario)
        if (stepTotal > 0) {
            val stepRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            stepRow.addView(miniChip("−") { changeStep(-1) })
            stepRow.addView(
                label("${(step + 1).coerceIn(1, stepTotal)}/$stepTotal", 10f, textColor, bold = true).apply {
                    gravity = Gravity.CENTER
                    minWidth = dp(24)
                },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(2); marginEnd = dp(2) },
            )
            stepRow.addView(miniChip("+") { changeStep(1) })
            footer.addView(stepRow, LinearLayout.LayoutParams(0, -2, 1f))
        } else {
            footer.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        }
        footer.addView(
            miniChip("启动页") { bringStartupToFront() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) },
        )
        footer.addView(
            miniChip("退出") {
                stopPlayback()
                ConnectionOrchestrator.debugClearPreview()
                scenario = StartupUiMock.IDLE
                step = 0
                render()
            },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(3) },
        )
        column.addView(footer, LinearLayout.LayoutParams(-1, -2))

        return column
    }

    // ------------------------------------------------------------------ actions

    private fun applyScenario(id: String) {
        stopPlayback()
        val total = StartupUiMock.stepCount(id)
        val nextStep = if (total > 0) {
            val default = StartupUiMock.defaultStep(id)
            if (scenario == id) step.coerceIn(0, total - 1) else default
        } else {
            0
        }
        scenario = id
        step = nextStep
        ConnectionOrchestrator.debugPreview(StartupUiMock.state(id, step))
        render()
        bringStartupToFront()
    }

    private fun changeStep(delta: Int) {
        stopPlayback()
        val total = StartupUiMock.stepCount(scenario)
        if (total <= 0) return
        step = (step + delta).coerceIn(0, total - 1)
        ConnectionOrchestrator.debugPreview(StartupUiMock.state(scenario, step))
        render()
    }

    /** Play (or stop) the scripted full connection flow: idle, permissions, every step, connected. */
    private fun togglePlayback(transport: CarPlayTransport) {
        if (playingTransport == transport) {
            stopPlayback()
            render()
            return
        }
        stopPlayback()
        playingTransport = transport
        playbackFrames = StartupUiMock.playbackFrames(transport)
        playbackIndex = 0
        playbackAttemptStartedAtMs = null
        bringStartupToFront()
        showPlaybackFrame()
        render()
    }

    private fun showPlaybackFrame() {
        val frame = playbackFrames.getOrNull(playbackIndex) ?: return
        val connecting = frame.scenario == StartupUiMock.CONNECTING_WIRELESS ||
            frame.scenario == StartupUiMock.CONNECTING_WIRED
        if (connecting && playbackAttemptStartedAtMs == null) {
            playbackAttemptStartedAtMs = ConnectionProgress.monotonicMillis()
        }
        val keepsAttemptClock = connecting ||
            frame.scenario == StartupUiMock.RUNNING_WIRELESS ||
            frame.scenario == StartupUiMock.RUNNING_WIRED
        scenario = frame.scenario
        step = frame.step
        ConnectionOrchestrator.debugPreview(
            StartupUiMock.state(
                frame.scenario,
                frame.step,
                if (keepsAttemptClock) playbackAttemptStartedAtMs else null,
            ),
        )
        playbackHandler.removeCallbacks(playbackRunnable)
        playbackHandler.postDelayed(playbackRunnable, frame.holdMs)
    }

    private fun advancePlayback() {
        if (playingTransport == null) return
        playbackIndex += 1
        if (playbackIndex >= playbackFrames.size) {
            stopPlayback()
            render()
            return
        }
        showPlaybackFrame()
        render()
    }

    private fun stopPlayback() {
        playbackHandler.removeCallbacks(playbackRunnable)
        playingTransport = null
        playbackFrames = emptyList()
        playbackIndex = 0
        playbackAttemptStartedAtMs = null
    }

    private fun bringStartupToFront() {
        val intent = Intent(this, StartupActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        runCatching { startActivity(intent) }
    }

    // ------------------------------------------------------------------ widgets

    private fun panelColumn(): LinearLayout = DragPanel(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(5), dp(8), dp(6))
        background = rounded(panelBg, border, 10)
    }

    private fun stateButton(title: String, selected: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(if (selected) onAccent else textColor)
            setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(2), dp(3), dp(2), dp(3))
            background = rounded(if (selected) accent else buttonBg, if (selected) null else border, 6)
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun rowButton(title: String, chevron: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = if (chevron) "$title   ›" else title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            includeFontPadding = false
            setTextColor(textColor)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = rounded(buttonBg, border, 7)
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun chip(text: String, fg: Int, bg: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            includeFontPadding = false
            setTextColor(fg)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(3), dp(6), dp(3))
            background = rounded(bg, border, 6)
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun miniChip(text: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            includeFontPadding = false
            setTextColor(textColor)
            gravity = Gravity.CENTER
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(5), dp(2), dp(5), dp(2))
            background = rounded(buttonBg, border, 5)
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun separator(): View = View(this).apply { setBackgroundColor(border) }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    private fun rounded(color: Int, stroke: Int?, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    /** Drag the window by [handle]; a tap (no drag) calls [onClick]. */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(handle: View, onClick: (() -> Unit)? = null) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        handle.setOnTouchListener { _, event ->
            val params = windowParams ?: return@setOnTouchListener false
            val root = content ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick?.invoke()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    /**
     * Panel root that is draggable from any point: a gesture that travels past touch slop is
     * intercepted and moves the overlay window, while a plain tap still reaches the button (or
     * header) underneath the finger.
     */
    private inner class DragPanel(context: android.content.Context) : LinearLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            val params = windowParams ?: return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        val dx = ev.rawX - downX
                        val dy = ev.rawY - downY
                        if (abs(dx) > slop || abs(dy) > slop) {
                            dragging = true
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val params = windowParams ?: return super.onTouchEvent(ev)
            val root = content ?: return super.onTouchEvent(ev)
            when (ev.actionMasked) {
                // Touches that land on the panel itself (padding / labels) never reach
                // onInterceptTouchEvent for MOVE, so the gesture is tracked here as well.
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        val dx = ev.rawX - downX
                        val dy = ev.rawY - downY
                        if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    }
                    if (dragging) {
                        params.x = startX + (ev.rawX - downX).toInt()
                        params.y = startY + (ev.rawY - downY).toInt()
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return true
                }
            }
            return true
        }
    }
}
