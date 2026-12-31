package com.wuming.android.tv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.Gravity
import android.view.View
import androidx.media3.common.Player
import com.github.catvod.utils.Prefers
import com.google.android.material.color.MaterialColors
import com.wuming.android.tv.R
import kotlin.math.roundToInt

/** A passive, left-anchored indicator independent of the seek controls and info row. */
object PlaybackProgressLine {
    private const val HEIGHT_STEP = "leanback_playback_progress_percent"
    private const val LEGACY_ENABLED = "leanback_playback_progress_line"
    private const val LAST_HEIGHT = "leanback_playback_progress_last_height"
    private const val DEFAULT_STEP = 2
    private const val MAX_STEP = 5
    private const val OPACITY_INDEX = "leanback_playback_progress_opacity_index"
    private const val OPACITY_COUNT = 10

    private const val COLOR_INDEX = "leanback_playback_progress_color_index"
    private const val MATRIX_INDEX = 8

    private const val FULL_LEVEL = 10_000 // Android ClipDrawable level at full width.

    // The first eight choices match progress_bar_colors. Preserve indices across updates.
    private val colorLabels = intArrayOf(
        R.string.progress_white, R.string.progress_red, R.string.progress_orange, R.string.progress_yellow,
        R.string.progress_green, R.string.progress_cyan, R.string.progress_blue, R.string.progress_purple,
        R.string.progress_rgb_matrix,
    )

    @JvmStatic var colorIndex: Int
        get() = validColorIndex(Prefers.getInt(COLOR_INDEX, MATRIX_INDEX))
        set(value) = Prefers.put(COLOR_INDEX, validColorIndex(value))

    internal fun validColorIndex(index: Int): Int = if (index in colorLabels.indices) index else MATRIX_INDEX

    private fun palette(context: Context): IntArray = context.resources.getIntArray(R.array.progress_bar_colors)

    private fun isMatrix(index: Int): Boolean = index == MATRIX_INDEX

    internal fun matrixTile(rgb: IntArray): IntArray = IntArray(9) { pixel ->
        val x = pixel % 3
        val y = pixel / 3
        rgb[(x + y) % 3]
    }

    private fun matrixDrawable(context: Context): BitmapDrawable {
        val resources = context.resources
        val tile = matrixTile(resources.getIntArray(R.array.progress_matrix_channels))
        val bitmap = Bitmap.createBitmap(tile, 3, 3, Bitmap.Config.ARGB_8888)
        bitmap.density = resources.displayMetrics.densityDpi
        return BitmapDrawable(resources, bitmap).apply { setFilterBitmap(false) }
    }

    @JvmStatic fun applyAppearance(line: View) {
        val index = colorIndex
        val fill = if (isMatrix(index)) {
            matrixDrawable(line.context).apply { setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
        } else {
            ColorDrawable(palette(line.context)[index])
        }
        // Clip the original pixels. Scaling the view would move and blend the three channels.
        line.background = ClipDrawable(fill, Gravity.LEFT, ClipDrawable.HORIZONTAL)
        line.alpha = alpha(opacityIndex)
    }

    @JvmStatic fun colorChoices(context: Context): Array<CharSequence> {
        val colors = palette(context)
        val size = context.resources.getDimensionPixelSize(R.dimen.vs_14)
        val stroke = context.resources.getDimensionPixelSize(R.dimen.vs_1)
        val outline = MaterialColors.getColor(context, R.attr.appOnBackground, "Progress color")
        return Array(colorLabels.size) { index ->
            val swatch = if (isMatrix(index)) matrixDrawable(context) else GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(colors[index])
                setStroke(stroke, outline)
            }
            swatch.setBounds(0, 0, size, size)
            SpannableString("   " + context.getString(colorLabels[index])).apply {
                setSpan(ImageSpan(swatch, ImageSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    // Keep the saved choice index. Zero is Off, and each step now represents 0.1% of screen height.
    @JvmStatic var heightStep: Int
        get() = Prefers.getInt(HEIGHT_STEP, if (Prefers.getBoolean(LEGACY_ENABLED, true)) DEFAULT_STEP else 0)
            .coerceIn(0, MAX_STEP)
        set(value) {
            val step = value.coerceIn(0, MAX_STEP)
            if (step == 0) heightStep.takeIf { it > 0 }?.let { Prefers.put(LAST_HEIGHT, it) }
            Prefers.put(HEIGHT_STEP, step)
        }

    internal fun toggledHeight(current: Int, last: Int): Int =
        if (current > 0) 0 else last.takeIf { it in 1..MAX_STEP } ?: DEFAULT_STEP

    @JvmStatic fun toggle() {
        heightStep = toggledHeight(heightStep, Prefers.getInt(LAST_HEIGHT, DEFAULT_STEP))
    }

    @JvmStatic fun heightChoices(off: String): Array<String> =
        Array(MAX_STEP + 1) { if (it == 0) off else "0.$it%" }

    // The first choice is 10%. Off is handled separately by the height setting.
    @JvmStatic var opacityIndex: Int
        get() = Prefers.getInt(OPACITY_INDEX, OPACITY_COUNT - 1).coerceIn(0, OPACITY_COUNT - 1)
        set(value) = Prefers.put(OPACITY_INDEX, value.coerceIn(0, OPACITY_COUNT - 1))

    private fun opacityPercent(index: Int): Int = (index + 1) * 100 / OPACITY_COUNT

    @JvmStatic fun opacityChoices(): Array<String> =
        Array(OPACITY_COUNT) { "${opacityPercent(it)}%" }

    @JvmStatic fun alpha(index: Int): Float = opacityPercent(index) / 100f

    // Each 0.1% step adds at least one physical pixel, even on a 720p display.
    internal fun pixels(screenHeight: Int, step: Int): Int =
        if (screenHeight <= 0) 0 else (screenHeight * step / 1000f).roundToInt().coerceAtLeast(step)

    internal fun level(position: Long, duration: Long): Int =
        if (duration <= 0) 0 else (position.coerceIn(0, duration).toDouble() * FULL_LEVEL / duration).roundToInt()

    @JvmStatic fun render(line: View, player: Player?, step: Int) {
        val bar = line.background ?: return
        if (step == 0 || player == null || player.playbackState == Player.STATE_IDLE || player.isCurrentMediaItemLive) {
            bar.level = 0
            return
        }
        val height = pixels(line.rootView.height, step)
        val params = line.layoutParams
        if (params.height != height) {
            params.height = height
            line.layoutParams = params
        }
        bar.level = level(player.currentPosition, player.duration)
    }
}
