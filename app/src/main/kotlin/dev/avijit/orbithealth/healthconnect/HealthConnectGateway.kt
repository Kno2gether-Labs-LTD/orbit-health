package dev.avijit.orbithealth.healthconnect

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.Record
import kotlin.reflect.KClass

/** Whether Health Connect can be used on this phone. */
enum class HcAvailability {
    AVAILABLE,
    /** Android 13 and lower without the Health Connect app, or an old version of it: install or update from Play. */
    NEEDS_INSTALL,
    /** This phone can't run Health Connect. */
    UNSUPPORTED,
}

/** The slice of Health Connect the exporter needs (faked in tests). Write only; reading is HcReadGateway. */
interface HealthConnectGateway {
    fun availability(): HcAvailability

    /** The Health Connect permissions this app holds (only its own write permissions are ever asked for). */
    suspend fun granted(): Set<String>

    /** Inserts or, for a clientRecordId already written with a lower version, updates. */
    suspend fun upsert(records: List<Record>)

    /** Deletes this app's records of [type] with these clientRecordIds (unknown ids are ignored). */
    suspend fun delete(type: KClass<out Record>, clientRecordIds: List<String>)

    /** Deletes every record of [type] this app ever wrote (Health Connect only lets an app delete its own). */
    suspend fun deleteAll(type: KClass<out Record>)
}

/** The real Health Connect. Every call is guarded by [availability]; nothing is created while it is missing. */
class AndroidHealthConnect(private val context: Context) : HealthConnectGateway {
    private val client: HealthConnectClient by lazy { HealthConnectClient.getOrCreate(context) }

    override fun availability(): HcAvailability = try {
        when (HealthConnectClient.getSdkStatus(context, PROVIDER)) {
            HealthConnectClient.SDK_AVAILABLE -> HcAvailability.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HcAvailability.NEEDS_INSTALL
            else -> HcAvailability.UNSUPPORTED
        }
    } catch (e: Exception) {
        HcAvailability.UNSUPPORTED
    }

    override suspend fun granted(): Set<String> =
        if (availability() != HcAvailability.AVAILABLE) emptySet() else client.permissionController.getGrantedPermissions()

    override suspend fun upsert(records: List<Record>) {
        if (records.isNotEmpty()) client.insertRecords(records)
    }

    override suspend fun delete(type: KClass<out Record>, clientRecordIds: List<String>) {
        if (clientRecordIds.isNotEmpty()) client.deleteRecords(type, emptyList(), clientRecordIds)
    }

    override suspend fun deleteAll(type: KClass<out Record>) {
        client.deleteRecords(type, androidx.health.connect.client.time.TimeRangeFilter.after(java.time.Instant.EPOCH))
    }

    companion object {
        /** The Health Connect app on Android 13 and lower (built into Android 14+ as a system module). */
        const val PROVIDER = "com.google.android.apps.healthdata"

        /** Where to get (or update) Health Connect: the Play Store, opened at its onboarding. */
        fun playStoreIntent(): Intent = Intent(Intent.ACTION_VIEW).apply {
            setPackage("com.android.vending")
            data = Uri.parse("market://details?id=$PROVIDER&url=healthconnect%3A%2F%2Fonboarding")
            putExtra("overlay", true)
            putExtra("callerId", "dev.avijit.orbithealth")
        }

        /** The same page in a browser, for phones without the Play Store. */
        fun webIntent(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PROVIDER"))
    }
}
