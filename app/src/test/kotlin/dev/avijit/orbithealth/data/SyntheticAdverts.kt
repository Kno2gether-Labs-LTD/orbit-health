package dev.avijit.orbithealth.data

import dev.avijit.orbithealth.qn.QnFamily
import dev.avijit.orbithealth.ring.RingAdvertisement

/** Made-up scale advertisements (placeholder addresses, no real captures). */
object SyntheticAdverts {
    private val r55Data = byteArrayOf(0x00, 0x04, 0x00, 0x31, 0, 0, 0, 0, 0, 0, 0x01, 0x09)
    private val qnData = ByteArray(12).also { it[0] = 0x12; it[1] = 0x34; it[11] = 0x31 }

    fun renpho55() = RingAdvertisement("ES-CS20M", "00:00:00:00:00:01", manufacturerData = mapOf(0x1A10 to r55Data), rssi = -55)
    fun qn() = RingAdvertisement("QN-Scale", "00:00:00:00:00:02", serviceUuids = listOf(QnFamily.SERVICE_MAIN), manufacturerData = mapOf(0xFFFF to qnData), rssi = -60)
    fun both() = RingAdvertisement(
        "ES-CS20M", "00:00:00:00:00:03", serviceUuids = listOf(QnFamily.SERVICE_ALT),
        manufacturerData = mapOf(0x1A10 to r55Data, 0xFFFF to qnData), rssi = -58,
    )
}
