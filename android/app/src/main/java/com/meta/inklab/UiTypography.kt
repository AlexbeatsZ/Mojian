package com.meta.inklab

import android.util.TypedValue
import android.widget.TextView
import androidx.annotation.DimenRes

/** Use the resource dimension so Android applies the current font scale. */
internal fun TextView.setUiTextSize(@DimenRes role: Int) {
    setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(role))
}
