package app.telepronto

import android.graphics.ColorMatrix
import androidx.media3.effect.RgbMatrix

/**
 * Ajustes de color, de -100 a 100 (0 es sin cambio).
 * La misma cuenta se usa en la vista previa y al guardar, para que se vean igual.
 */
class Look(val light: Int = 0, val contrast: Int = 0, val color: Int = 0, val warm: Int = 0) {

    val isPlain get() = light == 0 && contrast == 0 && color == 0 && warm == 0

    /** Tres filas (rojo, verde, azul) con 3 multiplicadores y una suma, en escala de 0 a 1. */
    private fun rows(): Array<FloatArray> {
        val c = 1f + contrast / 100f * 0.6f
        val s = 1f + color / 100f
        val add = (1f - c) * 0.5f + light / 100f * 0.3f
        val lum = floatArrayOf(0.2126f, 0.7152f, 0.0722f)
        val tint = floatArrayOf(1f + warm / 100f * 0.15f, 1f, 1f - warm / 100f * 0.15f)
        return Array(3) { r ->
            FloatArray(4) { k ->
                if (k == 3) add * tint[r]
                else (lum[k] * (1f - s) + (if (k == r) s else 0f)) * c * tint[r]
            }
        }
    }

    fun preview(): ColorMatrix {
        val m = rows()
        val out = FloatArray(20)
        for (r in 0..2) {
            for (k in 0..2) out[r * 5 + k] = m[r][k]
            out[r * 5 + 4] = m[r][3] * 255f
        }
        out[18] = 1f
        return ColorMatrix(out)
    }

    fun effect(): RgbMatrix {
        val m = rows()
        val gl = FloatArray(16)
        for (r in 0..2) for (k in 0..3) gl[k * 4 + r] = m[r][k]
        gl[15] = 1f
        return RgbMatrix { _, _ -> gl }
    }

    companion object {
        /** Filtros listos: son puntos de partida que después se pueden ajustar. */
        fun preset(n: Int) = when (n) {
            1 -> Look(light = 40)
            2 -> Look(contrast = 50, color = 10)
            3 -> Look(contrast = 10, color = -100)
            4 -> Look(light = 5, warm = 60)
            else -> Look()
        }
    }
}
