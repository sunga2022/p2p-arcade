package com.p2parcade.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.SurfaceView
import com.p2parcade.app.emu.EmulatorCore

class ArcadeCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SurfaceView(context, attrs) {

    fun drawFrame(core: EmulatorCore) {
        if (!holder.surface.isValid) return
        val canvas = holder.lockCanvas() ?: return
        try {
            core.render(canvas, width, height)
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }
}
