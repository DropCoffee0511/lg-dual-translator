package com.dualtranslator.app.core

class ZoomTransform(
    private val minScale: Float = 1f,
    private val maxScale: Float = 4f,
) {
    var scale: Float = minScale
        private set
    var tx: Float = 0f
        private set
    var ty: Float = 0f
        private set

    private var viewW: Float = 0f
    private var viewH: Float = 0f
    private var contentW: Float = 0f
    private var contentH: Float = 0f

    fun setBounds(viewW: Float, viewH: Float, contentW: Float, contentH: Float) {
        this.viewW = viewW
        this.viewH = viewH
        this.contentW = contentW
        this.contentH = contentH
        scale = scale.coerceIn(minScale, maxScale)
        constrain()
    }

    fun zoomBy(factor: Float, focusX: Float, focusY: Float) {
        if (!factor.isFinite() || factor <= 0f) return
        val oldScale = scale
        val newScale = (oldScale * factor).coerceIn(minScale, maxScale)
        val ratio = newScale / oldScale
        scale = newScale
        // 초점 아래의 콘텐츠 좌표가 확대·축소 뒤에도 같은 화면 위치에 남도록 이동량을 보정한다.
        tx = focusX - (focusX - tx) * ratio
        ty = focusY - (focusY - ty) * ratio
        constrain()
    }

    fun panBy(dx: Float, dy: Float) {
        if (dx.isFinite()) tx += dx
        if (dy.isFinite()) ty += dy
        constrain()
    }

    fun reset() {
        scale = minScale
        if (hasValidBounds()) {
            tx = (viewW - contentW * scale) / 2f
            ty = (viewH - contentH * scale) / 2f
            constrain()
        } else {
            tx = 0f
            ty = 0f
        }
    }

    private fun hasValidBounds(): Boolean =
        viewW > 0f && viewH > 0f && contentW > 0f && contentH > 0f

    private fun constrain() {
        if (!hasValidBounds()) return
        val scaledW = contentW * scale
        val scaledH = contentH * scale
        tx = if (scaledW <= viewW) {
            (viewW - scaledW) / 2f
        } else {
            tx.coerceIn(viewW - scaledW, 0f)
        }
        ty = if (scaledH <= viewH) {
            (viewH - scaledH) / 2f
        } else {
            ty.coerceIn(viewH - scaledH, 0f)
        }
    }
}
