package com.noxcrew.sheeplib.test

import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.device.DeviceFeatures
import com.mojang.renderpearl.api.device.DeviceInfo
import com.mojang.renderpearl.api.device.DeviceLimits
import com.mojang.renderpearl.api.device.DeviceType
import com.mojang.renderpearl.api.device.HintsAndWorkarounds
import com.mojang.renderpearl.backend.api.GpuDeviceBackend
import com.mojang.renderpearl.backend.api.RenderPassBackend
import com.mojang.renderpearl.frontend.FrontendRenderPass
import com.noxcrew.sheeplib.dialog.Dialog
import com.noxcrew.sheeplib.dialog.withViewportScissor
import net.minecraft.client.gui.ActiveTextCollector
import net.minecraft.client.gui.navigation.ScreenRectangle
import org.joml.Matrix3x2f
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class DialogBoundsTests {

    @Test
    fun testClampCoordinateWithinViewport() {
        assertEquals(0, Dialog.clampCoordinate(-50, size = 120, viewportSize = 640))
        assertEquals(100, Dialog.clampCoordinate(100, size = 120, viewportSize = 640))
        assertEquals(520, Dialog.clampCoordinate(600, size = 120, viewportSize = 640))

        // Shrinking viewport (e.g. increasing GUI scale from 2 to 4) pulls a right-edge dialog back into bounds.
        assertEquals(200, Dialog.clampCoordinate(520, size = 120, viewportSize = 320))
    }

    @Test
    fun testClampCoordinateRespectsBottomDeadZoneAndOversizedDialogs() {
        // Normal Y clamping with bottom dead zone.
        assertEquals(260, Dialog.clampCoordinate(400, size = 80, viewportSize = 360, endMargin = 20))

        // Dialog wider or taller than viewport must pin to 0, never negative.
        assertEquals(0, Dialog.clampCoordinate(10, size = 200, viewportSize = 160))
        assertEquals(0, Dialog.clampCoordinate(500, size = 200, viewportSize = 160))
        assertEquals(0, Dialog.clampCoordinate(10, size = 160, viewportSize = 120, endMargin = 20))
        assertEquals(0, Dialog.clampCoordinate(10, size = 170, viewportSize = 180, endMargin = 20))

        // Zero or negative viewport sizes must not throw or go negative.
        assertEquals(0, Dialog.clampCoordinate(10, size = 120, viewportSize = 0))
        assertEquals(0, Dialog.clampCoordinate(10, size = 120, viewportSize = -10))
    }

    @Test
    fun testWithViewportScissorMaintainsBalancedStack() {
        var depth = 0
        var lastPushed: ScreenRectangle? = null
        var executed = false

        withViewportScissor(
            guiWidth = 320,
            guiHeight = 180,
            pushIdentityScissor = { w, h ->
                depth++
                lastPushed = ScreenRectangle(0, 0, w, h)
            },
            popScissor = { depth-- },
        ) {
            executed = true
            assertEquals(1, depth)
        }

        assertTrue(executed)
        assertEquals(0, depth)
        assertEquals(ScreenRectangle(0, 0, 320, 180), lastPushed)

        // Exception inside block still pops scissor cleanly.
        assertFailsWith<IllegalStateException> {
            withViewportScissor(
                guiWidth = 320,
                guiHeight = 180,
                pushIdentityScissor = { _, _ -> depth++ },
                popScissor = { depth-- },
            ) {
                withViewportScissor(
                    guiWidth = 320,
                    guiHeight = 180,
                    pushIdentityScissor = { _, _ -> depth++ },
                    popScissor = { depth-- },
                ) {
                    assertEquals(2, depth)
                    throw IllegalStateException("boom")
                }
            }
        }
        assertEquals(0, depth)

        // Non-positive viewport skips rendering without pushing or popping scissor.
        var ranDegenerate = false
        withViewportScissor(
            guiWidth = 0,
            guiHeight = 180,
            pushIdentityScissor = { _, _ -> depth++ },
            popScissor = { depth-- },
        ) {
            ranDegenerate = true
        }
        withViewportScissor(
            guiWidth = 320,
            guiHeight = 0,
            pushIdentityScissor = { _, _ -> depth++ },
            popScissor = { depth-- },
        ) {
            ranDegenerate = true
        }
        assertEquals(false, ranDegenerate)
        assertEquals(0, depth)
    }

    @Test
    fun testViewportScissorPreventsInvalidRenderPearlScissor() {
        val framebufferSizes = listOf(1280 to 720, 854 to 480, 640 to 480, 321 to 241)
        val scales = listOf(1, 2, 3, 4, 6)

        for ((fbWidth, fbHeight) in framebufferSizes) {
            for (guiScale in scales) {
                val guiWidth = ceil(fbWidth.toDouble() / guiScale).toInt()
                val guiHeight = ceil(fbHeight.toDouble() / guiScale).toInt()
                val viewport = ScreenRectangle(0, 0, guiWidth, guiHeight)
                val params = ActiveTextCollector.Parameters(Matrix3x2f(), 1.0f, viewport)
                val renderPass = createRenderPass(fbWidth, fbHeight)

                // Test completely off-screen (right, bottom, left, top), straddling every edge,
                // in-bounds, and zero/negative-size widget rectangles.
                val widgetRects = listOf(
                    intArrayOf(523, 617, 30, 51),                        // Issue #51 off-right
                    intArrayOf(4, 104, guiHeight + 5, guiHeight + 26),   // off-bottom
                    intArrayOf(-80, -10, 10, 31),                        // off-left
                    intArrayOf(10, 100, -40, -10),                       // off-top
                    intArrayOf(guiWidth - 5, guiWidth + 50, 10, 31),     // straddling right edge
                    intArrayOf(10, 100, guiHeight - 5, guiHeight + 20),  // straddling bottom edge
                    intArrayOf(-20, 30, -10, 20),                        // straddling top-left corner
                    intArrayOf(10, 10, 10, 30),                          // zero width
                    intArrayOf(13, 11, 10, 30),                          // negative width
                    intArrayOf(10, 80, 20, 20),                          // zero height
                    intArrayOf(10, 80, 25, 20),                          // negative height
                    intArrayOf(0, guiWidth, 0, guiHeight),               // exact full viewport
                )

                for (r in widgetRects) {
                    val scissor = params.withScissor(r[0], r[1], r[2], r[3]).scissor()
                    val textBounds = ScreenRectangle(r[0], r[2], max(1, r[1] - r[0]), max(1, r[3] - r[2]))
                    val clippedBounds = scissor?.intersection(textBounds)

                    if (scissor == ScreenRectangle.empty()) {
                        // GuiRenderState skips elements whose scissor intersection is null.
                        assertNull(clippedBounds)
                    } else if (scissor != null && clippedBounds != null) {
                        // Exact GuiRenderer.enableScissor pixel math must pass FrontendRenderPass validation.
                        val left = (scissor.left() * guiScale).toDouble()
                        val top = (scissor.top() * guiScale).toDouble()
                        val right = min(scissor.right() * guiScale, fbWidth).toDouble()
                        val bottom = min(scissor.bottom() * guiScale, fbHeight).toDouble()
                        renderPass.enableScissor(
                            left.toInt(),
                            fbHeight - bottom.toInt(),
                            max(0, (right - left).toInt()),
                            max(0, (bottom - top).toInt()),
                        )
                    }
                }
            }
        }
    }

    private fun createRenderPass(fbWidth: Int, fbHeight: Int): FrontendRenderPass {
        val backend = Proxy.newProxyInstance(
            RenderPassBackend::class.java.classLoader,
            arrayOf(RenderPassBackend::class.java),
        ) { _, _, _ -> null } as RenderPassBackend
        val deviceInfo = DeviceInfo(
            "test",
            "test",
            "test",
            false,
            "test",
            1.0f,
            DeviceLimits(1, 256, 4096, 1024L * 1024L, 1, 1, 1),
            DeviceFeatures(false, false, false, false, false, false, false, false),
            emptySet(),
            HintsAndWorkarounds(false, false, false, false),
            DeviceType.OTHER,
        )
        val device = Proxy.newProxyInstance(
            GpuDeviceBackend::class.java.classLoader,
            arrayOf(GpuDeviceBackend::class.java),
        ) { _, method, _ -> if (method.name == "getDeviceInfo") deviceInfo else null } as GpuDeviceBackend
        return FrontendRenderPass(
            backend,
            device,
            emptyList(),
            false,
            {},
            RenderPass.RenderArea(0, 0, fbWidth, fbHeight),
        )
    }
}
