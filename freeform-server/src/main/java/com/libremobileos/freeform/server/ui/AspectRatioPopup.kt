package com.libremobileos.freeform.server.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Slog
import android.util.TypedValue
import android.view.Display
import android.view.DisplayInfo
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Material 3 Expressive aspect ratio selector. The container and rows use rounded tonal surfaces,
 * dynamic system colors, a fixed header and a scrollable preset list.
 */
class AspectRatioPopup(
    private val owner: FreeformWindow,
    private val anchor: View
) {
    companion object {
        private const val TAG = "LMOFreeform/AspectRatioPopup"
        private const val TITLE = "Window Aspect Ratio"
        private const val SUBTITLE = "Choose your preferred window proportions."
        private const val POPUP_MAX_WIDTH_DP = 320f
        private const val POPUP_MARGIN_DP = 16f
        private const val POPUP_SHADOW_PADDING_DP = 8f
    }

    private val context: Context = owner.context
    private val density = context.resources.displayMetrics.density
    private val colors = MaterialColors(context)
    private val rows = mutableListOf<Row>()
    private val popup = PopupWindow(context)
    private var popupRoot: FrameLayout? = null
    private var popupCard: LinearLayout? = null
    private var popupHeader: LinearLayout? = null
    private var popupDivider: View? = null
    private var popupScrollView: ScrollView? = null
    private var popupListView: LinearLayout? = null
    private var popupX = 0
    private var popupY = 0
    private var selectedMode = owner.aspectRatioMode
    private var selectedRow: View? = null
    private var dismissCallback: (() -> Unit)? = null
    private val anchorLayoutListener = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (popup.isShowing &&
            (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom)
        ) {
            layoutPopup(reposition = true)
        }
    }

    fun setOnDismissListener(callback: () -> Unit) {
        dismissCallback = callback
    }

    fun isShowing(): Boolean = popup.isShowing

    fun dismiss() {
        if (popup.isShowing) popup.dismiss()
    }

    fun show() {
        if (popup.isShowing) return

        val margin = dp(POPUP_MARGIN_DP)
        val shadowPadding = dp(POPUP_SHADOW_PADDING_DP)
        val initialWidth = minOf(
            dp(POPUP_MAX_WIDTH_DP),
            (context.resources.displayMetrics.widthPixels - margin * 2).coerceAtLeast(1)
        )
        val cardWidth = (initialWidth - shadowPadding * 2).coerceAtLeast(1)
        val cardPaddingStartEnd = dp(20f)
        val cardPaddingTop = dp(20f)
        val cardPaddingBottom = dp(12f)

        val root = FrameLayout(context).apply {
            setPadding(shadowPadding, shadowPadding, shadowPadding, shadowPadding)
            setBackgroundColor(Color.TRANSPARENT)
            clipToOutline = false
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colors.surfaceContainerHigh, dp(28f).toFloat())
            elevation = dp(10f).toFloat()
            setPadding(
                cardPaddingStartEnd,
                cardPaddingTop,
                cardPaddingStartEnd,
                cardPaddingBottom
            )
        }
        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val header = buildHeader((cardWidth - cardPaddingStartEnd * 2).coerceAtLeast(1))
        card.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val divider = View(context).apply {
            setBackgroundColor(withAlpha(colors.outline, 0x33))
        }
        card.addView(
            divider,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1f)
            ).apply {
                topMargin = dp(12f)
                bottomMargin = dp(6f)
            }
        )

        val scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isFillViewport = false
            clipToPadding = false
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(4f))
        }
        AspectRatioMode.values().forEach { mode ->
            val row = buildRow(mode)
            list.addView(
                row.container,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(2f)
                }
            )
            rows += row
            if (mode == selectedMode) selectedRow = row.container
        }
        scrollView.addView(
            list,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            scrollView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        )
        updateSelection(selectedMode, animate = false)

        popupRoot = root
        popupCard = card
        popupHeader = header
        popupDivider = divider
        popupScrollView = scrollView
        popupListView = list

        popup.apply {
            contentView = root
            width = initialWidth
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            isFocusable = true
            isOutsideTouchable = true
            isClippingEnabled = true
            animationStyle = android.R.style.Animation_Dialog
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setOnDismissListener {
                anchor.removeOnLayoutChangeListener(anchorLayoutListener)
                dismissCallback?.invoke()
            }
        }

        layoutPopup(reposition = false)
        anchor.addOnLayoutChangeListener(anchorLayoutListener)

        runCatching {
            popup.showAtLocation(anchor, Gravity.TOP or Gravity.START, popupX, popupY)
            scrollView.post {
                val row = selectedRow ?: return@post
                val rect = Rect(0, 0, row.width, row.height)
                row.requestRectangleOnScreen(rect, false)
            }
        }.onFailure {
            anchor.removeOnLayoutChangeListener(anchorLayoutListener)
            Slog.e(TAG, "failed to show aspect ratio popup: $it")
            dismissCallback?.invoke()
        }
    }

    fun onConfigurationChanged() {
        if (!popup.isShowing) return
        val scrollY = popupScrollView?.scrollY ?: 0
        popupRoot?.post {
            if (!popup.isShowing) return@post
            layoutPopup(reposition = true)
            popupScrollView?.scrollTo(0, scrollY)
        }
    }

    private fun layoutPopup(reposition: Boolean) {
        val root = popupRoot ?: return
        val card = popupCard ?: return
        val header = popupHeader ?: return
        val scrollView = popupScrollView ?: return
        val list = popupListView ?: return

        val frame = availableScreenFrame()
        val margin = dp(POPUP_MARGIN_DP)
        val shadowPadding = dp(POPUP_SHADOW_PADDING_DP)
        val width = minOf(
            dp(POPUP_MAX_WIDTH_DP),
            (frame.width() - margin * 2).coerceAtLeast(1)
        )
        val cardWidth = (width - shadowPadding * 2).coerceAtLeast(1)
        val maxPopupHeight = (frame.height() - margin * 2).coerceAtLeast(1)
        val cardMaxHeight = (maxPopupHeight - shadowPadding * 2).coerceAtLeast(1)
        val cardContentWidth =
            (cardWidth - card.paddingLeft - card.paddingRight).coerceAtLeast(1)

        root.setPadding(shadowPadding, shadowPadding, shadowPadding, shadowPadding)
        (card.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.width = cardWidth
        }

        header.measure(
            View.MeasureSpec.makeMeasureSpec(cardContentWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val dividerParams = popupDivider?.layoutParams as? LinearLayout.LayoutParams
        val dividerBlockHeight = if (dividerParams != null) {
            dividerParams.height + dividerParams.topMargin + dividerParams.bottomMargin + dp(6f)
        } else {
            dp(1f) + dp(12f) + dp(6f) + dp(6f)
        }
        val fixedHeight =
            card.paddingTop + card.paddingBottom + header.measuredHeight + dividerBlockHeight
        val maxScrollHeight = (cardMaxHeight - fixedHeight).coerceAtLeast(1)

        list.measure(
            View.MeasureSpec.makeMeasureSpec(cardContentWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val scrollHeight = minOf(list.measuredHeight, maxScrollHeight).coerceAtLeast(1)
        scrollView.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            scrollHeight
        ).apply {
            topMargin = dp(6f)
        }

        val cardHeight = (fixedHeight + scrollHeight)
            .coerceAtMost(cardMaxHeight)
            .coerceAtLeast(1)
        (card.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.width = cardWidth
            it.height = cardHeight
        }
        val height = cardHeight + shadowPadding * 2
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val gap = dp(6f)
        val minX = frame.left + margin
        val maxX = (frame.right - margin - width).coerceAtLeast(minX)
        val x = location[0].coerceIn(minX, maxX)
        val belowY = location[1] + anchor.height + gap
        val aboveY = location[1] - height - gap
        val minY = frame.top + margin
        val maxY = (frame.bottom - margin - height).coerceAtLeast(minY)
        val y = when {
            belowY + height <= frame.bottom - margin -> belowY
            aboveY >= frame.top + margin -> aboveY
            else -> belowY.coerceIn(minY, maxY)
        }

        popupX = x
        popupY = y
        popup.width = width
        popup.height = height
        if (reposition && popup.isShowing) {
            popup.update(x, y, width, height)
        }
    }

    private fun availableScreenFrame(): Rect {
        val frame = Rect()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val windowManager =
                    context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val metrics = windowManager.currentWindowMetrics
                val bounds = metrics.bounds
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                frame.set(
                    bounds.left + insets.left,
                    bounds.top + insets.top,
                    bounds.right - insets.right,
                    bounds.bottom - insets.bottom
                )
            }.onFailure {
                Slog.w(TAG, "failed to read window metrics: $it")
            }
        }
        if (frame.width() <= 0 || frame.height() <= 0) {
            val displayInfo = DisplayInfo()
            val displayManager =
                context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val hasDisplayInfo = displayManager
                ?.getDisplay(Display.DEFAULT_DISPLAY)
                ?.let { runCatching { it.getDisplayInfo(displayInfo) }.isSuccess }
                ?: false
            if (hasDisplayInfo && displayInfo.appWidth > 0 && displayInfo.appHeight > 0) {
                frame.set(0, 0, displayInfo.appWidth, displayInfo.appHeight)
            }
        }
        if (frame.width() <= 0 || frame.height() <= 0) {
            anchor.getWindowVisibleDisplayFrame(frame)
        }
        if (frame.width() <= 0 || frame.height() <= 0) {
            frame.set(
                0,
                0,
                context.resources.displayMetrics.widthPixels,
                context.resources.displayMetrics.heightPixels
            )
        }
        return frame
    }

    private fun buildHeader(width: Int): LinearLayout {
        val title = TextView(context).apply {
            text = TITLE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(colors.onSurface)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
        }
        val subtitle = TextView(context).apply {
            text = SUBTITLE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(colors.onSurfaceVariant)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            includeFontPadding = false
            setLineSpacing(0f, 1.15f)
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title, LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(
                subtitle,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(4f)
                }
            )
        }
        header.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return header
    }

    private fun buildRow(mode: AspectRatioMode): Row {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            isClickable = true
            isFocusable = true
            background = rounded(Color.TRANSPARENT, dp(18f).toFloat())
            foreground = rowRipple()
        }
        val previewBox = FrameLayout(context)
        val preview = View(context)
        val previewSize = AspectRatioCalculator.previewSize(
            mode,
            owner.intendedWindowPortrait(),
            dp(42f),
            dp(30f)
        )
        val previewWidth = previewSize?.width ?: dp(32f)
        val previewHeight = previewSize?.height ?: dp(21f)
        previewBox.addView(
            preview,
            FrameLayout.LayoutParams(previewWidth, previewHeight, Gravity.CENTER)
        )
        row.addView(previewBox, LinearLayout.LayoutParams(dp(52f), dp(32f)))

        val label = TextView(context).apply {
            text = mode.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            maxLines = 1
        }
        row.addView(
            label,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12f)
                marginEnd = dp(8f)
            }
        )

        val indicator = View(context).apply {
            background = rounded(colors.primary, dp(5f).toFloat())
            alpha = 0f
        }
        row.addView(indicator, LinearLayout.LayoutParams(dp(10f), dp(10f)))

        val holder = Row(mode, row, label, preview, indicator)
        row.setOnClickListener {
            select(mode, holder)
        }
        return holder
    }

    private fun select(mode: AspectRatioMode, row: Row) {
        if (mode == selectedMode) {
            dismiss()
            return
        }
        selectedMode = mode
        selectedRow = row.container
        updateSelection(mode, animate = true)
        owner.applyAspectRatioMode(mode)
        row.container.postDelayed({ dismiss() }, 120L)
    }

    private fun updateSelection(mode: AspectRatioMode, animate: Boolean) {
        rows.forEach { row ->
            val selected = row.mode == mode
            row.container.background = rounded(
                if (selected) colors.selectedContainer else Color.TRANSPARENT,
                dp(18f).toFloat()
            )
            row.label.setTextColor(
                if (selected) colors.onSelectedContainer else colors.onSurface
            )
            val previewColor = if (selected) {
                colors.onSelectedContainer
            } else {
                withAlpha(colors.onSurfaceVariant, 0xB3)
            }
            row.preview.background = previewDrawable(row.mode, previewColor)
            if (selected) {
                row.indicator.visibility = View.VISIBLE
                if (animate) {
                    row.indicator.scaleX = 0.4f
                    row.indicator.scaleY = 0.4f
                    row.indicator.alpha = 0f
                    row.indicator.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(160L)
                        .start()
                } else {
                    row.indicator.scaleX = 1f
                    row.indicator.scaleY = 1f
                    row.indicator.alpha = 1f
                }
            } else {
                row.indicator.animate().cancel()
                row.indicator.alpha = 0f
            }
        }
    }

    private fun previewDrawable(mode: AspectRatioMode, color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(4f).toFloat()
            if (!mode.isPreset) {
                setColor(withAlpha(color, if (mode == AspectRatioMode.FREE) 0x00 else 0x66))
                setStroke(
                    dp(1.5f).toInt().coerceAtLeast(1),
                    color,
                    if (mode == AspectRatioMode.FREE) dp(2f).toFloat() else 0f,
                    if (mode == AspectRatioMode.FREE) dp(2f).toFloat() else 0f
                )
            } else {
                setColor(color)
            }
        }
    }

    private fun rowRipple(): RippleDrawable {
        val mask = rounded(Color.WHITE, dp(18f).toFloat())
        return RippleDrawable(
            ColorStateList.valueOf(withAlpha(colors.primary, 0x24)),
            null,
            mask
        )
    }

    private fun rounded(color: Int, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(color)
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()

    private data class Row(
        val mode: AspectRatioMode,
        val container: LinearLayout,
        val label: TextView,
        val preview: View,
        val indicator: View
    )

    private class MaterialColors(context: Context) {
        val surfaceContainerHigh: Int
        val primary: Int
        val onSurface: Int
        val onSurfaceVariant: Int
        val outline: Int
        val selectedContainer: Int
        val onSelectedContainer: Int

        init {
            val dark = (context.resources.configuration.uiMode and
                    Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            surfaceContainerHigh = if (dark) {
                color(context, "system_neutral1_700", "#2B2930")
            } else {
                color(context, "system_neutral1_200", "#ECE6F0")
            }
            primary = if (dark) {
                color(context, "system_accent1_200", "#D0BCFF")
            } else {
                color(context, "system_accent1_600", "#6750A4")
            }
            onSurface = if (dark) {
                color(context, "system_neutral1_100", "#E6E1E5")
            } else {
                color(context, "system_neutral1_900", "#1D1B20")
            }
            onSurfaceVariant = if (dark) {
                color(context, "system_neutral2_300", "#CAC4D0")
            } else {
                color(context, "system_neutral2_700", "#49454F")
            }
            outline = if (dark) {
                color(context, "system_neutral2_600", "#938F99")
            } else {
                color(context, "system_neutral2_500", "#79747E")
            }
            selectedContainer = if (dark) {
                color(context, "system_accent1_700", "#4F378B")
            } else {
                color(context, "system_accent1_100", "#EADDFF")
            }
            onSelectedContainer = if (dark) {
                color(context, "system_accent1_100", "#EADDFF")
            } else {
                color(context, "system_accent1_900", "#21005D")
            }
        }

        private fun color(context: Context, name: String, fallback: String): Int {
            val id = context.resources.getIdentifier(name, "color", "android")
            return if (id != 0) context.getColor(id) else Color.parseColor(fallback)
        }
    }
}
