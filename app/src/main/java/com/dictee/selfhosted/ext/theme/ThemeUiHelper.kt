package com.dictee.selfhosted.ext.theme

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.roundToInt

object ThemeUiHelper {

    fun dpToPxF(context: Context, dp: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        )
    }

    fun dpToPx(context: Context, dp: Float): Int = dpToPxF(context, dp).roundToInt()

    fun isSystemDark(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    fun createCardDrawable(
        context: Context,
        theme: ThemeConfig,
        elevated: Boolean = false
    ): GradientDrawable {
        val bgHex = if (elevated) theme.colors.surfaceElevated else theme.colors.surface
        val bg = parseColorHex(bgHex, Color.DKGRAY)
        val stroke = parseColorHex(theme.colors.stroke, Color.TRANSPARENT)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPxF(context, theme.geometry.cardCornerRadiusDp)
            setColor(bg)
            setStroke(dpToPx(context, 1f).coerceAtLeast(1), stroke)
        }
    }

    fun createButtonDrawable(
        context: Context,
        theme: ThemeConfig,
        primary: Boolean = true
    ): GradientDrawable {
        val bg = if (primary) {
            parseColorHex(theme.colors.accent, Color.BLUE)
        } else {
            parseColorHex(theme.colors.actionBg, Color.DKGRAY)
        }
        val strokeColor = if (primary) {
            Color.TRANSPARENT
        } else {
            parseColorHex(theme.colors.stroke, Color.TRANSPARENT)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPxF(context, theme.geometry.buttonCornerRadiusDp)
            setColor(bg)
            if (!primary) {
                setStroke(dpToPx(context, 1f).coerceAtLeast(1), strokeColor)
            }
        }
    }

    fun createPillDrawable(
        context: Context,
        bgColor: Int,
        strokeColor: Int? = null,
        strokeWidthDp: Float = 1f
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPxF(context, 999f)
            setColor(bgColor)
            if (strokeColor != null && strokeWidthDp > 0f) {
                setStroke(dpToPx(context, strokeWidthDp).coerceAtLeast(1), strokeColor)
            }
        }
    }

    fun createCircleDrawable(
        context: Context,
        fillColor: Int,
        strokeColor: Int? = null,
        strokeWidthDp: Float = 1.2f
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            if (strokeColor != null && strokeWidthDp > 0f) {
                setStroke(dpToPx(context, strokeWidthDp).coerceAtLeast(1), strokeColor)
            }
        }
    }

    fun createBubbleDrawable(
        context: Context,
        theme: ThemeConfig,
        isRecording: Boolean,
        strokeColorOverride: Int? = null
    ): GradientDrawable {
        val fillHex = if (isRecording) theme.colors.bubbleRecordingBg else theme.colors.bubbleIdleBg
        val strokeHex = if (isRecording) theme.colors.bubbleRecordingStroke else theme.colors.bubbleIdleStroke
        val fill = parseColorHex(fillHex, Color.DKGRAY)
        val stroke = strokeColorOverride ?: parseColorHex(strokeHex, Color.GRAY)
        val strokeWidthPx = dpToPx(context, theme.geometry.bubbleStrokeWidthDp).coerceAtLeast(1)

        return GradientDrawable().apply {
            val radiusDp = theme.geometry.bubbleCornerRadiusDp
            if (radiusDp >= 500f) {
                shape = GradientDrawable.OVAL
            } else {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPxF(context, radiusDp)
            }
            setColor(fill)
            setStroke(strokeWidthPx, stroke)
        }
    }

    fun applyIconTint(imageView: ImageView, color: Int) {
        imageView.imageTintList = ColorStateList.valueOf(color)
    }

    fun applyButtonStyle(button: TextView, theme: ThemeConfig, primary: Boolean) {
        button.background = createButtonDrawable(button.context, theme, primary)
        val textColor = if (primary) {
            parseColorHex(theme.colors.onAccent, Color.WHITE)
        } else {
            parseColorHex(theme.colors.textPrimary, Color.WHITE)
        }
        button.setTextColor(textColor)
    }
}
