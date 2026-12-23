package com.libremobileos.freeform.server.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.util.Slog
import android.view.Display
import android.view.DisplayInfo
import android.graphics.Matrix
import android.view.InputDevice
import android.view.GestureDetector
import android.view.IRotationWatcher
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.android.server.LocalServices
import com.android.server.wm.WindowManagerInternal
import com.libremobileos.freeform.ILMOFreeformDisplayCallback
import com.libremobileos.freeform.server.Debug.dlog
import com.libremobileos.freeform.server.LMOFreeformServiceHolder
import com.libremobileos.freeform.server.SystemServiceHolder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class FreeformWindow(
    val handler: Handler,
    val context: Context,
    private val appConfig: AppConfig,
    val freeformConfig: FreeformConfig
): TextureView.SurfaceTextureListener, ILMOFreeformDisplayCallback.Stub(), View.OnTouchListener,
    WindowManagerInternal.DisplaySecureContentListener {

    var freeformTaskStackListener: FreeformTaskStackListener? = null
    val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val windowManagerInt = LocalServices.getService(WindowManagerInternal::class.java)
    val windowParams = WindowManager.LayoutParams()
    private val resourceHolder = RemoteResourceHolder(context, FREEFORM_PACKAGE)
    var freeformLayout: ViewGroup? = null
    var freeformRootView: ViewGroup? = null
    var freeformView: TextureView? = null
    private var topBarView: View? = null
    private var bottomBarView: View? = null
    private var aspectRatioView: TextView? = null
    private var aspectRatioPopup: AspectRatioPopup? = null
    var veilView: ViewGroup? = null
    var aspectRatioMode: AspectRatioMode = AspectRatioMode.ORIGINAL
        private set
    private var displayId = Display.INVALID_DISPLAY
    var defaultDisplayWidth = context.resources.displayMetrics.widthPixels
    var defaultDisplayHeight = context.resources.displayMetrics.heightPixels
    var defaultDisplayRotation = context.display.rotation
    private val hangUpGestureListener = HangUpGestureListener(this)
    private val defaultDisplayInfo = DisplayInfo()
    private val destroyRunnable = Runnable { destroy("destroyRunnable", true) }

    private var appPackageName: String = ""
    private var appIcon: Drawable? = null
    private var isInitialized = false
    private var manifestOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var sidebarInitialSizeApplied = false
    private var zOrderUpdatePosted = false
    private var orientationHintPortrait: Boolean? = null
    private var presetBaseArea: Double? = null
    private var presetBoundsCache: WindowBounds? = null
    private var presetResizeAnimator: ValueAnimator? = null
    private var presetResizeTarget: WindowSize? = null
    private var presetRevealRunnable: Runnable? = null
    private val presetResizeInterpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    private val rotationWatcher = object : IRotationWatcher.Stub() {
        override fun onRotationChanged(rotation: Int) {
            dlog(TAG, "onRotationChanged($rotation)")
            presetBoundsCache = null
            defaultDisplayWidth = context.resources.displayMetrics.widthPixels
            defaultDisplayHeight = context.resources.displayMetrics.heightPixels
            defaultDisplayRotation = context.display.rotation
            measureSize()
            handler.post {
                val deferReveal = !freeformConfig.isHangUp && aspectRatioMode.isPreset
                cancelAspectRatioResizeAnimation(
                    applyTarget = false,
                    reveal = !deferReveal
                )
                if (freeformConfig.isHangUp) {
                    dismissAspectRatioPopup()
                }
                changeOrientation()
                if (freeformConfig.isHangUp) {
                    toHangUp()
                } else {
                    if (aspectRatioMode.isPreset) {
                        presetBaseArea = null
                        applyAspectRatioMode(aspectRatioMode, animate = false)
                    }
                    makeSureFreeformInScreen()
                    aspectRatioPopup?.onConfigurationChanged()
                }
            }
            measureScale()
            LMOFreeformServiceHolder.resizeFreeform(
                this@FreeformWindow,
                freeformConfig.freeformWidth,
                freeformConfig.freeformHeight,
                freeformConfig.densityDpi
            )
            freeformView?.surfaceTexture?.setDefaultBufferSize(
                freeformConfig.freeformWidth,
                freeformConfig.freeformHeight
            )
        }
    }

    companion object {
        private const val TAG = "LMOFreeform/FreeformWindow"
        private const val FREEFORM_PACKAGE = "com.libremobileos.freeform"
        private const val FREEFORM_LAYOUT = "view_freeform"
        private const val WINDOW_DESTROY_WAIT_MS = 10000L
        private const val PRESET_RESIZE_DURATION_MS = 300L
        private const val PRESET_RESIZE_REVEAL_DELAY_MS = 120L
        private const val PORTRAIT_INITIAL_ASPECT = 2f / 3f
        private const val LANDSCAPE_INITIAL_ASPECT = 16f / 9f
    }

    init {
        if (LMOFreeformServiceHolder.ping()) {
            Slog.i(TAG, "FreeformWindow init")
            extractPackageInfo()
            populateFreeformConfig()
            handler.post {
                if (addFreeformView()) {
                    isInitialized = true
                } else {
                    destroy("init:addFreeform failed")
                }
            }
        } else {
            Slog.e(TAG, "FreeformWindow init failed: service not running")
            destroy("init:service not running")
        }
    }

    override fun onDisplayPaused() {
        //NOT USED
    }

    override fun onDisplayResumed() {
        //NOT USED
    }

    override fun onDisplayStopped() {
        //NOT USED
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        dlog(TAG, "onSurfaceTextureAvailable width:$width height:$height")
        if (displayId < 0) {
            LMOFreeformServiceHolder.createDisplay(freeformConfig, appConfig, Surface(surfaceTexture), this)
        }
        surfaceTexture.setDefaultBufferSize(freeformConfig.freeformWidth, freeformConfig.freeformHeight)
    }

    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        surfaceTexture.setDefaultBufferSize(freeformConfig.freeformWidth, freeformConfig.freeformHeight)
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        return true
    }

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        //NOT USED
    }

    override fun onDisplayAdd(displayId: Int) {
        Slog.i(TAG, "onDisplayAdd displayId=$displayId, $appConfig")
        handler.post {
            this.displayId = displayId
            freeformTaskStackListener = FreeformTaskStackListener(displayId, this)
            SystemServiceHolder.activityTaskManager.registerTaskStackListener(freeformTaskStackListener)
            if (appConfig.taskId != -1) {
                dlog(TAG, "moving taskId=${appConfig.taskId} to freeform display")
                freeformTaskStackListener!!.taskId = appConfig.taskId
                runCatching {
                    // TODO: find a new way for this since getTaskDescription was removed in fwb commit a7cae90a991e
                    // if (SystemServiceHolder.activityTaskManager.getTaskDescription(appConfig.taskId) == null) {
                    //     throw Exception("stale task")
                    // }
                    SystemServiceHolder.activityTaskManager.moveRootTaskToDisplay(appConfig.taskId, displayId)
                }
                .onFailure { e ->
                    Slog.e(TAG, "failed to move task ${appConfig.taskId}: $e, fallback to startApp")
                    startApp()
                }
            } else if (appConfig.userId == -100) {
                if (appConfig.pendingIntent == null) destroy("onDisplayAdd:userId=-100, but pendingIntent is null")
                else {
                    LMOFreeformServiceHolder.startPendingIntent(appConfig.pendingIntent, displayId)
                }
            } else {
                startApp()
            }

            val layout = freeformLayout
            if (layout == null) {
                Slog.e(TAG, "freeformLayout is null")
                destroy("onDisplayAdd:freeformLayout is null")
                return@post
            }
            val arrowBack = resourceHolder.getLayoutChildViewByTag<View>(layout, "arrowBack")
            if (null == arrowBack) {
                Slog.e(TAG, "right&rightScale view is null")
                destroy("onDisplayAdd:backView is null")
                return@post
            }
            arrowBack.setOnClickListener(RightViewClickListener(this@FreeformWindow))
            bringToFront()
        }
    }

    private fun startApp() {
        if (displayId == Display.INVALID_DISPLAY) {
            Slog.e(TAG, "cannot startApp: displayId not yet set!")
            return
        }
        if (LMOFreeformServiceHolder.startApp(context, appConfig, displayId).not())
            destroy("startApp failed")
    }

    override fun onDisplayHasSecureWindowOnScreenChanged(displayId: Int, hasSecureWindowOnScreen: Boolean) {
        if (displayId != this.displayId) return;
        dlog(TAG, "onDisplayHasSecureWindowOnScreenChanged: $hasSecureWindowOnScreen")
        windowParams.apply {
            flags = if (hasSecureWindowOnScreen) {
                flags or WindowManager.LayoutParams.FLAG_SECURE
            } else {
                flags xor WindowManager.LayoutParams.FLAG_SECURE
            }
        }
        handler.post {
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Slog.e(TAG, "updateViewLayout failed: $it") }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            bringToFront()
        }
        val newEvent = MotionEvent.obtain(event)
        val scaleMatrix = Matrix().apply {
            setScale(freeformConfig.scale, freeformConfig.scale)
        }
        newEvent.transform(scaleMatrix)
        newEvent.setSource(InputDevice.SOURCE_TOUCHSCREEN)
        LMOFreeformServiceHolder.touch(newEvent, displayId)
        newEvent.recycle()
        return true
    }

    /**
     * get freeform screen dimen / freeform view dimen
     */
    private fun populateFreeformConfig() {
        measureSize()
        applySidebarInitialSize()
        measureScale()
        context.display.getDisplayInfo(defaultDisplayInfo)
        val activeRefreshRate = context.display.mode?.refreshRate?.takeIf { it > 0f }
            ?: defaultDisplayInfo.refreshRate
        freeformConfig.apply {
            refreshRate = 0f
            presentationDeadlineNanos = if (activeRefreshRate > 0f) {
                (1_000_000_000L / activeRefreshRate).toLong()
            } else {
                defaultDisplayInfo.presentationDeadlineNanos
            }
            dlog(TAG, "populateFreeformConfig: activeRefreshRate=$activeRefreshRate $this")
        }
    }

    fun measureSize() {
        val isPortrait = defaultDisplayRotation == Surface.ROTATION_0 ||
                defaultDisplayRotation == Surface.ROTATION_180
        freeformConfig.apply {
            height = (defaultDisplayHeight * (if (isPortrait) 0.4 else 0.7)).roundToInt()
            width = if (isPortrait) {
                (defaultDisplayWidth * 0.7).roundToInt()
            } else {
                // Landscape: increase width by 1.6x while preserving aspect ratio base
                val baseWidth = defaultDisplayHeight * defaultDisplayHeight / defaultDisplayWidth
                (baseWidth * 1.6).roundToInt()
            }
            dlog(TAG, "measureSize: isPortrait=$isPortrait width=$width height=$height")
        }
    }

    /**
     * Applies the compact initial size used when an app is launched from the Sidebar. This runs
     * once before the window is attached and is deliberately separate from [measureSize], so
     * the original dynamic resize/orientation behavior is untouched.
     */
    private fun applySidebarInitialSize() {
        if (sidebarInitialSizeApplied) return
        if (appConfig.userId == -100 || appConfig.pendingIntent != null) {
            return
        }
        val displayInfo = DisplayInfo()
        val hasDisplayInfo = runCatching {
            context.display.getDisplayInfo(displayInfo)
        }.isSuccess
        val availableWidth = if (hasDisplayInfo && displayInfo.appWidth > 0) {
            displayInfo.appWidth
        } else {
            defaultDisplayWidth
        }
        val availableHeight = if (hasDisplayInfo && displayInfo.appHeight > 0) {
            displayInfo.appHeight
        } else {
            defaultDisplayHeight
        }
        if (availableWidth <= 0 || availableHeight <= 0) return

        val density = context.resources.displayMetrics.density
        val margin = (12f * density).roundToInt()
        val minWidth = (160f * density).roundToInt().coerceAtLeast(1)
        val minHeight = (140f * density).roundToInt().coerceAtLeast(1)

        val devicePortrait = defaultDisplayWidth <= defaultDisplayHeight
        val appPortrait = sidebarAppPortrait()
        val widthFill: Float
        val heightFill: Float
        val aspect = if (appPortrait) {
            PORTRAIT_INITIAL_ASPECT
        } else {
            LANDSCAPE_INITIAL_ASPECT
        }
        when {
            appPortrait && devicePortrait -> {
                widthFill = 0.70f
                heightFill = 0.46f
            }
            appPortrait -> {
                widthFill = 0.45f
                heightFill = 0.88f
            }
            devicePortrait -> {
                widthFill = 0.92f
                heightFill = 0.54f
            }
            else -> {
                widthFill = 0.70f
                heightFill = 0.80f
            }
        }

        val maxWidth = (defaultDisplayWidth * 0.94f).roundToInt().coerceAtLeast(minWidth)
        val maxHeight = (defaultDisplayHeight * 0.94f).roundToInt().coerceAtLeast(minHeight)
        val availableContentWidth = (availableWidth - margin * 2).coerceAtLeast(1)
        val availableContentHeight = (availableHeight - margin * 2).coerceAtLeast(1)

        var width = (availableContentWidth * widthFill).roundToInt().coerceIn(minWidth, maxWidth)
        var height = (width / aspect).roundToInt()
        val heightBound = (availableContentHeight * heightFill)
            .roundToInt()
            .coerceIn(minHeight, maxHeight)
        if (height > heightBound) {
            height = heightBound
            width = (height * aspect).roundToInt()
        }
        if (width < minWidth) {
            width = minWidth
            height = (width / aspect).roundToInt()
        }
        if (height < minHeight) {
            height = minHeight
            width = (height * aspect).roundToInt()
        }
        width = width.coerceAtMost(maxWidth)
        height = height.coerceAtMost(maxHeight)
        if (appPortrait && width >= height) {
            height = width + 1
        } else if (!appPortrait && width <= height) {
            width = height + 1
        }
        if (width > maxWidth || height > maxHeight) {
            return
        }

        freeformConfig.width = width
        freeformConfig.height = height
        sidebarInitialSizeApplied = true
        dlog(
            TAG,
            "applySidebarInitialSize: app=${if (appPortrait) "portrait" else "landscape"} " +
                    "device=${if (devicePortrait) "portrait" else "landscape"} " +
                    "window=${width}x$height available=${availableWidth}x$availableHeight"
        )
    }

    private fun sidebarAppPortrait(): Boolean {
        return when (manifestOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> true

            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> false

            else -> naturalDisplayPortrait()
        }
    }

    /**
     * Returns the display's natural orientation regardless of the current rotation. Sidebar apps
     * launched from a landscape game must not inherit the game's orientation when their manifest
     * does not request one.
     */
    private fun naturalDisplayPortrait(): Boolean {
        val display = context.display
        val supportedModes = runCatching { display.supportedModes }
            .getOrNull() ?: emptyArray<Display.Mode>()
        val mode = runCatching { display.mode }.getOrNull()
            ?: supportedModes.maxByOrNull {
                it.physicalWidth.toLong() * it.physicalHeight.toLong()
            }
        if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
            return mode.physicalWidth <= mode.physicalHeight
        }
        return defaultDisplayWidth <= defaultDisplayHeight
    }

    fun measureScale() {
        freeformConfig.apply {
            val widthScale = min(defaultDisplayWidth, defaultDisplayHeight) * 1.0f / min(width, height)
            val heightScale = max(defaultDisplayWidth, defaultDisplayHeight) * 1.0f / max(width, height)
            scale = min(widthScale, heightScale)
            freeformWidth = (width * scale).roundToInt()
            freeformHeight = (height * scale).roundToInt()
            dlog(TAG, "measureScale: $scale freeformWidth=$freeformWidth freeformHeight=$freeformHeight")
        }
    }

    /**
     * The intended window orientation is taken from the existing manifest/natural detection first.
     * When that is ambiguous, the current freeform window state is used. A square window keeps the
     * last non-square orientation hint so selecting 1:1 cannot make the next preset flip randomly.
     */
    fun intendedWindowPortrait(): Boolean {
        return when (manifestOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> true

            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> false

            else -> {
                val width = freeformConfig.width
                val height = freeformConfig.height
                when {
                    width > height -> {
                        orientationHintPortrait = false
                        false
                    }
                    height > width -> {
                        orientationHintPortrait = true
                        true
                    }
                    else -> orientationHintPortrait ?: sidebarAppPortrait()
                }
            }
        }
    }

    private fun rememberWindowOrientation() {
        if (manifestOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) return
        val width = freeformConfig.width
        val height = freeformConfig.height
        if (width == height) return
        orientationHintPortrait = height > width
    }

    fun presetBounds(): WindowBounds {
        presetBoundsCache?.let { return it }
        val displayInfo = DisplayInfo()
        val hasDisplayInfo = runCatching {
            context.display.getDisplayInfo(displayInfo)
        }.isSuccess
        val availableWidth = if (hasDisplayInfo && displayInfo.appWidth > 0) {
            displayInfo.appWidth
        } else {
            defaultDisplayWidth
        }
        val availableHeight = if (hasDisplayInfo && displayInfo.appHeight > 0) {
            displayInfo.appHeight
        } else {
            defaultDisplayHeight
        }
        val margin = (8f * context.resources.displayMetrics.density).roundToInt()
        val minSize = AspectRatioCalculator.MIN_DIMENSION
        val originalMaxWidth = defaultDisplayWidth.coerceAtLeast(minSize)
        val originalMaxHeight = (defaultDisplayHeight * 0.9f).roundToInt().coerceAtLeast(minSize)
        val bounds = WindowBounds(
            minSize,
            minSize,
            minOf((availableWidth - margin * 2).coerceAtLeast(minSize), originalMaxWidth),
            minOf((availableHeight - margin * 2).coerceAtLeast(minSize), originalMaxHeight)
        )
        presetBoundsCache = bounds
        return bounds
    }

    fun onAspectRatioResizeCommitted() {
        if (aspectRatioMode.isPreset) {
            presetBaseArea = freeformConfig.width.toDouble() * freeformConfig.height
        }
    }

    fun keepPresetWindowInBounds() {
        if (!aspectRatioMode.isPreset || freeformConfig.isHangUp) return
        clampPresetPosition()
        freeformLayout?.let { layout ->
            runCatching { windowManager.updateViewLayout(layout, windowParams) }
                .onFailure { Slog.e(TAG, "updateViewLayout after preset resize failed: $it") }
        }
    }

    private fun clampPresetPosition() {
        val margin = (4f * context.resources.displayMetrics.density).roundToInt()
        val halfWidth = ((defaultDisplayWidth - freeformConfig.width) / 2 - margin).coerceAtLeast(0)
        val halfHeight = ((defaultDisplayHeight - freeformConfig.height) / 2 - margin).coerceAtLeast(0)
        windowParams.x = windowParams.x.coerceIn(-halfWidth, halfWidth)
        windowParams.y = windowParams.y.coerceIn(-halfHeight, halfHeight)
    }

    private fun updateAspectRatioLabel() {
        aspectRatioView?.text = aspectRatioMode.shortLabel
    }

    private fun dismissAspectRatioPopup() {
        val popup = aspectRatioPopup ?: return
        aspectRatioPopup = null
        handler.post { popup.dismiss() }
    }

    private fun showAspectRatioMenu(anchor: View) {
        val current = aspectRatioPopup
        if (current?.isShowing() == true) {
            current.dismiss()
            return
        }
        val popup = AspectRatioPopup(this, anchor)
        aspectRatioPopup = popup
        popup.setOnDismissListener {
            if (aspectRatioPopup === popup) aspectRatioPopup = null
        }
        popup.show()
    }

    fun applyAspectRatioMode(mode: AspectRatioMode, animate: Boolean = true) {
        handler.post {
            aspectRatioMode = mode
            updateAspectRatioLabel()
            if (mode.isPreset) {
                val area = presetBaseArea
                    ?: (freeformConfig.width.toDouble() * freeformConfig.height)
                presetBaseArea = area
                val size = AspectRatioCalculator.fromArea(
                    mode,
                    intendedWindowPortrait(),
                    area,
                    presetBounds()
                )
                if (size != null) {
                    applyPresetSize(size, animate)
                } else {
                    cancelAspectRatioResizeAnimation(applyTarget = false, reveal = true)
                }
            } else {
                settleAspectRatioResizeAtCurrentSize()
                presetBaseArea = null
            }
            bringToFront()
        }
    }

    fun cancelAspectRatioResizeForManualGesture() {
        if (presetResizeAnimator == null && presetRevealRunnable == null) return
        cancelAspectRatioResizeAnimation(applyTarget = false, reveal = false)
    }

    private fun applyPresetSize(size: WindowSize, animate: Boolean) {
        if (freeformConfig.isHangUp) return
        if (animate) {
            animatePresetSize(size)
        } else {
            cancelAspectRatioResizeAnimation(applyTarget = false, reveal = true)
            applyPresetSizeImmediate(size)
        }
    }

    private fun animatePresetSize(target: WindowSize) {
        val rootView = freeformRootView ?: return
        val layout = freeformLayout ?: return
        val veil = veilView ?: return
        if (freeformConfig.isHangUp) return

        cancelAspectRatioResizeAnimation(applyTarget = false, reveal = false)
        val startWidth = (rootView.layoutParams?.width ?: freeformConfig.width)
            .coerceAtLeast(AspectRatioCalculator.MIN_DIMENSION)
        val startHeight = (rootView.layoutParams?.height ?: freeformConfig.height)
            .coerceAtLeast(AspectRatioCalculator.MIN_DIMENSION)
        if (startWidth == target.width && startHeight == target.height) {
            applyPresetSizeImmediate(target)
            scheduleAspectRatioResizeReveal(delay = 0L)
            return
        }

        rootView.visibility = View.INVISIBLE
        veil.visibility = View.VISIBLE
        freeformConfig.width = startWidth
        freeformConfig.height = startHeight

        var lastWidth = startWidth
        var lastHeight = startHeight
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PRESET_RESIZE_DURATION_MS
            interpolator = presetResizeInterpolator
            addUpdateListener { valueAnimator ->
                if (presetResizeAnimator !== valueAnimator) return@addUpdateListener
                val fraction = valueAnimator.animatedFraction
                val width = (startWidth + (target.width - startWidth) * fraction)
                    .roundToInt()
                    .coerceAtLeast(AspectRatioCalculator.MIN_DIMENSION)
                val height = (startHeight + (target.height - startHeight) * fraction)
                    .roundToInt()
                    .coerceAtLeast(AspectRatioCalculator.MIN_DIMENSION)
                if (width == lastWidth && height == lastHeight) return@addUpdateListener
                lastWidth = width
                lastHeight = height
                freeformConfig.width = width
                freeformConfig.height = height
                rootView.layoutParams = rootView.layoutParams.apply {
                    this.width = width
                    this.height = height
                }
                val previousX = windowParams.x
                val previousY = windowParams.y
                clampPresetPosition()
                if (windowParams.x != previousX || windowParams.y != previousY) {
                    runCatching { windowManager.updateViewLayout(layout, windowParams) }
                        .onFailure {
                            Slog.e(
                                TAG,
                                "updateViewLayout during aspect ratio animation failed: $it"
                            )
                        }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (presetResizeAnimator !== animation) return
                    presetResizeAnimator = null
                    presetResizeTarget = null
                    applyPresetSizeImmediate(target)
                    scheduleAspectRatioResizeReveal()
                }
            })
        }
        presetResizeAnimator = animator
        presetResizeTarget = target
        animator.start()
    }

    /**
     * Applies a selected ratio while keeping the current window area approximately unchanged.
     * The window is not recreated and the virtual display is resized through the same path as a
     * normal manual resize.
     */
    private fun applyPresetSizeImmediate(size: WindowSize) {
        val rootView = freeformRootView ?: return
        val layout = freeformLayout ?: return
        if (freeformConfig.isHangUp) return

        freeformConfig.width = size.width
        freeformConfig.height = size.height
        rootView.layoutParams = rootView.layoutParams.apply {
            width = size.width
            height = size.height
        }
        clampPresetPosition()
        runCatching { windowManager.updateViewLayout(layout, windowParams) }
            .onFailure { Slog.e(TAG, "updateViewLayout after aspect ratio failed: $it") }
        measureScale()
        LMOFreeformServiceHolder.resizeFreeform(
            this,
            freeformConfig.freeformWidth,
            freeformConfig.freeformHeight,
            freeformConfig.densityDpi
        )
        freeformView?.surfaceTexture?.setDefaultBufferSize(
            freeformConfig.freeformWidth,
            freeformConfig.freeformHeight
        )
        dlog(
            TAG,
            "applyPresetSize: ${aspectRatioMode.shortLabel} " +
                    "portrait=${intendedWindowPortrait()} window=${size.width}x${size.height}"
        )
    }

    private fun settleAspectRatioResizeAtCurrentSize() {
        val wasAnimating = presetResizeAnimator != null
        if (!wasAnimating && presetRevealRunnable == null) return
        val current = WindowSize(
            freeformConfig.width.coerceAtLeast(AspectRatioCalculator.MIN_DIMENSION),
            freeformConfig.height.coerceAtLeast(AspectRatioCalculator.MIN_DIMENSION)
        )
        cancelAspectRatioResizeAnimation(applyTarget = false, reveal = false)
        if (wasAnimating) {
            applyPresetSizeImmediate(current)
        }
        scheduleAspectRatioResizeReveal(delay = 0L)
    }

    private fun cancelAspectRatioResizeAnimation(applyTarget: Boolean, reveal: Boolean) {
        cancelAspectRatioResizeReveal()
        val animator = presetResizeAnimator
        val target = presetResizeTarget
        presetResizeAnimator = null
        presetResizeTarget = null
        animator?.cancel()
        if (applyTarget && target != null) {
            applyPresetSizeImmediate(target)
        }
        if (reveal) {
            freeformRootView?.visibility = View.VISIBLE
            veilView?.visibility = View.GONE
        }
    }

    private fun scheduleAspectRatioResizeReveal(
        delay: Long = PRESET_RESIZE_REVEAL_DELAY_MS
    ) {
        val rootView = freeformRootView ?: return
        val veil = veilView ?: return
        cancelAspectRatioResizeReveal()
        val runnable = Runnable {
            presetRevealRunnable = null
            if (presetResizeAnimator == null) {
                rootView.visibility = View.VISIBLE
                veil.visibility = View.GONE
            }
        }
        presetRevealRunnable = runnable
        handler.postDelayed(runnable, delay)
    }

    private fun cancelAspectRatioResizeReveal() {
        presetRevealRunnable?.let { handler.removeCallbacks(it) }
        presetRevealRunnable = null
    }

    /**
     * Called in system handler
     */
    @SuppressLint("WrongConstant")
    private fun addFreeformView(): Boolean {
        dlog(TAG, "addFreeformView")
        val tmpFreeformLayout = resourceHolder.getLayout(FREEFORM_LAYOUT)!! ?: return false
        freeformLayout = tmpFreeformLayout
        freeformRootView = resourceHolder.getLayoutChildViewByTag<FrameLayout>(tmpFreeformLayout, "freeform_root") ?: return false
        veilView = resourceHolder.getLayoutChildViewByTag<FrameLayout>(tmpFreeformLayout, "veilView") ?: return false
        topBarView = resourceHolder.getLayoutChildViewByTag(tmpFreeformLayout, "topBarView") ?: return false
        bottomBarView = resourceHolder.getLayoutChildViewByTag(tmpFreeformLayout, "bottomBarView") ?: return false
        val moveTouchListener = MoveTouchListener(this)
        topBarView?.setOnTouchListener(moveTouchListener)
        bottomBarView?.setOnTouchListener(moveTouchListener)
        val appIconView = resourceHolder.getLayoutChildViewByTag<ImageView>(tmpFreeformLayout, "appIcon")
        val packageNameView = resourceHolder.getLayoutChildViewByTag<TextView>(tmpFreeformLayout, "packageName")
        aspectRatioView = resourceHolder.getLayoutChildViewByTag<TextView>(tmpFreeformLayout, "aspectRatioView")
        val maximizeView = resourceHolder.getLayoutChildViewByTag<View>(tmpFreeformLayout, "maximizeView")
        val minimizeView = resourceHolder.getLayoutChildViewByTag<View>(tmpFreeformLayout, "minimizeView")
        val pinView = resourceHolder.getLayoutChildViewByTag<View>(tmpFreeformLayout, "pinView")
        val leftScaleView = resourceHolder.getLayoutChildViewByTag<View>(tmpFreeformLayout, "leftScaleView")
        val rightScaleView = resourceHolder.getLayoutChildViewByTag<View>(tmpFreeformLayout, "rightScaleView")
        val veilAppIconView = resourceHolder.getLayoutChildViewByTag<ImageView>(tmpFreeformLayout, "veilAppIcon")
        if (null == minimizeView || null == leftScaleView || null == rightScaleView
                || null == maximizeView || null == pinView || null == appIconView || null == packageNameView
                || null == veilAppIconView) {
            Slog.e(TAG, "left&leftScale&rightScale view is null")
            destroy("addFreeformView:left&leftScale&rightScale view is null")
            return false
        }
        veilAppIconView.setImageDrawable(appIcon)
        appIconView.setImageDrawable(appIcon)
        packageNameView.text = appPackageName
        minimizeView.setOnClickListener(LeftViewClickListener(this))
        maximizeView.setOnClickListener(MaximizeClickListener(this))
        pinView.setOnClickListener(PinClickListener(this))
        aspectRatioView?.setOnClickListener { showAspectRatioMenu(it) }
        updateAspectRatioLabel()
        leftScaleView.setOnTouchListener(AspectRatioScaleTouchDispatcher(this, false))
        rightScaleView.setOnTouchListener(AspectRatioScaleTouchDispatcher(this))

        freeformView = FreeformTextureView(context).apply {
            setOnTouchListener(this@FreeformWindow)
            surfaceTextureListener = this@FreeformWindow
        }
        val rootView = freeformRootView ?: return false
        val view = freeformView ?: return false
        rootView.layoutParams = rootView.layoutParams.apply {
            width = freeformConfig.width
            height = freeformConfig.height
        }
        rootView.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        windowParams.apply {
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            flags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            format = PixelFormat.RGBA_8888
            windowAnimations = android.R.style.Animation_Dialog
        }
        // Set initial positioning based on sidebar position
        setSidebarAwarePosition()

        runCatching {
            windowManager.addView(freeformLayout, windowParams)
            SystemServiceHolder.windowManager.watchRotation(rotationWatcher, Display.DEFAULT_DISPLAY)
            windowManagerInt.registerDisplaySecureContentListener(this)
            bringToFront()
        }.onFailure {
            Slog.e(TAG, "addView failed: $it")
            return false
        }
        return true
    }

    /**
     * Called in system handler
     */
    @SuppressLint("ClickableViewAccessibility")
    fun handleHangUp() {
        val rootView = freeformRootView ?: return
        val layout = freeformLayout ?: return
        val topBar = topBarView ?: return
        val bottomBar = bottomBarView ?: return
        val view = freeformView ?: return

        cancelAspectRatioResizeAnimation(applyTarget = true, reveal = true)
        dismissAspectRatioPopup()
        bringToFront()
        if (freeformConfig.isHangUp) {
            windowParams.apply {
                x = freeformConfig.notInHangUpX
                y = freeformConfig.notInHangUpY
                flags = flags or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            }
            rootView.layoutParams.apply {
                width = freeformConfig.width
                height = freeformConfig.height
            }
            windowManager.updateViewLayout(layout, windowParams)
            topBar.visibility = View.VISIBLE
            bottomBar.visibility = View.VISIBLE
            freeformConfig.isHangUp = false
            view.setOnTouchListener(this)
        } else {
            freeformConfig.notInHangUpX = windowParams.x
            freeformConfig.notInHangUpY = windowParams.y
            toHangUp()
            topBar.visibility = View.GONE
            bottomBar.visibility = View.GONE
            freeformConfig.isHangUp = true
            val gestureDetector = GestureDetector(context, hangUpGestureListener)
            view.setOnTouchListener { _, event ->
                gestureDetector.onTouchEvent(event)
                if (event.action == MotionEvent.ACTION_UP) makeSureFreeformInScreen()
                true
            }
        }
    }

    /**
     * Called in system handler
     */
    fun toHangUp() {
        val rootView = freeformRootView ?: return
        val layout = freeformLayout ?: return

        windowParams.apply {
            x = (defaultDisplayWidth / 2 - freeformConfig.hangUpWidth / 2)
            y = -(defaultDisplayHeight / 2 - freeformConfig.hangUpHeight / 2)
            flags = flags xor WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        }
        rootView.layoutParams = rootView.layoutParams.apply {
            width = freeformConfig.hangUpWidth
            height = freeformConfig.hangUpHeight
        }
        runCatching { windowManager.updateViewLayout(layout, windowParams) }.onFailure { Slog.e(TAG, "$it") }
    }

    /**
     * Called in uiHandler
     */
    fun makeSureFreeformInScreen() {
        val rootView = freeformRootView ?: return

        if (!freeformConfig.isHangUp) {
            val maxWidth = defaultDisplayWidth
            val maxHeight = (defaultDisplayHeight * 0.9).roundToInt()
            if (rootView.layoutParams.width > maxWidth || rootView.layoutParams.height > maxHeight) {
                rootView.layoutParams = rootView.layoutParams.apply {
                    width = min(rootView.width, maxWidth)
                    height = min(rootView.height, maxHeight)
                }
            }
        }
        if (windowParams.x < -(defaultDisplayWidth / 2)) FreeformAnimation.moveInScreenAnimator(windowParams.x, -(defaultDisplayWidth / 2), 300, true, this)
        else if (windowParams.x > (defaultDisplayWidth / 2)) FreeformAnimation.moveInScreenAnimator(windowParams.x, (defaultDisplayWidth / 2), 300, true, this)
        if (windowParams.y < -(defaultDisplayHeight / 2)) FreeformAnimation.moveInScreenAnimator(windowParams.y, -(defaultDisplayHeight / 2), 300, false, this)
        else if (windowParams.y > (defaultDisplayHeight / 2)) FreeformAnimation.moveInScreenAnimator(windowParams.y, (defaultDisplayHeight / 2), 300, false, this)
    }

    /**
     * Change freeform orientation
     * Called in system handler
     */
    fun changeOrientation() {
        val rootView = freeformRootView ?: return
        rememberWindowOrientation()

        rootView.layoutParams = rootView.layoutParams.apply {
            width = if (freeformConfig.isHangUp) freeformConfig.hangUpWidth else freeformConfig.width
            height = if (freeformConfig.isHangUp) freeformConfig.hangUpHeight else freeformConfig.height
        }
    }

    fun getDisplayId(): Int = displayId

    /**
     * Raises this overlay without removing/re-adding its view, which would destroy the
     * SurfaceTexture backing the virtual display.
     */
    fun bringToFront() {
        if (zOrderUpdatePosted) return
        zOrderUpdatePosted = true
        handler.post {
            zOrderUpdatePosted = false
            FreeformZOrder.bringToFront(this)
        }
    }

    fun getFreeformId(): String {
        return "${appConfig.packageName},${appConfig.activityName},${appConfig.userId}"
    }

    fun close() {
        dlog(TAG, "close()")
        runCatching {
            SystemServiceHolder.activityTaskManager.removeTask(freeformTaskStackListener!!.taskId)
            removeView()
        }.onFailure { exception ->
            Slog.e(TAG, "removeTask failed: ", exception)
            destroy("window.close() fallback")
        }
    }

    fun removeView(runDestroy: Boolean = true) {
        dlog(TAG, "removeView($runDestroy)")
        cancelAspectRatioResizeAnimation(applyTarget = false, reveal = false)
        dismissAspectRatioPopup()
        handler.removeCallbacks(destroyRunnable)

        freeformLayout?.let { layout ->
            handler.post {
                runCatching {
                    windowManager.removeViewImmediate(layout)
                    dlog(TAG, "removeView success")
                }.onFailure { exception ->
                    Slog.e(TAG, "removeView failed $exception")
                }
            }
        }

        // wait for onTaskRemoved(), but take it into our own hands in case its never triggered.
        if (runDestroy)
            handler.postDelayed(destroyRunnable, WINDOW_DESTROY_WAIT_MS)
    }

    fun destroy(callReason: String, shouldRemoveTask: Boolean = false) {
        Slog.i(TAG, "destroy ${getFreeformId()}, displayId=$displayId callReason: $callReason")
        cancelAspectRatioResizeAnimation(applyTarget = false, reveal = false)
        dismissAspectRatioPopup()

        if (!isInitialized) {
            Slog.w(TAG, "destroy called on uninitialized window")
            return
        }

        removeView(false)
        handler.removeCallbacks(destroyRunnable)

        freeformTaskStackListener?.let {
            SystemServiceHolder.activityTaskManager.unregisterTaskStackListener(it)
        }

        runCatching {
            SystemServiceHolder.windowManager.removeRotationWatcher(rotationWatcher)
        }.onFailure {
            Slog.e(TAG, "Failed to remove rotation watcher", it)
        }

        LMOFreeformServiceHolder.releaseFreeform(this)
        FreeformWindowManager.removeWindow(getFreeformId())
        windowManagerInt.unregisterDisplaySecureContentListener(this)

        freeformTaskStackListener?.taskId?.let {
            if (it != -1 && shouldRemoveTask) {
                Slog.i(TAG, "destroy: remove taskId $it again")
                runCatching { SystemServiceHolder.activityTaskManager.removeTask(it) }
            }
        }

        isInitialized = false
    }

    private fun queryManifestOrientation(pm: PackageManager, component: ComponentName): Int {
        var current = component
        repeat(4) {
            val info = runCatching { pm.getActivityInfo(current, 0) }.getOrNull()
                ?: return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (info.screenOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                return info.screenOrientation
            }
            val target = info.targetActivity
                ?: return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            current = ComponentName.createRelative(info.packageName, target)
        }
        return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    private fun extractPackageInfo() {
        try {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(appConfig.packageName, 0)
            appPackageName = pm.getApplicationLabel(ai).toString()
            appIcon = pm.getApplicationIcon(ai)
            manifestOrientation = if (appConfig.activityName.isEmpty()) {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            } else {
                queryManifestOrientation(
                    pm,
                    ComponentName.createRelative(appConfig.packageName, appConfig.activityName)
                )
            }
        } catch (e: Exception) {
            Slog.e(TAG, "Failed to retrieve app info: ${e.message}")
            appPackageName = ""
            appIcon = null
            manifestOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun setSidebarAwarePosition() {
        val isLandscape = defaultDisplayWidth > defaultDisplayHeight
        val windowWidth = freeformConfig.width
        val margin = 80 // pixels from edge

        windowParams.apply {
            if (isLandscape) {
                // Landscape: position on left side of screen
                x = -(defaultDisplayWidth / 2) + (windowWidth / 2) + margin
                y = 0 // center vertically
            } else {
                // Portrait: center on screen
                x = 0 // center horizontally
                y = -(defaultDisplayHeight / 8) // slightly above center
            }
        }

        val mode = if (isLandscape) "landscape (left side)" else "portrait (center)"
        dlog(TAG, "Orientation-aware positioning: $mode, windowX=${windowParams.x}, windowY=${windowParams.y}, screenSize=${defaultDisplayWidth}x${defaultDisplayHeight}")
    }

    private fun setDefaultPosition() {
        // Use the same left side positioning as default
        setSidebarAwarePosition()
    }
}
