package com.slideindex.app.overlay.quickwheel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class QuickWheelBackdropRegionTest {

    @Test
    fun clampToScreen_circleIsKeptForWindowClipping() {
        // 圆形只靠绘制层窗口裁剪收边；缩半径会遮不住贴边轮盘，所以几何上保持原样。
        val circle = QuickWheelBackdropRegion.Circle(centerX = 0f, centerY = 500f, radiusPx = 300f)

        val clamped = circle.clampToScreen(screenWidthPx = 1080f, screenHeightPx = 1920f)

        assertSame(circle, clamped)
    }

    @Test
    fun clampToScreen_roundedBoxInsideScreenIsUnchanged() {
        val box = QuickWheelBackdropRegion.RoundedBox(
            left = 100f,
            top = 200f,
            right = 900f,
            bottom = 1000f,
            cornerPx = 40f,
        )

        val clamped = box.clampToScreen(screenWidthPx = 1080f, screenHeightPx = 1920f)

        assertEquals(box, clamped)
    }

    @Test
    fun clampToScreen_roundedBoxIsClippedToScreenAndCornerShrinks() {
        val box = QuickWheelBackdropRegion.RoundedBox(
            left = -30f,
            top = -20f,
            right = 1000f,
            bottom = 2000f,
            cornerPx = 800f,
        )

        val clamped = box.clampToScreen(screenWidthPx = 1080f, screenHeightPx = 1920f)
            as QuickWheelBackdropRegion.RoundedBox

        assertEquals(0f, clamped.left, 0.001f)
        assertEquals(0f, clamped.top, 0.001f)
        assertEquals(1000f, clamped.right, 0.001f)
        assertEquals(1920f, clamped.bottom, 0.001f)
        // 圆角不能超过新尺寸短边的一半。
        assertEquals(500f, clamped.cornerPx, 0.001f)
    }

    @Test
    fun clampToScreen_roundedBoxFullyOutsideBecomesNone() {
        val box = QuickWheelBackdropRegion.RoundedBox(
            left = 1200f,
            top = 200f,
            right = 1500f,
            bottom = 400f,
            cornerPx = 20f,
        )

        val clamped = box.clampToScreen(screenWidthPx = 1080f, screenHeightPx = 1920f)

        assertEquals(QuickWheelBackdropRegion.None, clamped)
    }

    @Test
    fun clampToScreen_invalidScreenKeepsOriginalRegion() {
        val box = QuickWheelBackdropRegion.RoundedBox(
            left = -10f,
            top = 100f,
            right = 200f,
            bottom = 300f,
            cornerPx = 20f,
        )

        assertSame(box, box.clampToScreen(Float.NaN, 1920f))
        assertSame(box, box.clampToScreen(1080f, 0f))
    }
}
