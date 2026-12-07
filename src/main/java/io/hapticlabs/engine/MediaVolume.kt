package io.hapticlabs.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** The query parameter of a media link that sets the volume its audio plays at. */
internal const val VOLUME_PARAMETER = "hl_volume"

/** The volume of media audio as it is, from 0 for silence to this. */
internal const val FULL_VOLUME = 1f

/**
 * A media link without its [VOLUME_PARAMETER], so that it locates the media alone.
 */
internal data class LinkWithVolume(val link: String, val volume: Float)

/**
 * @return [link] without its [VOLUME_PARAMETER], which servers of media needn't see, and the volume
 * it set. That's the first parameter if there are several, clamped to [0, [FULL_VOLUME]], or
 * [FULL_VOLUME] if it's missing or not a number
 */
internal fun splitVolume(link: String): LinkWithVolume {
    val fragmentStart = link.indexOf('#').takeIf { it >= 0 } ?: link.length
    val queryStart = link.indexOf('?').takeIf { it in 0 until fragmentStart }
        ?: return LinkWithVolume(link, FULL_VOLUME)
    val (volumeParameters, otherParameters) = link.substring(queryStart + 1, fragmentStart)
        .split('&')
        .partition { it.substringBefore('=') == VOLUME_PARAMETER }
    if (volumeParameters.isEmpty()) {
        return LinkWithVolume(link, FULL_VOLUME)
    }
    val query = if (otherParameters.isEmpty()) "" else "?" + otherParameters.joinToString("&")
    return LinkWithVolume(
        link.substring(0, queryStart) + query + link.substring(fragmentStart),
        volumeOf(volumeParameters.first().substringAfter('=', ""))
    )
}

private fun volumeOf(value: String): Float =
    value.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, FULL_VOLUME) ?: FULL_VOLUME

/**
 * @param volume From 0 to [FULL_VOLUME]
 * @return Interleaved little-endian 16-bit PCM scaled by [volume]. This one, unless [volume] is
 * [FULL_VOLUME]
 */
internal fun ByteArray.scaledPcm(volume: Float): ByteArray {
    if (volume == FULL_VOLUME) {
        return this
    }
    val samples = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    val scaled = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    while (samples.remaining() >= Short.SIZE_BYTES) {
        scaled.putShort((samples.short * volume).roundToInt().toShort())
    }
    return scaled.array()
}
