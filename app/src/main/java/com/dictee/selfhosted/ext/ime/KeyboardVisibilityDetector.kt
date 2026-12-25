package com.dictee.selfhosted.ext.ime

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityWindowInfo

data class KeyboardState(
    val isVisible: Boolean,
    val packageName: String?,
    val topY: Int,
    val heightPx: Int
)

object KeyboardVisibilityDetector {

    const val GBOARD_PACKAGE = "com.google.android.inputmethod.latin"
    private const val MIN_KEYBOARD_HEIGHT_RATIO = 0.12f

    fun detect(
        windows: List<AccessibilityWindowInfo>?,
        screenHeightPx: Int,
        onlyGboard: Boolean
    ): KeyboardState {
        if (windows.isNullOrEmpty() || screenHeightPx <= 0) {
            return KeyboardState(
                isVisible = false,
                packageName = null,
                topY = screenHeightPx.coerceAtLeast(0),
                heightPx = 0
            )
        }

        val minHeightPx = (screenHeightPx * MIN_KEYBOARD_HEIGHT_RATIO).toInt()
        val rect = Rect()
        var bestMatch: KeyboardState? = null
        var fallbackPackage: String? = null

        for (window in windows) {
            if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue

            window.getBoundsInScreen(rect)
            val height = rect.height()
            if (height < minHeightPx) continue

            val packageName = readPackageNameSafely(window)
            if (packageName != null) {
                fallbackPackage = packageName
            }

            val allowed = if (onlyGboard) {
                packageName == GBOARD_PACKAGE
            } else {
                true
            }
            if (!allowed) continue

            val candidate = KeyboardState(
                isVisible = true,
                packageName = packageName,
                topY = rect.top,
                heightPx = height
            )
            if (bestMatch == null || candidate.heightPx > bestMatch.heightPx) {
                bestMatch = candidate
            }
        }

        return bestMatch ?: KeyboardState(
            isVisible = false,
            packageName = fallbackPackage,
            topY = screenHeightPx,
            heightPx = 0
        )
    }

    @Suppress("DEPRECATION")
    private fun readPackageNameSafely(window: AccessibilityWindowInfo): String? {
        val root = try {
            window.root
        } catch (_: Throwable) {
            return null
        } ?: return null

        return try {
            root.packageName?.toString()
        } catch (_: Throwable) {
            null
        } finally {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                try {
                    root.recycle()
                } catch (_: Throwable) {
                    // Ignore recycle errors from recycled nodes.
                }
            }
        }
    }
}
