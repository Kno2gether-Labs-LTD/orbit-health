package dev.avijit.orbithealth.devtools

import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.prefs.Settings

/**
 * The wipe both developer resets share (Me > Developer > Reset, and the debug build's DEBUG_RESET broadcast): every
 * table of the database (cycle, pregnancy, partner links and ring battery history included) and every settings key
 * (the ring battery alert state included). Call it off the main thread. Tested only under Robolectric.
 */
object DeveloperReset {
    suspend fun wipeStores(database: OrbitDatabase, settings: Settings) {
        database.clearAllTables()
        settings.clearAll()
    }
}
