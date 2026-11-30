package com.p2parcade.app.emu

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.nio.ByteBuffer

/**
 * Deterministic 60fps 2-player arcade test arena.
 * Uses pure integer fixed-point math so P1 and P2 stay 100% bit-exact in sync
 * across devices when driven by P2PNetplayEngine.
 */
class PrototypeArenaCore : EmulatorCore {

    private var frameCount: Int = 0

    // Fixed-point coordinates in virtual 1000 x 600 arena
    private var p1X = 250
    private var p1Y = 300
    private var p1ActionFrames = 0
    private var p1LastInput = 0

    private var p2X = 750
    private var p2Y = 300
    private var p2ActionFrames = 0
    private var p2LastInput = 0

    private val bgPaint = Paint().apply { color = Color.parseColor("#0B1120") }
    private val gridPaint = Paint().apply {
        color = Color.parseColor("#1E293B")
        strokeWidth = 2f
    }
    private val p1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#38BDF8") }
    private val p2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F43F5E") }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = Color.parseColor("#FACC15")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textSize = 30f
        textAlign = Paint.Align.CENTER
    }

    override fun reset() {
        frameCount = 0
        p1X = 250
        p1Y = 300
        p1ActionFrames = 0
        p1LastInput = 0
        p2X = 750
        p2Y = 300
        p2ActionFrames = 0
        p2LastInput = 0
    }

    override fun stepFrame(p1Input: Int, p2Input: Int, suppressAudio: Boolean) {
        frameCount++
        p1LastInput = p1Input
        p2LastInput = p2Input

        val speed = 6
        if ((p1Input and ArcadeInput.LEFT) != 0) p1X -= speed
        if ((p1Input and ArcadeInput.RIGHT) != 0) p1X += speed
        if ((p1Input and ArcadeInput.UP) != 0) p1Y -= speed
        if ((p1Input and ArcadeInput.DOWN) != 0) p1Y += speed
        p1X = p1X.coerceIn(60, 940)
        p1Y = p1Y.coerceIn(80, 520)

        if ((p1Input and (ArcadeInput.BTN_A or ArcadeInput.BTN_B or ArcadeInput.BTN_C or ArcadeInput.BTN_D)) != 0) {
            p1ActionFrames = 12
        } else if (p1ActionFrames > 0) {
            p1ActionFrames--
        }

        if ((p2Input and ArcadeInput.LEFT) != 0) p2X -= speed
        if ((p2Input and ArcadeInput.RIGHT) != 0) p2X += speed
        if ((p2Input and ArcadeInput.UP) != 0) p2Y -= speed
        if ((p2Input and ArcadeInput.DOWN) != 0) p2Y += speed
        p2X = p2X.coerceIn(60, 940)
        p2Y = p2Y.coerceIn(80, 520)

        if ((p2Input and (ArcadeInput.BTN_A or ArcadeInput.BTN_B or ArcadeInput.BTN_C or ArcadeInput.BTN_D)) != 0) {
            p2ActionFrames = 12
        } else if (p2ActionFrames > 0) {
            p2ActionFrames--
        }
    }

    override fun render(canvas: Canvas, width: Int, height: Int) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val sx = width / 1000f
        val sy = height / 600f

        // Arena grid
        for (gx in 100..900 step 100) {
            canvas.drawLine(gx * sx, 0f, gx * sx, height.toFloat(), gridPaint)
        }
        for (gy in 100..500 step 100) {
            canvas.drawLine(0f, gy * sy, width.toFloat(), gy * sy, gridPaint)
        }

        // Draw P1
        val cx1 = p1X * sx
        val cy1 = p1Y * sy
        val radius = 34f * minOf(sx, sy)
        canvas.drawCircle(cx1, cy1, radius, p1Paint)
        if (p1ActionFrames > 0) {
            canvas.drawCircle(cx1, cy1, radius * (1.4f + (12 - p1ActionFrames) * 0.08f), ringPaint)
        }
        canvas.drawText("P1", cx1, cy1 - radius - 12f, textPaint)

        // Draw P2
        val cx2 = p2X * sx
        val cy2 = p2Y * sy
        canvas.drawCircle(cx2, cy2, radius, p2Paint)
        if (p2ActionFrames > 0) {
            canvas.drawCircle(cx2, cy2, radius * (1.4f + (12 - p2ActionFrames) * 0.08f), ringPaint)
        }
        canvas.drawText("P2", cx2, cy2 - radius - 12f, textPaint)

        // Frame counter & sync status
        canvas.drawText(
            "FRAME #$frameCount  |  P1: 0x${p1LastInput.toString(16)}  P2: 0x${p2LastInput.toString(16)}",
            width / 2f,
            height - 28f,
            textPaint
        )
    }

    override fun saveState(): ByteArray {
        val bb = ByteBuffer.allocate(7 * 4)
        bb.putInt(frameCount)
        bb.putInt(p1X).putInt(p1Y).putInt(p1ActionFrames)
        bb.putInt(p2X).putInt(p2Y).putInt(p2ActionFrames)
        return bb.array()
    }

    override fun loadState(state: ByteArray) {
        if (state.size < 28) return
        val bb = ByteBuffer.wrap(state)
        frameCount = bb.int
        p1X = bb.int
        p1Y = bb.int
        p1ActionFrames = bb.int
        p2X = bb.int
        p2Y = bb.int
        p2ActionFrames = bb.int
    }

    override fun destroy() {
        // No native resources to free in prototype core
    }
}
