package com.libremobileos.freeform.server.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Keeps the original resize listener byte-for-byte in charge of Original / Auto. Only explicit
 * preset and Free modes use the optional constraint layer.
 */
class AspectRatioScaleTouchDispatcher(
    private val window: FreeformWindow,
    isRight: Boolean = true
) : View.OnTouchListener {
    private val original = ScaleTouchListener(window, isRight)
    private val constrained = AspectRatioScaleTouchListener(window, isRight, original)

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        return if (window.aspectRatioMode == AspectRatioMode.ORIGINAL) {
            original.onTouch(v, event)
        } else {
            constrained.onTouch(v, event)
        }
    }
}

/**
 * Optional resize layer for Free and explicit ratio presets. The final ACTION_UP is delegated to
 * the original listener so the original commit path (config update, virtual display resize and
 * veil handling) is reused exactly.
 */
class AspectRatioScaleTouchListener(
    private val window: FreeformWindow,
    private val isRight: Boolean,
    private val original: ScaleTouchListener
) : View.OnTouchListener {
    private var startX = 0.0f
    private var startY = 0.0f
    private var widthDriven = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        val rootView = window.freeformRootView ?: return true
        val veilView = window.veilView ?: return true

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                window.cancelAspectRatioResizeForManualGesture()
                startX = event.rawX
                startY = event.rawY
                widthDriven = true
                rootView.visibility = View.INVISIBLE
                veilView.visibility = View.VISIBLE
            }
            MotionEvent.ACTION_MOVE -> {
                val xDelta = if (isRight) (event.rawX - startX) else (startX - event.rawX)
                val yDelta = event.rawY - startY
                widthDriven = abs(xDelta) >= abs(yDelta)
                val currentWidth = rootView.layoutParams?.width ?: rootView.width
                val currentHeight = rootView.layoutParams?.height ?: rootView.height
                val proposedWidth = max(
                    AspectRatioCalculator.MIN_DIMENSION,
                    (currentWidth + xDelta).roundToInt()
                )
                val proposedHeight = max(
                    AspectRatioCalculator.MIN_DIMENSION,
                    (currentHeight + yDelta).roundToInt()
                )

                val size = if (window.aspectRatioMode == AspectRatioMode.FREE) {
                    WindowSize(proposedWidth, proposedHeight)
                } else {
                    AspectRatioCalculator.fromResize(
                        window.aspectRatioMode,
                        window.intendedWindowPortrait(),
                        proposedWidth,
                        proposedHeight,
                        widthDriven,
                        window.presetBounds()
                    )
                }
                if (size != null) {
                    rootView.layoutParams = rootView.layoutParams.apply {
                        width = size.width
                        height = size.height
                    }
                }
                startX = event.rawX
                startY = event.rawY
            }
            MotionEvent.ACTION_UP -> {
                if (window.aspectRatioMode.isPreset) {
                    val size = AspectRatioCalculator.fromResize(
                        window.aspectRatioMode,
                        window.intendedWindowPortrait(),
                        rootView.layoutParams.width,
                        rootView.layoutParams.height,
                        widthDriven,
                        window.presetBounds()
                    )
                    if (size != null) {
                        rootView.layoutParams = rootView.layoutParams.apply {
                            width = size.width
                            height = size.height
                        }
                    }
                }
                val handled = original.onTouch(v, event)
                if (window.aspectRatioMode.isPreset) {
                    window.onAspectRatioResizeCommitted()
                    window.keepPresetWindowInBounds()
                }
                handled
            }
        }
        return true
    }
}
