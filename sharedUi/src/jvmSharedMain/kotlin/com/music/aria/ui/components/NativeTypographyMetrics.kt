package com.music.aria.ui.components

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Shared Android visual text roles. 7.1.0 build 1635 declares medium 510,
 * semibold 590 and a size-dependent normal tracking curve. Aria keeps its
 * existing static Display faces: the curve and relative leading are an explicit
 * visual adaptation, not a claim to use the original variable Android UI face.
 */
object NativeTypographyMetrics {
    val medium = FontWeight(510)
    val semibold = FontWeight(590)
    private val sizes = intArrayOf(6, 9, 10, 11, 12, 13, 14, 15, 16, 17, 20, 22, 24, 28, 32, 36, 50, 64, 80, 100, 138)
    private val units = intArrayOf(82, 38, 24, 12, 0, -12, -22, -32, -40, -52, -46, -24, 6, 28, 26, 21, 14, 7, 0, 0, 0)

    fun trackingEm(sizeSp: Float): Float {
        if (!sizeSp.isFinite()) return 0f
        if (sizeSp <= sizes.first()) return units.first()/2048f
        if (sizeSp >= sizes.last()) return units.last()/2048f
        val high = sizes.indexOfFirst { it >= sizeSp }
        val low = high-1
        val fraction = (sizeSp-sizes[low])/(sizes[high]-sizes[low])
        return (units[low]+(units[high]-units[low])*fraction)/2048f
    }

    // Relative leading keeps explicit larger/smaller copies and fontScale
    // from inheriting an absolute line box sized for another role.
    val leading = 1.22.em

    fun style(sizeSp: Int, weight: FontWeight): TextStyle = TextStyle(
        fontSize=sizeSp.sp, fontWeight=weight, fontSynthesis=FontSynthesis.None,
        letterSpacing=trackingEm(sizeSp.toFloat()).em, lineHeight=leading,
    )

    fun resize(base: TextStyle, sizeSp: Int, weight: FontWeight = base.fontWeight ?: FontWeight.Normal): TextStyle =
        base.copy(fontSize=sizeSp.sp,fontWeight=weight,
            letterSpacing=trackingEm(sizeSp.toFloat()).em,lineHeight=leading)
}
