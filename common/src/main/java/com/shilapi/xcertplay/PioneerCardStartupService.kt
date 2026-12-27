package com.shilapi.xcertplay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.pioneer.PioneerUsbPolicy

class PioneerCardStartupService : Service() {
    private var logo: ImageView? = null
    private var monitor: HomeScreenMonitor? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!supported(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return try {
            NavigationWidgetUpdater.attach(applicationContext)
            if (!HomeScreenMonitor.hasAccess(this)) {
                Log.w("DiPlay-CardLogo", "Desktop detection requires usage access")
                return START_STICKY
            }
            if (monitor == null) {
                monitor = HomeScreenMonitor(this, setOf("jp.pioneer.ceam.home")) { visible ->
                    if (visible) {
                        NavigationWidgetUpdater.refreshPioneerCard()
                        showLogo()
                    } else hideLogo()
                }.also { it.start() }
            }
            START_STICKY
        } catch (error: Exception) {
            Log.e("DiPlay-CardLogo", "Background card owner failed", error)
            stopSelf(startId)
            START_NOT_STICKY
        }
    }

    private fun showLogo() {
        if (logo != null || !Settings.canDrawOverlays(this)) return
        val metrics = resources.displayMetrics
        if (metrics.widthPixels != 1280 || metrics.heightPixels != 720) return
        val windows = getSystemService(WindowManager::class.java) ?: return
        val image = ImageView(this).apply {
            setImageResource(R.drawable.pioneer_card_carplay)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        @Suppress("DEPRECATION")
        val params = WindowManager.LayoutParams(
            154, 154, WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = 1070
            y = 401
            title = "DiPlay card logo"
        }
        runCatching { windows.addView(image, params) }
            .onSuccess { logo = image }
            .onFailure { Log.e("DiPlay-CardLogo", "Overlay failed", it) }
    }

    private fun hideLogo() {
        logo?.let { image ->
            runCatching { getSystemService(WindowManager::class.java)?.removeViewImmediate(image) }
                .onFailure { Log.w("DiPlay-CardLogo", "Overlay removal failed", it) }
        }
        logo = null
    }

    override fun onDestroy() {
        monitor?.stop()
        monitor = null
        hideLogo()
        super.onDestroy()
    }

    internal companion object {
        private fun supported(context: Context): Boolean = Build.VERSION.SDK_INT <= 25 &&
            PioneerUsbPolicy.matchesDevice()

        fun start(context: Context) {
            if (!supported(context)) return
            runCatching { context.startService(Intent(context, PioneerCardStartupService::class.java)) }
                .onFailure { Log.e("DiPlay-CardLogo", "Background startup failed", it) }
        }
    }
}