package com.shilapi.xcertplay

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.progress.ConnectionChannel
import com.shilapi.xcertplay.orchestration.progress.ConnectionPhase
import com.shilapi.xcertplay.orchestration.progress.ConnectionProgress
import com.shilapi.xcertplay.orchestration.progress.ConnectionStep
import com.shilapi.xcertplay.orchestration.progress.ConnectionStepProgress
import com.shilapi.xcertplay.orchestration.progress.ConnectionStepState
import com.shilapi.xcertplay.orchestration.progress.ConnectionTaskState
import com.shilapi.xcertplay.orchestration.progress.ConnectionUiState
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The startup page: a connection dashboard, not a home screen. It only reads
 * [ConnectionOrchestrator.state] and calls its commands; it never starts a connection itself.
 * All durations are derived from the monotonic timestamps carried by the state.
 */
class StartupActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private val palette = DiPlayPalette.DARK
    private var state = ConnectionUiState()
    private var resumed = false

    private lateinit var statusIcon: TextView
    private lateinit var titleView: TextView
    private lateinit var elapsedView: TextView
    private var deviceSection: View? = null
    private lateinit var deviceNameView: TextView
    private lateinit var deviceDetailView: TextView
    private lateinit var switchDeviceButton: TextView
    private var stepsContainer: LinearLayout? = null
    private var stepsToggle: TextView? = null
    private var stepSummaryRow: LinearLayout? = null
    private lateinit var currentStepView: TextView
    private var currentStepRow: LinearLayout? = null
    private var currentStepIcon: ImageView? = null
    private lateinit var hintView: TextView
    private var hintRow: LinearLayout? = null
    private var hintIcon: ImageView? = null
    private var hintSpin: ObjectAnimator? = null
    private lateinit var permissionView: TextView
    private var permissionRow: LinearLayout? = null
    private lateinit var failureView: TextView
    private var failureRow: LinearLayout? = null
    private var detailContainer: LinearLayout? = null
    private var detailPrimarySlot: FrameLayout? = null
    private var progressRow: View? = null
    private lateinit var progressBar: StartupProgressBar
    private lateinit var stepCountView: TextView
    private lateinit var wirelessButton: TextView
    private lateinit var wiredButton: TextView
    private lateinit var primaryButton: TextView
    private lateinit var enterButton: TextView
    private var transportNoteView: TextView? = null
    private var autoBootSwitch: Switch? = null
    private var autoConnectSwitch: Switch? = null
    private var syncingToggles = false
    private var expanded = true
    private var dense = false
    private var roomy = false
    private var uiScale = 1f
    private var permissionLauncher: ActivityResultLauncher<Array<String>>? = null
    private var requestedPermissions: List<String> = emptyList()
    private var allStepsVisible = false
    private val runningStageDurations = mutableListOf<Pair<TextView, List<ConnectionStepProgress>>>()

    private val ticker = object : Runnable {
        override fun run() {
            updateElapsed()
            if (state.phase == ConnectionPhase.CONNECTING) handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            ConnectionOrchestrator.onPermissionsResult()
        }
        window.decorView.setBackgroundColor(palette.background)
        val metrics = resources.displayMetrics
        val widthDp = (metrics.widthPixels / metrics.density).roundToInt()
        val heightDp = (metrics.heightPixels / metrics.density).roundToInt()
        // Landscape / wide screens use the two-column dashboard even when they are short
        // (Xiaomi phone in landscape: 2400x1080 @ 440dpi = 873x393dp); a short screen only
        // tightens the metrics instead of switching to the single-column layout.
        expanded = widthDp >= EXPANDED_MIN_WIDTH_DP
        dense = expanded && heightDp < EXPANDED_MIN_HEIGHT_DP
        // 1280x720 class displays at 160 dpi are much taller in dp than phone screens. Scale
        // the page up moderately so typography and controls stay readable and proportional
        // instead of leaving the dashboard sparse with very small components.
        roomy = expanded && widthDp >= ROOMY_MIN_WIDTH_DP && heightDp >= ROOMY_MIN_HEIGHT_DP
        uiScale = if (roomy) {
            (heightDp / ROOMY_BASE_HEIGHT_DP.toFloat()).coerceIn(ROOMY_MIN_SCALE, ROOMY_MAX_SCALE)
        } else {
            1f
        }
        val root = buildContent()
        applyWindowInsets(root)
        setContentView(root)
        hideStatusBar()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ConnectionOrchestrator.state.collect { render(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        hideStatusBar()
        ConnectionOrchestrator.refresh()
        render(ConnectionOrchestrator.state.value)
        refreshQuickToggles()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideStatusBar()
    }

    private fun hideStatusBar() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(ticker)
        stopHintSpinner()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        stopHintSpinner()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ layout

    private fun buildContent(): View = if (expanded) buildExpandedContent() else buildCompactContent()

    private fun buildExpandedContent(): View {
        val horizontalPadding = if (dense) 14 else 20
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(horizontalPadding), dp(if (dense) 10 else 14), dp(horizontalPadding), dp(if (dense) 10 else 16))
            setBackgroundColor(palette.background)
        }
        root.addView(buildTopBar(compact = false), LinearLayout.LayoutParams(-1, dp(if (dense) 40 else 54)))

        val widthDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).roundToInt()
        val availableWidth = (widthDp - horizontalPadding * 2).coerceAtLeast(0)
        val leftWidth = (availableWidth * 0.29f).roundToInt()
            .coerceIn(if (dense) 232 else 280, 360)

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(buildLeftColumn(), LinearLayout.LayoutParams(dp(leftWidth), -1))
        body.addView(
            buildStatusCard(),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(if (dense) 12 else 18) },
        )
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(if (dense) 6 else 10) })
        return root
    }

    private fun buildLeftColumn(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
        }
        // Cards wrap their content instead of stretching; the settings button sits directly
        // below them, and any leftover height stays empty at the bottom of the column.
        column.addView(buildControls(), LinearLayout.LayoutParams(-1, -2))
        column.addView(
            buildHintCard(),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (dense) 6 else 12) },
        )
        column.addView(
            buildSettingsEntryButton(),
            LinearLayout.LayoutParams(-1, dp(if (dense) 34 else 42)).apply {
                topMargin = dp(if (dense) 6 else 10)
            },
        )
        return column
    }

    private fun buildTopBar(compact: Boolean): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logoSize = if (compact || dense) 24 else 30
        bar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_carplay)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(logoSize), dp(logoSize)))

        bar.addView(
            label(getString(R.string.startup_brand), if (compact || dense) 16f else 19f, palette.primaryText, bold = true),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) },
        )

        if (!compact) {
            val dividerHeight = if (dense) 16 else 20
            bar.addView(verticalDivider(dividerHeight), LinearLayout.LayoutParams(dp(1), dp(dividerHeight)).apply {
                marginStart = dp(if (dense) 10 else 14)
                marginEnd = dp(if (dense) 10 else 14)
            })
            bar.addView(
                label(getString(R.string.startup_slogan), if (dense) 12f else 14f, palette.secondaryText).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            bar.addView(
                label(versionLabel(), if (dense) 11f else 13f, palette.secondaryText).apply { maxLines = 1 },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(if (dense) 8 else 12) },
            )
            return bar
        }
        bar.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        bar.addView(buildSettingsButton(compact = true), LinearLayout.LayoutParams(-2, dp(32)))
        // Compact portrait keeps the top-right entry; the landscape dashboard moves it to the
        // bottom-left as a dedicated action button.
        return withSettingsHitArea(bar)
    }

    /**
     * Expands the settings button's touch target without changing its visual layout.
     * The transparent overlay covers the full top-bar height and extends left of the
     * icon/text, while the visible TextView keeps handling accessibility focus.
     */
    private fun withSettingsHitArea(bar: View): View {
        val container = FrameLayout(this)
        container.addView(bar, FrameLayout.LayoutParams(-1, -1))
        val hitArea = View(this).apply {
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { openSettings() }
        }
        container.addView(
            hitArea,
            FrameLayout.LayoutParams(
                dp(SETTINGS_TOUCH_TARGET_WIDTH_DP),
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL,
            ),
        )
        return container
    }

    private fun buildSettingsButton(compact: Boolean): TextView =
        TextView(this).apply {
            text = getString(R.string.startup_settings)
            setTextSizeSp(if (compact || dense) 12f else 13f)
            setTextColor(palette.primaryText)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(dp(if (compact || dense) 4 else 6), 0, 0, 0)
            setCompoundIcon(R.drawable.ic_dp_settings, sizeDp = if (compact || dense) 14 else 16, tint = palette.primaryText)
            isClickable = true
            isFocusable = true
            setOnClickListener { openSettings() }
        }

    private fun buildSettingsEntryButton(): DiPlayButton =
        DiPlayButton(this).apply {
            text = getString(R.string.startup_settings)
            setTextSizeSp(if (dense) 13f else 15f)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            style(DiPlayButtonKind.SECONDARY, palette, overlay = false)
            isClickable = true
            isFocusable = true
            setOnClickListener { openSettings() }
        }

    private fun buildControls(): View {
        val horizontal = if (dense) 14 else 16
        val vertical = if (dense) 9 else 14
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            background = rounded(palette.surface, palette.outline, if (dense) 16 else 18)
            setPadding(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            icon(R.drawable.ic_startup_link, if (dense) 20 else 22, palette.accent),
            LinearLayout.LayoutParams(dp(if (dense) 20 else 22), dp(if (dense) 20 else 22)),
        )
        header.addView(
            label(getString(R.string.startup_transport_label), if (dense) 15f else 16f, palette.primaryText, bold = true),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(if (dense) 8 else 10) },
        )
        column.addView(header, LinearLayout.LayoutParams(-1, -2))

        val segmentHeight = if (dense) 44 else 52
        val segment = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(palette.button, palette.outline, segmentRadius())
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        segment.addView(newTransportButton(CarPlayTransport.WIRELESS), LinearLayout.LayoutParams(0, -1, 1f))
        segment.addView(
            newTransportButton(CarPlayTransport.WIRED),
            LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(3) },
        )
        column.addView(segment, LinearLayout.LayoutParams(-1, dp(segmentHeight)).apply {
            topMargin = dp(if (dense) 6 else 12)
        })

        transportNoteView = label("", if (dense) 11f else 12.5f, palette.secondaryText).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        column.addView(transportNoteView, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(if (dense) 5 else 10)
        })

        // Running shows two side-by-side actions: disconnect (secondary) and enter CarPlay
        // (primary). Both share one row so the card height never changes with the state.
        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        primaryButton = newPrimaryButton()
        actionRow.addView(primaryButton, LinearLayout.LayoutParams(0, -1, 1f))
        enterButton = newEnterButton()
        actionRow.addView(
            enterButton,
            LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(8) },
        )
        column.addView(actionRow, LinearLayout.LayoutParams(-1, dp(if (dense) 44 else 54)).apply {
            topMargin = dp(if (dense) 6 else 14)
        })
        return column
    }

    private fun buildHintCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            background = rounded(palette.surface, palette.outline, if (dense) 14 else 16)
            setPadding(dp(if (dense) 12 else 14), dp(if (dense) 8 else 12), dp(if (dense) 12 else 14), dp(if (dense) 5 else 9))
        }
        val hint = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hint.addView(
            icon(R.drawable.ic_startup_info, if (dense) 16 else 18, palette.accent),
            LinearLayout.LayoutParams(dp(if (dense) 16 else 18), dp(if (dense) 16 else 18)),
        )
        hint.addView(
            label(getString(R.string.startup_info_hint), if (dense) 11f else 12.5f, palette.secondaryText).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(if (dense) 8 else 10) },
        )
        card.addView(hint, LinearLayout.LayoutParams(-1, dp(if (dense) 17 else 22)))

        card.addView(dividerLine(), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(if (dense) 4 else 8)
            bottomMargin = dp(if (dense) 1 else 4)
        })

        val (autoBootRow, autoBoot) = buildQuickToggleRow(
            title = getString(R.string.startup_toggle_auto_boot),
            checked = runCatching { AirPlayPersistence.loadAutoStartOnBoot(this) }.getOrDefault(false),
        ) { enabled -> AirPlayPersistence.saveAutoStartOnBoot(this, enabled) }
        autoBootSwitch = autoBoot
        card.addView(autoBootRow, LinearLayout.LayoutParams(-1, dp(if (dense) 30 else 38)))

        val (autoConnectRow, autoConnect) = buildQuickToggleRow(
            title = getString(R.string.startup_toggle_auto_connect),
            checked = DiPlayPreferences.autoConnect(this),
        ) { enabled -> DiPlayPreferences.saveAutoConnect(this, enabled) }
        autoConnectSwitch = autoConnect
        card.addView(autoConnectRow, LinearLayout.LayoutParams(-1, dp(if (dense) 30 else 38)))
        return card
    }

    /** Compact labelled switch row used by the left column's quick settings card. */
    private fun buildQuickToggleRow(
        title: String,
        checked: Boolean,
        onChanged: (Boolean) -> Unit,
    ): Pair<View, Switch> {
        val toggle = Switch(this).apply {
            isChecked = checked
            contentDescription = title
            applyCompactSwitchStyle(this)
            setOnCheckedChangeListener { _, isChecked ->
                if (!syncingToggles) onChanged(isChecked)
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { toggle.toggle() }
        }
        row.addView(
            label(title, if (dense) 12f else 13.5f, palette.primaryText),
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        row.addView(toggle, LinearLayout.LayoutParams(-2, -2))
        return row to toggle
    }

    private fun applyCompactSwitchStyle(switch: Switch) {
        val trackWidth = dp(if (dense) 40 else 46)
        val trackHeight = dp(if (dense) 22 else 26)
        val thumbSize = trackHeight - dp(4)
        switch.thumbDrawable = InsetDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(thumbSize, thumbSize)
                setColor(Color.WHITE)
            },
            dp(2),
        )
        switch.trackDrawable = GradientDrawable().apply {
            cornerRadius = trackHeight / 2f
            setSize(trackWidth, trackHeight)
            setColor(Color.WHITE)
            alpha = (0.3f * 255).roundToInt()
        }
        switch.switchMinWidth = trackWidth
        switch.showText = false
        val states = arrayOf(
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(),
        )
        switch.thumbTintList = ColorStateList(
            states,
            intArrayOf(
                ColorUtils.setAlphaComponent(palette.secondaryText, 0x61),
                palette.accent,
                palette.secondaryText,
            ),
        )
        switch.trackTintList = ColorStateList(
            states,
            intArrayOf(
                ColorUtils.setAlphaComponent(palette.trackOff, 0x61),
                palette.accentTrack,
                palette.trackOff,
            ),
        )
    }

    /** Re-reads the quick toggles so changes made in Settings are reflected when coming back. */
    private fun refreshQuickToggles() {
        if (syncingToggles) return
        syncingToggles = true
        try {
            autoBootSwitch?.let { sw ->
                val checked = runCatching { AirPlayPersistence.loadAutoStartOnBoot(this) }.getOrDefault(false)
                if (sw.isChecked != checked) sw.isChecked = checked
            }
            autoConnectSwitch?.let { sw ->
                val checked = DiPlayPreferences.autoConnect(this)
                if (sw.isChecked != checked) sw.isChecked = checked
            }
        } finally {
            syncingToggles = false
        }
    }

    private fun buildStatusCard(): View {
        val horizontal = if (dense) 14 else 20
        val vertical = if (dense) 10 else 16
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.surface, palette.outline, 18)
            setPadding(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical))
        }
        card.addView(buildStatusHeader(compact = false), LinearLayout.LayoutParams(-1, -2))

        // Device identity only exists for the wireless path (AirPlay reports the phone name).
        // Wired only knows "whatever is plugged in", so the whole row is hidden for USB.
        val deviceBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deviceBlock.addView(dividerLine(), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(if (dense) 5 else 9)
            bottomMargin = dp(if (dense) 5 else 9)
        })
        deviceBlock.addView(buildDeviceRow(compact = false), LinearLayout.LayoutParams(-1, dp(if (dense) 56 else 66)))
        deviceBlock.addView(dividerLine(), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(if (dense) 5 else 9)
            bottomMargin = dp(if (dense) 5 else 9)
        })
        deviceSection = deviceBlock
        card.addView(deviceBlock, LinearLayout.LayoutParams(-1, -2))

        val middle = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // The card wraps its content instead of stretching to the viewport height; the timeline
        // gets compact fixed breathing room while detail and progress stay grouped underneath.
        val timelineHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(if (dense) 6 else 18), 0, dp(if (dense) 6 else 18))
        }
        stepsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        timelineHost.addView(stepsContainer, LinearLayout.LayoutParams(-1, -2))
        stepsToggle = label("", 12f, palette.accent, bold = true).apply {
            setPadding(0, dp(if (dense) 4 else 6), 0, 0)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                allStepsVisible = !allStepsVisible
                render(state)
            }
        }
        timelineHost.addView(stepsToggle, LinearLayout.LayoutParams(-1, -2))
        middle.addView(timelineHost, LinearLayout.LayoutParams(-1, -2))
        middle.addView(dividerLine(), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(if (dense) 4 else 6)
            bottomMargin = dp(if (dense) 5 else 7)
        })
        // Fixed height for the detail strip: its rows swap between phases, and a fixed height
        // keeps the timeline above from shifting while the connection state advances.
        middle.addView(buildDetailRows(), LinearLayout.LayoutParams(-1, detailStripHeight()))
        card.addView(middle, LinearLayout.LayoutParams(-1, -2))

        card.addView(buildProgressRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (dense) 4 else 8) })
        return card
    }

    private fun buildStatusHeader(compact: Boolean): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconSize = if (compact) 26 else if (dense) 24 else 30
        statusIcon = TextView(this).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextSizeSp(if (compact || dense) 11f else 13f)
            setTypeface(typeface, Typeface.BOLD)
            background = circle(palette.button, palette.outline)
        }
        header.addView(statusIcon, LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)))
        titleView = label(
            "",
            if (compact) 21f else if (dense) 19f else 23f,
            palette.primaryText,
            bold = true,
        ).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(if (compact || dense) 8 else 10)
        })
        elapsedView = label(
            "",
            if (compact || dense) 13f else 15f,
            palette.primaryText,
            bold = true,
        ).apply {
            fontFeatureSettings = "tnum"
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = rounded(palette.button, palette.outline, 9)
            visibility = View.INVISIBLE
        }
        header.addView(elapsedView, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(8)
        })
        return header
    }

    private fun buildDeviceRow(compact: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val phoneWidth = if (compact) 24 else if (dense) 22 else 28
        val phoneHeight = if (compact) 34 else if (dense) 32 else 40
        row.addView(
            icon(R.drawable.ic_startup_phone, phoneWidth, palette.primaryText),
            LinearLayout.LayoutParams(dp(phoneWidth), dp(phoneHeight)),
        )

        val textColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deviceNameView = label(
            "",
            if (compact) 16f else if (dense) 15f else 18f,
            palette.primaryText,
            bold = true,
        ).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textColumn.addView(deviceNameView, LinearLayout.LayoutParams(-1, -2))

        val detailRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(if (compact || dense) 2 else 3), 0, 0)
        }
        val signalSize = if (compact || dense) 15 else 18
        detailRow.addView(
            icon(R.drawable.ic_startup_signal, signalSize, palette.accent),
            LinearLayout.LayoutParams(dp(signalSize), dp(signalSize)).apply { marginEnd = dp(if (compact) 5 else 6) },
        )
        deviceDetailView = label(
            "",
            if (compact) 11f else if (dense) 10.5f else 12.5f,
            palette.secondaryText,
        ).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        detailRow.addView(deviceDetailView, LinearLayout.LayoutParams(0, -2, 1f))
        textColumn.addView(detailRow, LinearLayout.LayoutParams(-1, -2))

        row.addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(if (compact || dense) 10 else 14)
        })

        switchDeviceButton = TextView(this).apply {
            text = getString(R.string.startup_switch_device)
            setTextSizeSp(if (compact || dense) 10.5f else 12f)
            setTextColor(palette.accent)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(if (compact || dense) 8 else 10), 0, dp(if (compact || dense) 7 else 9), 0)
            background = rounded(palette.background, palette.accentTrack, 18)
            setCompoundIcon(
                startRes = R.drawable.ic_startup_switch,
                endRes = R.drawable.ic_dp_chevron,
                sizeDp = if (compact || dense) 13 else 15,
                tint = palette.accent,
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { openDeviceSwitcher() }
        }
        row.addView(switchDeviceButton, LinearLayout.LayoutParams(-2, dp(if (compact || dense) 30 else 36)).apply {
            marginStart = dp(if (compact || dense) 8 else 12)
        })
        return row
    }

    private fun buildDetailRows(): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.background, palette.outline, if (dense) 12 else 14)
            setPadding(dp(if (dense) 10 else 12), dp(if (dense) 10 else 12), dp(if (dense) 10 else 12), dp(if (dense) 10 else 12))
        }
        detailContainer = container
        val iconSize = if (dense) 16 else 18

        // One fixed-height slot hosts current step / permission / failure, so swapping rows
        // between phases never changes the strip height and never nudges the timeline above.
        val primarySlot = FrameLayout(this)
        detailPrimarySlot = primarySlot
        currentStepIcon = icon(R.drawable.ic_startup_hourglass, iconSize, palette.accent)
        currentStepView = label("", if (dense) 13f else 15f, palette.primaryText, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        currentStepRow = iconRow(currentStepIcon!!, currentStepView, topPadDp = 0)
        primarySlot.addView(currentStepRow, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_VERTICAL))

        permissionView = label("", if (dense) 12f else 13.5f, palette.warning, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        permissionRow = iconRow(icon(R.drawable.ic_startup_info, iconSize, palette.warning), permissionView, topPadDp = 0)
        primarySlot.addView(permissionRow, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_VERTICAL))

        failureView = label("", if (dense) 12f else 13.5f, palette.danger, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        failureRow = iconRow(icon(R.drawable.ic_startup_stop, iconSize, palette.danger), failureView, topPadDp = 0)
        primarySlot.addView(failureRow, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_VERTICAL))
        container.addView(primarySlot, LinearLayout.LayoutParams(-1, dp(if (dense) 22 else 26)))

        hintIcon = icon(R.drawable.ic_startup_spinner, iconSize, palette.accent)
        hintView = label("", if (dense) 11f else 13f, palette.secondaryText).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        hintRow = iconRow(hintIcon!!, hintView, topPadDp = 0)
        container.addView(hintRow, LinearLayout.LayoutParams(-1, dp(if (dense) 18 else 22)).apply {
            topMargin = dp(if (dense) 4 else 5)
        })
        return container
    }

    private fun iconRow(icon: ImageView, text: TextView, topPadDp: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (topPadDp > 0) setPadding(0, dp(topPadDp), 0, 0)
            addView(icon, LinearLayout.LayoutParams(dp(if (dense) 16 else 18), dp(if (dense) 16 else 18)))
            addView(text, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(if (dense) 7 else 9) })
        }

    private fun buildProgressRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        progressBar = StartupProgressBar(this, palette)
        row.addView(progressBar, LinearLayout.LayoutParams(0, dp(if (dense) 9 else 14), 1f))
        stepCountView = label("", if (dense) 11f else 13f, palette.secondaryText).apply {
            maxLines = 1
        }
        row.addView(stepCountView, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(if (dense) 10 else 12)
        })
        progressRow = row
        return row
    }

    private fun buildCompactContent(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(12))
            setBackgroundColor(palette.background)
        }
        root.addView(buildTopBar(compact = true), LinearLayout.LayoutParams(-1, dp(44)))
        root.addView(buildCompactStatusCard(), LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        root.addView(buildCompactActionBar(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        return root
    }

    private fun buildCompactStatusCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.surface, palette.outline, 16)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        card.addView(buildStatusHeader(compact = true), LinearLayout.LayoutParams(-1, -2))
        val deviceBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deviceBlock.addView(dividerLine(), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(6)
            bottomMargin = dp(6)
        })
        deviceBlock.addView(buildDeviceRow(compact = true), LinearLayout.LayoutParams(-1, -2))
        deviceBlock.addView(dividerLine(), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(6)
            bottomMargin = dp(6)
        })
        deviceSection = deviceBlock
        card.addView(deviceBlock, LinearLayout.LayoutParams(-1, -2))

        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { showAllStepsDialog() }
        }
        stepSummaryRow = summary
        currentStepView = label("", 14f, palette.primaryText, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        summary.addView(currentStepView, LinearLayout.LayoutParams(0, -2, 1f))
        progressBar = StartupProgressBar(this, palette)
        summary.addView(progressBar, LinearLayout.LayoutParams(dp(92), dp(8)).apply { marginStart = dp(8) })
        stepCountView = label("", 11f, palette.secondaryText).apply { setPadding(dp(7), 0, 0, 0) }
        summary.addView(stepCountView, LinearLayout.LayoutParams(-2, -2))
        card.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })

        hintView = label("", 12.5f, palette.secondaryText).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        card.addView(hintView, LinearLayout.LayoutParams(-1, -2))
        permissionView = label("", 12.5f, palette.warning, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        card.addView(permissionView, LinearLayout.LayoutParams(-1, -2))
        failureView = label("", 12.5f, palette.danger, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        card.addView(failureView, LinearLayout.LayoutParams(-1, -2))
        card.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        return card
    }

    private fun buildCompactActionBar(): View {
        val actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Compact layout has no room for a second button in the bar, so the enter-CarPlay
        // action sits on its own row directly above it while a session is running.
        enterButton = newEnterButton()
        actions.addView(enterButton, LinearLayout.LayoutParams(-1, dp(46)).apply { bottomMargin = dp(8) })
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val segment = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(palette.button, palette.outline, segmentRadius())
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        segment.addView(newTransportButton(CarPlayTransport.WIRELESS), LinearLayout.LayoutParams(0, -1, 1f))
        segment.addView(
            newTransportButton(CarPlayTransport.WIRED),
            LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(3) },
        )
        bar.addView(segment, LinearLayout.LayoutParams(0, dp(50), 1f))
        primaryButton = newPrimaryButton()
        bar.addView(primaryButton, LinearLayout.LayoutParams(dp(146), dp(50)).apply { marginStart = dp(10) })
        actions.addView(bar, LinearLayout.LayoutParams(-1, dp(50)))
        return actions
    }

    private fun newTransportButton(transport: CarPlayTransport): TextView =
        TextView(this).apply {
            gravity = Gravity.CENTER
            setTextSizeSp(if (dense) 13f else 15f)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = rounded(Color.TRANSPARENT, null, segmentRadius())
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (transportAvailable(state, transport)) {
                    ConnectionOrchestrator.selectTransport(transport)
                } else {
                    openConnectionSettings()
                }
            }
            if (transport == CarPlayTransport.WIRELESS) wirelessButton = this else wiredButton = this
        }

    private fun newPrimaryButton(): TextView =
        TextView(this).apply {
            gravity = Gravity.CENTER
            setTextSizeSp(if (dense) 15f else 17f)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            isClickable = true
            isFocusable = true
            setOnClickListener { onPrimaryAction() }
        }

    /** Accent action that enters the live CarPlay page (running session only). */
    private fun newEnterButton(): TextView =
        TextView(this).apply {
            text = getString(R.string.startup_action_enter_carplay)
            gravity = Gravity.CENTER
            setTextSizeSp(if (dense) 14f else 16f)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.onAccent)
            background = rounded(palette.accent, null, if (dense) 14 else 18)
            isClickable = true
            isFocusable = true
            setOnClickListener { enterCarPlay() }
            visibility = View.GONE
        }

    private fun applyWindowInsets(root: View) {
        val baseLeft = root.paddingLeft
        val baseTop = root.paddingTop
        val baseRight = root.paddingRight
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(
                baseLeft + safe.left,
                baseTop + safe.top,
                baseRight + safe.right,
                baseBottom + safe.bottom,
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    // ------------------------------------------------------------------ render

    private fun render(next: ConnectionUiState) {
        state = next
        renderHeader()
        renderDevice(next)
        renderSteps(next)
        renderControls(next)
        updateElapsed()
        handler.removeCallbacks(ticker)
        if (next.phase == ConnectionPhase.CONNECTING) handler.postDelayed(ticker, TICK_MS)
        if (next.phase == ConnectionPhase.PERMISSIONS_NEEDED) requestMissingPermissions(next.missingPermissions)
        // Opening CarPlayHostActivity is owned by ConnectionOrchestrator so the same transition
        // works when no startup page is visible; this page only renders state.
    }

    private fun renderHeader() {
        // Wired has no reliable "iPhone attached" signal, so the header keeps one instruction
        // title for the whole pre-connection period (idle, waiting and connecting alike).
        val waitingUsb = wiredWaitingForIphone(state)
        val title = when {
            wiredInstructionTitle(state) -> getString(R.string.startup_title_wired_confirm)
            state.phase == ConnectionPhase.IDLE -> getString(R.string.startup_title_idle)
            state.phase == ConnectionPhase.PREPARING || state.phase == ConnectionPhase.CONNECTING ->
                getString(R.string.startup_title_connecting) + " · " + transportLabel()
            state.phase == ConnectionPhase.PERMISSIONS_NEEDED -> getString(R.string.startup_title_permissions)
            state.phase == ConnectionPhase.RUNNING -> getString(R.string.startup_title_connected) + " · " + transportLabel()
            else -> getString(R.string.startup_title_failed)
        }
        titleView.text = title
        titleView.setTextColor(if (state.phase == ConnectionPhase.RUNNING) palette.success else palette.primaryText)

        val visual = statusVisual(state.phase)
        statusIcon.text = visual.symbol
        statusIcon.setTextColor(visual.fg)
        statusIcon.background = if (visual.stroke != null) circle(visual.bg, visual.stroke, 2) else circle(visual.bg)
        elapsedView.visibility = if (!waitingUsb &&
            (state.phase == ConnectionPhase.CONNECTING || state.phase == ConnectionPhase.RUNNING)) {
            View.VISIBLE
        } else {
            View.INVISIBLE
        }
    }

    private fun statusVisual(phase: ConnectionPhase): StatusVisual = when (phase) {
        ConnectionPhase.IDLE -> StatusVisual("○", palette.button, palette.outline, palette.secondaryText)
        ConnectionPhase.PREPARING, ConnectionPhase.CONNECTING ->
            StatusVisual("●", palette.accent, null, palette.onAccent)
        ConnectionPhase.PERMISSIONS_NEEDED -> StatusVisual("!", palette.warning, null, palette.onAccent)
        ConnectionPhase.RUNNING -> StatusVisual("✓", palette.success, null, palette.onAccent)
        ConnectionPhase.FAILED -> StatusVisual("✕", palette.danger, null, palette.primaryText)
    }

    private fun renderDevice(next: ConnectionUiState) {
        // Wired cannot detect or name the phone before (or even after) it starts connecting: the
        // device shown would just be the last phone used with wireless. Hide the row instead.
        val wired = next.transport == CarPlayTransport.WIRED
        deviceSection?.visibility = if (wired) View.GONE else View.VISIBLE
        if (wired) return
        val device = next.device
        deviceNameView.text = device?.displayName?.takeIf { it.isNotBlank() } ?: getString(R.string.startup_device_unknown)
        val selected = next.devices.firstOrNull { it.selected }
            ?: next.devices.firstOrNull { it.address.equals(device?.address, ignoreCase = true) }
        val parts = mutableListOf<String>()
        if (selected?.bonded == true || selected?.onCarBluetooth == true) {
            parts += getString(R.string.startup_device_bluetooth_paired)
        }
        if (next.transport == CarPlayTransport.WIRELESS) {
            parts += getString(R.string.startup_device_hotspot)
            parts += getString(R.string.startup_device_band)
        } else {
            parts += transportLabel()
        }
        deviceDetailView.text = parts.joinToString(" · ")
        switchDeviceButton.visibility = if (
            next.phase == ConnectionPhase.IDLE ||
            next.phase == ConnectionPhase.PREPARING ||
            next.phase == ConnectionPhase.CONNECTING ||
            next.phase == ConnectionPhase.RUNNING
        ) View.VISIBLE else View.INVISIBLE
    }

    private fun renderSteps(next: ConnectionUiState) {
        val steps = visibleSteps(next)
        val stages = displayStages(steps, next.channel)
        val showSteps = steps.isNotEmpty()
        runningStageDurations.clear()

        val container = stepsContainer
        if (container != null) {
            container.removeAllViews()
            val gridAllowed = resources.configuration.fontScale < 1.5f
            val showGrid = showSteps && stages.isNotEmpty() && (gridAllowed || allStepsVisible)
            container.visibility = if (showGrid) View.VISIBLE else View.GONE
            stepsToggle?.visibility = if (showSteps && stages.isNotEmpty() && !gridAllowed) View.VISIBLE else View.GONE
            stepsToggle?.text = getString(if (allStepsVisible) R.string.startup_steps_hide else R.string.startup_steps_show)
            if (showGrid) buildTimeline(container, stages)
        }

        stepSummaryRow?.visibility = if (showSteps && container == null) View.VISIBLE else View.GONE
        progressRow?.visibility = if (showSteps) View.VISIBLE else View.GONE
        progressBar.visibility = if (showSteps) View.VISIBLE else View.GONE
        stepCountView.visibility = if (showSteps) View.VISIBLE else View.GONE
        if (showSteps) {
            val total = steps.size.coerceAtLeast(1)
            val done = steps.count { it.state == ConnectionStepState.COMPLETE }
            // One bar segment per step: the count next to it ("5 / 8 步") is steps, so the bar
            // must not collapse the grouped timeline stages into fewer segments.
            progressBar.stages = steps.map { it.state }
            val base = getString(R.string.startup_progress_steps, done, total)
            val eta = if (next.phase == ConnectionPhase.CONNECTING) {
                next.remainingMillis?.let { ((it + 999L) / 1000L).toInt().coerceAtLeast(0) }
            } else null
            stepCountView.text = if (eta != null) getString(R.string.startup_progress_eta, base, eta) else base
        } else {
            stepCountView.text = ""
        }

        renderDetail(next, steps)
    }

    private fun visibleSteps(next: ConnectionUiState): List<ConnectionStepProgress> {
        // Cancelling / disconnecting leaves the aborted attempt's last snapshot in the state.
        // Idle always starts from a clean, all-pending chain: no completed segment may stay lit.
        if (next.phase == ConnectionPhase.IDLE) {
            val wireless = next.transport == CarPlayTransport.WIRELESS
            return ConnectionProgress.stepsFor(wireless, next.channel)
                .map { ConnectionStepProgress(it, ConnectionStepState.PENDING) }
        }
        if (next.steps.isNotEmpty()) return next.steps
        if (next.phase == ConnectionPhase.PERMISSIONS_NEEDED) {
            val wireless = next.transport == CarPlayTransport.WIRELESS
            return ConnectionProgress.stepsFor(wireless, next.channel)
                .map { ConnectionStepProgress(it, ConnectionStepState.PENDING) }
        }
        return emptyList()
    }

    private fun buildTimeline(container: LinearLayout, stages: List<DisplayStage>) {
        val timeline = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(if (dense) 2 else 4), 0, 0)
        }
        stages.forEachIndexed { index, stage ->
            timeline.addView(
                buildTimelineNode(stage, index, stages),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
        }
        container.addView(timeline, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildTimelineNode(stage: DisplayStage, index: Int, stages: List<DisplayStage>): View {
        val state = stageState(stage.steps)
        val visual = timelineVisual(state, index)
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val circleSize = dp(if (dense) 20 else 26)
        val lineHeight = dp(if (dense) 2 else 3)
        val frame = FrameLayout(this)
        val lineRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val previousState = if (index > 0) stageState(stages[index - 1].steps) else null
        val nextState = if (index < stages.lastIndex) stageState(stages[index + 1].steps) else null
        val leftColor = if (previousState == null) Color.TRANSPARENT else connectorColor(previousState, state)
        val rightColor = if (nextState == null) Color.TRANSPARENT else connectorColor(state, nextState)
        lineRow.addView(
            View(this).apply { setBackgroundColor(leftColor) },
            LinearLayout.LayoutParams(0, lineHeight, 1f),
        )
        lineRow.addView(
            View(this).apply { setBackgroundColor(rightColor) },
            LinearLayout.LayoutParams(0, lineHeight, 1f),
        )
        frame.addView(
            lineRow,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, lineHeight, Gravity.CENTER_VERTICAL),
        )

        val markFrame = FrameLayout(this).apply {
            background = if (visual.stroke != null) {
                circle(visual.bg, visual.stroke, if (dense) 1 else 2)
            } else {
                circle(visual.bg)
            }
        }
        when (visual.mark) {
            TimelineMark.CHECK -> markFrame.addView(
                icon(R.drawable.ic_startup_check, if (dense) 11 else 14, visual.fg),
                FrameLayout.LayoutParams(dp(if (dense) 11 else 14), dp(if (dense) 11 else 14), Gravity.CENTER),
            )
            TimelineMark.DOT -> markFrame.addView(
                View(this).apply { background = circle(visual.fg) },
                FrameLayout.LayoutParams(dp(if (dense) 5 else 6), dp(if (dense) 5 else 6), Gravity.CENTER),
            )
            TimelineMark.CROSS -> markFrame.addView(
                icon(R.drawable.ic_startup_cross, if (dense) 9 else 12, visual.fg),
                FrameLayout.LayoutParams(dp(if (dense) 9 else 12), dp(if (dense) 9 else 12), Gravity.CENTER),
            )
            TimelineMark.TEXT -> markFrame.addView(
                TextView(this).apply {
                    text = visual.symbol
                    setTextSizeSp(if (dense) 9.5f else 11f)
                    setTextColor(visual.fg)
                    setTypeface(typeface, Typeface.BOLD)
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                },
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER,
                ),
            )
        }
        frame.addView(markFrame, FrameLayout.LayoutParams(circleSize, circleSize, Gravity.CENTER))
        cell.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, circleSize))

        val labelColor = if (
            state == ConnectionStepState.PENDING ||
            state == ConnectionStepState.CANCELLED ||
            state == ConnectionStepState.SKIPPED
        ) palette.secondaryText else palette.primaryText
        // Eight nodes leave ~65 dp per label, so long names ("启动 CarPlay") drop a size to fit.
        val labelSizeSp = when {
            stages.size >= 7 -> if (dense) 10f else 11f
            else -> if (dense) 11.5f else 14f
        }
        val labelView = label(
            getString(stage.labelRes),
            labelSizeSp,
            labelColor,
            bold = state == ConnectionStepState.RUNNING || state == ConnectionStepState.FAILED,
        ).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        cell.addView(labelView, LinearLayout.LayoutParams(-1, dp(if (dense) 17 else 21)).apply {
            topMargin = dp(if (dense) 5 else 7)
        })

        val durationView = label(
            stageDurationText(stage),
            if (dense) 9.5f else 11.5f,
            visual.durationColor,
        ).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }
        cell.addView(durationView, LinearLayout.LayoutParams(-1, dp(if (dense) 14 else 17)).apply { topMargin = dp(1) })
        if (state == ConnectionStepState.RUNNING) {
            runningStageDurations += durationView to stage.steps
        }
        return cell
    }

    private fun connectorColor(left: ConnectionStepState, right: ConnectionStepState): Int = when {
        left == ConnectionStepState.COMPLETE &&
            (right == ConnectionStepState.COMPLETE ||
                right == ConnectionStepState.RUNNING ||
                right == ConnectionStepState.FAILED) -> palette.success
        else -> palette.outline
    }

    private fun timelineVisual(state: ConnectionStepState, index: Int): TimelineVisual = when (state) {
        ConnectionStepState.COMPLETE -> TimelineVisual(
            TimelineMark.CHECK, "", palette.success, null, palette.onAccent, palette.success,
        )
        ConnectionStepState.RUNNING -> TimelineVisual(
            TimelineMark.DOT, "", palette.accent, null, palette.onAccent, palette.accent,
        )
        ConnectionStepState.FAILED -> TimelineVisual(
            TimelineMark.CROSS, "", palette.danger, null, palette.primaryText, palette.danger,
        )
        ConnectionStepState.PENDING -> TimelineVisual(
            TimelineMark.TEXT,
            (index + 1).toString(),
            palette.background,
            palette.outline,
            palette.secondaryText,
            palette.secondaryText,
        )
        ConnectionStepState.CANCELLED, ConnectionStepState.SKIPPED -> TimelineVisual(
            TimelineMark.TEXT,
            "—",
            palette.button,
            palette.outline,
            palette.secondaryText,
            palette.secondaryText,
        )
    }

    /**
     * One timeline node per step for every transport (Pioneer wireless 8, wired 6), so the node
     * count matches the "n / total 步" progress row exactly and every node says what happens in
     * plain words instead of a two-character abbreviation.
     */
    private fun displayStages(steps: List<ConnectionStepProgress>, channel: ConnectionChannel): List<DisplayStage> =
        steps.map { DisplayStage(stageLabelFor(it.step, channel), listOf(it)) }

    private fun stageLabelFor(step: ConnectionStep, channel: ConnectionChannel): Int {
        if (channel == ConnectionChannel.PIONEER_WIRELESS) {
            return when (step) {
                ConnectionStep.PREPARATION -> R.string.startup_stage_prepare
                ConnectionStep.NETWORK -> R.string.startup_stage_hotspot
                ConnectionStep.DEVICE -> R.string.startup_stage_bluetooth
                ConnectionStep.CONTROL -> R.string.startup_stage_wireless_auth
                ConnectionStep.WIRELESS_BOOTSTRAP -> R.string.startup_stage_bootstrap
                ConnectionStep.WIRELESS_JOIN -> R.string.startup_stage_join
                ConnectionStep.SESSION -> R.string.startup_stage_session
                ConnectionStep.VIDEO -> R.string.startup_stage_video
                else -> R.string.startup_stage_prepare
            }
        }
        return when (step) {
            ConnectionStep.PREPARATION -> R.string.startup_stage_prepare
            ConnectionStep.DEVICE -> R.string.startup_stage_device
            ConnectionStep.CONTROL -> R.string.startup_stage_control
            ConnectionStep.NETWORK -> R.string.startup_stage_network
            ConnectionStep.SESSION -> R.string.startup_stage_session
            ConnectionStep.VIDEO -> R.string.startup_stage_video
            ConnectionStep.PERMISSIONS -> R.string.startup_step_short_permissions
            ConnectionStep.CHANNEL -> R.string.startup_step_short_channel
            ConnectionStep.WIRELESS_BOOTSTRAP, ConnectionStep.WIRELESS_JOIN -> R.string.startup_stage_join
        }
    }

    private fun stageState(steps: List<ConnectionStepProgress>): ConnectionStepState {
        if (steps.any { it.state == ConnectionStepState.FAILED }) return ConnectionStepState.FAILED
        if (steps.any { it.state == ConnectionStepState.RUNNING }) return ConnectionStepState.RUNNING
        if (steps.any { it.state == ConnectionStepState.CANCELLED }) return ConnectionStepState.CANCELLED
        if (steps.isNotEmpty() && steps.all { it.state == ConnectionStepState.COMPLETE || it.state == ConnectionStepState.SKIPPED }) {
            return ConnectionStepState.COMPLETE
        }
        if (steps.any { it.state == ConnectionStepState.COMPLETE || it.state == ConnectionStepState.SKIPPED }) {
            return ConnectionStepState.RUNNING
        }
        return ConnectionStepState.PENDING
    }

    private fun accumulatedDurationMillis(
        steps: List<ConnectionStepProgress>,
        includeRunning: Boolean,
    ): Long? {
        var total = 0L
        var found = false
        steps.forEach { progress ->
            val entered = progress.enteredAtMs ?: return@forEach
            val finished = when (progress.state) {
                ConnectionStepState.COMPLETE, ConnectionStepState.FAILED -> progress.finishedAtMs ?: return@forEach
                ConnectionStepState.RUNNING -> {
                    if (!includeRunning) return@forEach
                    ConnectionProgressClock.now()
                }
                else -> return@forEach
            }
            total += (finished - entered).coerceAtLeast(0L)
            found = true
        }
        return if (found) total else null
    }

    private fun stageDurationText(stage: DisplayStage): String {
        val state = stageState(stage.steps)
        return when (state) {
            ConnectionStepState.COMPLETE, ConnectionStepState.FAILED ->
                accumulatedDurationMillis(stage.steps, includeRunning = false)?.let { formatDuration(it) } ?: ""
            ConnectionStepState.RUNNING ->
                accumulatedDurationMillis(stage.steps, includeRunning = true)?.let { formatDuration(it) } ?: ""
            else -> ""
        }
    }

    /** Compact layout: tapping the step summary lists every underlying step with its state. */
    private fun showAllStepsDialog() {
        val steps = visibleSteps(state)
        if (steps.isEmpty()) return
        val lines = steps.mapIndexed { index, progress ->
            val symbol = when (progress.state) {
                ConnectionStepState.COMPLETE -> "✓"
                ConnectionStepState.RUNNING -> "●"
                ConnectionStepState.FAILED -> "✕"
                ConnectionStepState.CANCELLED, ConnectionStepState.SKIPPED -> "—"
                ConnectionStepState.PENDING -> "○"
            }
            "$symbol  ${index + 1}. ${stepLabel(progress.step, state.channel)}"
        }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(R.string.startup_steps_title)
            .setItems(lines, null)
            .setNegativeButton(R.string.startup_cancel, null)
            .show()
    }

    private fun renderDetail(next: ConnectionUiState, steps: List<ConnectionStepProgress>) {
        val current = steps.firstOrNull { it.step == next.current }
            ?: steps.firstOrNull { it.state == ConnectionStepState.RUNNING }
        var currentText = ""
        var hintText = ""
        var permissionMessage = ""
        var failureMessage = ""
        var hintIconRes = R.drawable.ic_startup_spinner
        var currentIconRes = R.drawable.ic_startup_hourglass
        when (next.phase) {
            ConnectionPhase.IDLE -> {
                hintText = getString(R.string.startup_idle_detail)
                hintIconRes = R.drawable.ic_startup_info
            }
            ConnectionPhase.PREPARING, ConnectionPhase.CONNECTING -> {
                // Wired has no attach signal: the controller polls the USB device list. Until an
                // iPhone shows up there is no progress to report, only something to plug in.
                val waitingForWiredIphone = wiredWaitingForIphone(next)
                currentText = if (waitingForWiredIphone) getString(R.string.startup_waiting_iphone_usb_title)
                    else current?.let { stepLabel(it.step, next.channel) }.orEmpty()
                hintText = if (waitingForWiredIphone) getString(R.string.startup_waiting_iphone_usb_hint)
                    else taskHint(next).ifBlank { getString(R.string.startup_connecting_detail) }
            }
            ConnectionPhase.RUNNING -> {
                currentText = getString(R.string.startup_connected_summary)
                currentIconRes = R.drawable.ic_startup_check
            }
            ConnectionPhase.FAILED -> {
                failureMessage = failureText(next).ifBlank { getString(R.string.startup_title_failed) }
            }
            ConnectionPhase.PERMISSIONS_NEEDED -> {
                permissionMessage = permissionText(next)
            }
        }

        currentStepView.text = currentText
        hintView.text = hintText
        permissionView.text = permissionMessage
        failureView.text = failureMessage
        hintIcon?.setImageResource(hintIconRes)
        currentStepIcon?.setImageResource(currentIconRes)

        val showCurrent = currentText.isNotEmpty()
        val showHint = hintText.isNotEmpty()
        // The spinner icon only pulses while it is the “still working” hint; the info icon (idle)
        // and a hidden hint keep it still.
        updateHintSpinner(showHint && hintIconRes == R.drawable.ic_startup_spinner)
        val showPermission = next.phase == ConnectionPhase.PERMISSIONS_NEEDED
        val showFailure = next.phase == ConnectionPhase.FAILED

        // INVISIBLE (not GONE) keeps the compact summary row aligned when it has no current step.
        currentStepView.visibility = if (showCurrent) View.VISIBLE else View.INVISIBLE
        hintView.visibility = if (showHint) View.VISIBLE else View.GONE
        permissionView.visibility = if (showPermission) View.VISIBLE else View.GONE
        failureView.visibility = if (showFailure) View.VISIBLE else View.GONE
        // The strip keeps a fixed outer height; the rows inside the shared primary slot use
        // INVISIBLE so switching phases never changes any height. The unused slot collapses
        // instead, so single-line states stay vertically centered inside the box.
        currentStepRow?.visibility = if (showCurrent) View.VISIBLE else View.INVISIBLE
        permissionRow?.visibility = if (showPermission) View.VISIBLE else View.INVISIBLE
        failureRow?.visibility = if (showFailure) View.VISIBLE else View.INVISIBLE
        detailPrimarySlot?.visibility = if (showCurrent || showPermission || showFailure) View.VISIBLE else View.GONE
        hintRow?.visibility = if (showHint) View.VISIBLE else View.GONE
        detailContainer?.visibility = if (showCurrent || showHint || showPermission || showFailure) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun renderControls(next: ConnectionUiState) {
        val wirelessAvailable = transportAvailable(next, CarPlayTransport.WIRELESS)
        val wiredAvailable = transportAvailable(next, CarPlayTransport.WIRED)
        styleSegment(
            wirelessButton,
            getString(R.string.startup_transport_wireless),
            selected = next.transport == CarPlayTransport.WIRELESS,
            available = wirelessAvailable,
        )
        styleSegment(
            wiredButton,
            getString(R.string.startup_transport_wired),
            selected = next.transport == CarPlayTransport.WIRED,
            available = wiredAvailable,
        )
        transportNoteView?.text = if (next.transport == CarPlayTransport.WIRELESS) {
            highlightToken(
                getString(R.string.startup_transport_managed_hotspot),
                "DiPlay",
                palette.accent,
            )
        } else {
            getString(R.string.startup_transport_wired_note)
        }
        val running = next.phase == ConnectionPhase.RUNNING
        enterButton.visibility = if (running) View.VISIBLE else View.GONE
        // While Running the primary button shares its row (expanded) with the enter action, so
        // both labels drop one size to fit the half width without truncation.
        primaryButton.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            if (running && expanded) if (dense) 14f else 16f else if (dense) 15f else 17f,
        )
        when (next.phase) {
            ConnectionPhase.IDLE -> setPrimary(
                getString(R.string.startup_action_connect), enabled = true, primary = true,
            )
            ConnectionPhase.PREPARING, ConnectionPhase.CONNECTING -> setPrimary(
                getString(R.string.startup_action_cancel), enabled = true, primary = false,
            )
            ConnectionPhase.PERMISSIONS_NEEDED -> setPrimary(
                getString(R.string.startup_action_grant), enabled = true, primary = true,
            )
            ConnectionPhase.RUNNING -> setPrimary(
                getString(R.string.startup_action_disconnect), enabled = true, primary = false,
            )
            ConnectionPhase.FAILED -> setPrimary(
                getString(R.string.startup_action_retry), enabled = true, primary = true,
            )
        }
    }

    private fun transportAvailable(next: ConnectionUiState, transport: CarPlayTransport): Boolean =
        next.transports.firstOrNull { it.transport == transport }?.available ?: true

    private fun permissionText(next: ConnectionUiState): String {
        val labels = next.missingPermissions.map { permissionLabel(it) }.distinct()
        return if (labels.isEmpty()) getString(R.string.startup_permissions_needed)
        else getString(
            R.string.startup_permissions_list,
            labels.joinToString(getString(R.string.startup_permission_separator)),
        )
    }

    private fun permissionLabel(permission: String): String = when (permission) {
        Manifest.permission.RECORD_AUDIO -> getString(R.string.startup_permission_microphone)
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION ->
            getString(R.string.startup_permission_location)
        Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES ->
            getString(R.string.startup_permission_nearby_devices)
        Manifest.permission.POST_NOTIFICATIONS -> getString(R.string.startup_permission_notifications)
        else -> getString(R.string.startup_permission_local_network)
    }

    private fun requestMissingPermissions(missing: List<String>) {
        if (!resumed || missing.isEmpty()) return
        // Ask once per distinct set; the answer drives `onPermissionsResult()` on the orchestrator.
        if (missing == requestedPermissions) return
        requestedPermissions = missing
        permissionLauncher?.launch(missing.toTypedArray())
    }

    private fun failureText(next: ConnectionUiState): String =
        next.current?.let { stepLabel(it, next.channel) } ?: ""

    /** Rotates the detail-strip spinner while a task hint is on screen. */
    private fun updateHintSpinner(spinning: Boolean) {
        val target = hintIcon ?: return
        if (spinning) {
            if (hintSpin?.isStarted == true) return
            target.rotation = 0f
            hintSpin = ObjectAnimator.ofFloat(target, View.ROTATION, 0f, 360f).apply {
                duration = SPINNER_TURN_MS
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
            }
        } else {
            hintSpin?.cancel()
            hintSpin = null
            target.rotation = 0f
        }
    }

    private fun stopHintSpinner() {
        hintSpin?.cancel()
        hintSpin = null
        hintIcon?.rotation = 0f
    }

    private fun wiredWaitingForIphone(next: ConnectionUiState): Boolean =
        next.transport == CarPlayTransport.WIRED &&
            next.waitingForUser &&
            next.current == ConnectionStep.DEVICE

    /** Wired shows the "check the USB cable" title until it is actually connected (or failed). */
    private fun wiredInstructionTitle(next: ConnectionUiState): Boolean =
        next.transport == CarPlayTransport.WIRED && when (next.phase) {
            ConnectionPhase.IDLE, ConnectionPhase.PREPARING, ConnectionPhase.CONNECTING -> true
            else -> false
        }

    private fun taskHint(next: ConnectionUiState): String {
        val running = next.tasks.firstOrNull {
            it.state == ConnectionTaskState.RUNNING && it.detail.isNotBlank()
        }
        val detail = running?.detail ?: return ""
        return when (detail) {
            "vehicle_bluetooth_wait" -> getString(R.string.waiting_vehicle_bluetooth)
            "vehicle_wifi_enabling" -> getString(R.string.connect_progress_wifi_enabling)
            "vehicle_wifi_wait" -> getString(R.string.startup_waiting_iphone_hotspot)
            else -> ""
        }
    }

    private fun updateElapsed() {
        val started = state.attemptStartedAtMs
        val seconds: Double? = when (state.phase) {
            ConnectionPhase.CONNECTING -> if (wiredWaitingForIphone(state)) null
                else started?.let { ((ConnectionProgressClock.now() - it).coerceAtLeast(0)) / 1000.0 }
            ConnectionPhase.RUNNING -> {
                val end = state.steps.mapNotNull { it.finishedAtMs }.maxOrNull() ?: started
                if (end != null && started != null) ((end - started).coerceAtLeast(0)) / 1000.0 else null
            }
            else -> null
        }
        if (seconds == null) {
            elapsedView.visibility = View.INVISIBLE
            elapsedView.text = ""
        } else {
            elapsedView.visibility = View.VISIBLE
            elapsedView.text = formatClock(seconds)
        }
        runningStageDurations.forEach { (view, steps) ->
            val duration = accumulatedDurationMillis(steps, includeRunning = true)
            view.text = if (duration != null) formatDuration(duration) else ""
        }
    }

    private fun formatClock(seconds: Double): String {
        val totalTenths = (seconds * 10.0).coerceAtLeast(0.0).roundToInt()
        val minutes = totalTenths / 600
        val remainderTenths = totalTenths % 600
        return String.format(Locale.ROOT, "%02d:%04.1f", minutes, remainderTenths / 10.0)
    }

    private fun formatDuration(millis: Long): String {
        val seconds = millis.coerceAtLeast(0L) / 1000.0
        return if (seconds < 10.0) String.format(Locale.ROOT, "%.1fs", seconds)
        else String.format(Locale.ROOT, "%.0fs", seconds)
    }

    // ------------------------------------------------------------------ actions

    private fun onPrimaryAction() {
        when (state.phase) {
            ConnectionPhase.IDLE -> {
                if (state.transport == CarPlayTransport.WIRELESS && state.device?.address.isNullOrBlank()) openDeviceSwitcher()
                else ConnectionOrchestrator.start("startup_page")
            }
            ConnectionPhase.FAILED -> ConnectionOrchestrator.retry()
            ConnectionPhase.PERMISSIONS_NEEDED -> {
                requestedPermissions = emptyList()
                requestMissingPermissions(state.missingPermissions)
            }
            ConnectionPhase.CONNECTING, ConnectionPhase.PREPARING -> ConnectionOrchestrator.cancel()
            ConnectionPhase.RUNNING -> confirmDisconnect()
        }
    }

    private fun enterCarPlay() {
        if (!ConnectionOrchestrator.enterHost()) {
            Toast.makeText(this, R.string.startup_enter_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDisconnect() {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(R.string.startup_disconnect_confirm)
            .setNegativeButton(R.string.startup_cancel, null)
            .setPositiveButton(R.string.startup_confirm_disconnect) { _, _ -> ConnectionOrchestrator.disconnect() }
            .show()
    }

    private fun openDeviceSwitcher() {
        val devices = state.devices
        if (devices.isEmpty()) {
            val needsPermission = Build.VERSION.SDK_INT >= 31 &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            Toast.makeText(
                this,
                if (needsPermission) R.string.startup_device_unavailable else R.string.startup_device_none,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val titles = devices.map { device ->
            val prefix = if (device.selected) "✓ " else ""
            if (device.lastUsed) getString(R.string.startup_device_last_used, device.name).let { prefix + it }
            else prefix + device.name
        }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(R.string.startup_device_switch_title)
            .setItems(titles) { _, which -> ConnectionOrchestrator.selectDevice(devices[which].address) }
            .setNegativeButton(R.string.startup_cancel, null)
            .show()
    }

    private fun openSettings() {
        // The top-bar entry lands on the settings overview, exactly like the original DiPlay entry.
        startActivity(SettingsActivity.intent(this))
    }

    private fun openConnectionSettings() {
        // A disabled connection method jumps straight to the connection setup page: no category
        // landing with another "打开连接设置" button, and Back returns to this page.
        startActivity(SettingsActivity.connectionIntent(this))
    }

    // ------------------------------------------------------------------ helpers

    private fun transportLabel(): String = getString(
        if (state.transport == CarPlayTransport.WIRELESS) R.string.startup_transport_wireless
        else R.string.startup_transport_wired,
    )

    private fun stepLabel(step: ConnectionStep, channel: ConnectionChannel): String {
        val res = if (channel == ConnectionChannel.PIONEER_WIRELESS) when (step) {
            ConnectionStep.PREPARATION -> R.string.connect_progress_vehicle_preparation
            ConnectionStep.NETWORK -> R.string.connect_progress_vehicle_hotspot
            ConnectionStep.DEVICE -> R.string.connect_progress_vehicle_bluetooth
            ConnectionStep.CONTROL -> R.string.connect_progress_vehicle_auth
            ConnectionStep.WIRELESS_BOOTSTRAP -> R.string.connect_progress_vehicle_bootstrap
            ConnectionStep.WIRELESS_JOIN -> R.string.connect_progress_vehicle_join
            ConnectionStep.SESSION -> R.string.connect_progress_vehicle_session
            ConnectionStep.VIDEO -> R.string.connect_progress_video
            else -> R.string.connect_progress_preparation
        } else when (step) {
            ConnectionStep.PREPARATION -> R.string.connect_progress_preparation
            ConnectionStep.PERMISSIONS -> R.string.connect_progress_permissions
            ConnectionStep.DEVICE -> R.string.connect_progress_device
            ConnectionStep.CONTROL -> R.string.connect_progress_control
            ConnectionStep.NETWORK -> R.string.connect_progress_network
            ConnectionStep.CHANNEL -> R.string.connect_progress_channel
            ConnectionStep.SESSION -> R.string.connect_progress_session
            ConnectionStep.VIDEO -> R.string.connect_progress_video
            else -> R.string.connect_progress_preparation
        }
        return getString(res)
    }

    private fun versionLabel(): String = runCatching {
        val info = packageManager.getPackageInfo(packageName, 0)
        // Mobile builds carry a descriptive prefix; the top bar already shows "DiPlay", so
        // keep only the version token after the underscore (e.g. 0.7.0-beta.01).
        val version = info.versionName.orEmpty().substringAfter('_', info.versionName.orEmpty())
        "v$version · ${PackageInfoCompat.getLongVersionCode(info)}"
    }.getOrDefault("")

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            setTextSizeSp(size)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    private fun icon(res: Int, sizeDp: Int, tint: Int): ImageView =
        ImageView(this).apply {
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(tint)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

    private fun TextView.setCompoundIcon(
        startRes: Int? = null,
        endRes: Int? = null,
        sizeDp: Int,
        tint: Int,
    ) {
        fun sized(res: Int?): Drawable? = res?.let {
            getDrawable(it)?.mutate()?.apply {
                setBounds(0, 0, dp(sizeDp), dp(sizeDp))
                setTint(tint)
            }
        }
        setCompoundDrawables(sized(startRes), null, sized(endRes), null)
        compoundDrawablePadding = dp(4)
    }

    private fun styleSegment(button: TextView, title: String, selected: Boolean, available: Boolean) {
        val mark = if (selected) "●" else "○"
        button.text = "$mark $title"
        if (selected) {
            button.background = if (available) rounded(palette.accent, null, segmentRadius())
            else rounded(palette.button, palette.outline, segmentRadius())
            button.setTextColor(if (available) palette.onAccent else palette.secondaryText)
        } else {
            button.background = rounded(Color.TRANSPARENT, null, segmentRadius())
            button.setTextColor(if (available) palette.primaryText else palette.secondaryText)
        }
        button.alpha = if (available) 1f else 0.45f
    }

    private fun setPrimary(title: String, enabled: Boolean, primary: Boolean) {
        val foreground = if (primary) palette.onAccent else palette.accent
        primaryButton.text = title
        primaryButton.isEnabled = enabled
        primaryButton.background = if (primary) rounded(palette.accent, null, if (dense) 14 else 18)
        else rounded(palette.button, palette.accentTrack, if (dense) 14 else 18)
        primaryButton.setTextColor(foreground)
        primaryButton.setCompoundDrawables(null, null, null, null)
        primaryButton.compoundDrawablePadding = 0
        primaryButton.alpha = if (enabled) 1f else 0.5f
    }

    private fun highlightToken(text: String, token: String, color: Int): CharSequence {
        val start = text.indexOf(token, ignoreCase = true)
        if (start < 0) return text
        return SpannableString(text).apply {
            setSpan(ForegroundColorSpan(color), start, start + token.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun segmentRadius(): Int = if (dense) 18 else 22

    /** Fixed detail strip height: vertical padding x2 + primary slot + gap + hint slot. */
    private fun detailStripHeight(): Int =
        dp(if (dense) 10 else 12) * 2 +
            dp(if (dense) 22 else 26) +
            dp(if (dense) 4 else 5) +
            dp(if (dense) 18 else 22)

    private fun dividerLine(): View = View(this).apply { setBackgroundColor(palette.outline) }

    private fun verticalDivider(heightDp: Int): View = View(this).apply { setBackgroundColor(palette.outline) }

    private fun rounded(color: Int, stroke: Int? = null, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun circle(color: Int, stroke: Int? = null, strokeWidthDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (stroke != null) setStroke(dp(strokeWidthDp), stroke)
        }

    private fun mix(base: Int, overlay: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(base) * (1f - f) + Color.red(overlay) * f).roundToInt(),
            (Color.green(base) * (1f - f) + Color.green(overlay) * f).roundToInt(),
            (Color.blue(base) * (1f - f) + Color.blue(overlay) * f).roundToInt(),
        )
    }

    private data class StatusVisual(val symbol: String, val bg: Int, val stroke: Int?, val fg: Int)

    private data class DisplayStage(
        val labelRes: Int,
        val steps: List<ConnectionStepProgress>,
    )

    private enum class TimelineMark { CHECK, DOT, CROSS, TEXT }

    private data class TimelineVisual(
        val mark: TimelineMark,
        val symbol: String,
        val bg: Int,
        val stroke: Int?,
        val fg: Int,
        val durationColor: Int,
    )

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density * uiScale).roundToInt()

    private fun TextView.setTextSizeSp(sizeSp: Float) {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp * uiScale)
    }

    private companion object {
        const val TICK_MS = 250L
        const val SPINNER_TURN_MS = 900L
        const val EXPANDED_MIN_WIDTH_DP = 840
        const val EXPANDED_MIN_HEIGHT_DP = 450
        const val ROOMY_MIN_WIDTH_DP = 1100
        const val ROOMY_MIN_HEIGHT_DP = 600
        const val ROOMY_BASE_HEIGHT_DP = 600
        const val ROOMY_MIN_SCALE = 1.1f
        const val ROOMY_MAX_SCALE = 1.5f
        const val SETTINGS_TOUCH_TARGET_WIDTH_DP = 72
    }
}

/** Segmented stage progress bar: one segment per visible stage. */
private class StartupProgressBar(context: Context, private val palette: DiPlayPalette) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var stages: List<ConnectionStepState> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = h / 2f
        val count = stages.size
        if (count == 0) {
            paint.color = palette.trackOff
            canvas.drawRoundRect(0f, 0f, w, h, radius, radius, paint)
            return
        }
        val gap = minOf(h * 0.6f, 4f * resources.displayMetrics.density)
        val segmentWidth = (w - gap * (count - 1)) / count
        stages.forEachIndexed { index, state ->
            paint.color = when (state) {
                ConnectionStepState.COMPLETE -> palette.success
                ConnectionStepState.RUNNING -> palette.accent
                ConnectionStepState.FAILED -> palette.danger
                ConnectionStepState.CANCELLED, ConnectionStepState.SKIPPED -> palette.button
                ConnectionStepState.PENDING -> palette.trackOff
            }
            val left = index * (segmentWidth + gap)
            canvas.drawRoundRect(left, 0f, left + segmentWidth, h, radius, radius, paint)
        }
    }
}

private object ConnectionProgressClock {
    fun now(): Long = System.nanoTime() / 1_000_000L
}
