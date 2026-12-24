package moe.chenxy.hyperpods.utils

import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import moe.chenxy.hyperpods.R

/**
 * Resolves padded 1:1 product artwork for HyperOS Control Center device-center bubbles
 * (`fullIcon` 42dp / `textIcon` 36dp), matching Xiaomi's native ~70% optical width.
 */
internal object DeviceCardArtwork {
    private const val FALLBACK_INSET_FRACTION = 0.15f

    fun resourceId(model: AirPodsBase): Int = when (model.budsRes) {
        R.drawable.airpods_4_buds, R.drawable.airpods_5_buds -> R.drawable.device_card_airpods_stem
        R.drawable.airpods_1_buds, R.drawable.airpods_2_buds, R.drawable.airpods_3_buds,
        R.drawable.airpods_pro_1_buds, R.drawable.airpods_pro_2_buds, R.drawable.airpods_pro_3_buds ->
            R.drawable.device_card_airpods_pro
        else -> model.budsRes
    }

    fun load(resources: Resources, model: AirPodsBase): Drawable? {
        val resId = resourceId(model)
        val drawable = resources.getDrawable(resId, null) ?: return null
        return if (resId == R.drawable.device_card_airpods_stem || resId == R.drawable.device_card_airpods_pro) {
            drawable
        } else {
            InsetDrawable(drawable, FALLBACK_INSET_FRACTION)
        }
    }
}
