package io.github.sarrdai.familysupport

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.Button
import androidx.core.graphics.withTranslation

/** Button that centers its start icon together with the text; the platform pins the icon to the edge. */
@SuppressLint("AppCompatCustomView") // The app does without AppCompat to stay small.
class IconButton(context: Context, attributes: AttributeSet) : Button(context, attributes) {
    init {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
    }

    override fun onDraw(canvas: Canvas) {
        val textWidth = layout?.let { l -> (0 until l.lineCount).maxOfOrNull(l::getLineWidth) } ?: 0f
        val free = width - compoundPaddingLeft - compoundPaddingRight - textWidth
        val shift = (free / 2).coerceAtLeast(0f)
        canvas.withTranslation(x = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) -shift else shift) { super.onDraw(this) }
    }
}
