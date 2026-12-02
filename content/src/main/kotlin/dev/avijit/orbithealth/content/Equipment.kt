package dev.avijit.orbithealth.content

import kotlinx.serialization.Serializable

/**
 * The equipment catalogue the kit pickers, the coach engine and the server share: [items] from a pack (or the
 * built-in list, [EquipmentCatalog.BUILT_IN]), searchable by name and synonyms. Items the user adds themselves are
 * stored as `custom:<slug>` ([customId]): shown and sent to the brain, ignored by eligibility.
 */
class EquipmentCatalog(items: List<EquipmentDef>) {
    /** Sorted by [EquipmentDef.order], then name. */
    val items: List<EquipmentDef> = items.distinctBy { it.id }.sortedWith(compareBy({ it.order }, { it.name }))
    private val byId = this.items.associateBy { it.id }

    /** Every known id (customs aside). */
    val ids: Set<String> = byId.keys

    operator fun get(id: String): EquipmentDef? = byId[id]

    /** The picker's name for [id]: the catalogue's, a custom item's from its slug, else the id tidied up. */
    fun nameOf(id: String): String = byId[id]?.name ?: customName(id) ?: id.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /** The quick chips for a place of [kind] ("gym", "home", "outdoor"; a hotel counts as home). */
    fun popular(kind: String): List<EquipmentDef> {
        val k = if (kind.lowercase() == "hotel") "home" else kind.lowercase()
        return items.filter { k in it.popularAt }
    }

    /** The full list under its group headings, groups in [GROUPS] order (others after). */
    fun grouped(among: List<EquipmentDef> = items): List<Pair<String, List<EquipmentDef>>> =
        among.groupBy { it.group }.entries.sortedBy { e -> GROUPS.indexOf(e.key).let { if (it < 0) GROUPS.size else it } }.map { it.key to it.value }

    /**
     * Items matching [query]: case and punctuation are ignored; a name or synonym that starts with it ranks first,
     * then one with a word starting with it, then one containing it. Blank: every item.
     */
    fun search(query: String, among: List<EquipmentDef> = items): List<EquipmentDef> {
        val q = norm(query)
        if (q.isEmpty()) return among
        return among.mapNotNull { e ->
            val words = listOf(e.name) + e.synonyms + listOf(e.id.replace('_', ' '))
            val rank = words.map(::norm).minOf { w ->
                when {
                    w.startsWith(q) -> 0
                    w.split(' ').any { it.startsWith(q) } -> 1
                    q in w -> 2
                    else -> 3
                }
            }
            if (rank < 3) rank to e else null
        }.sortedWith(compareBy({ it.first }, { it.second.order })).map { it.second }
    }

    /** The exact match for [query] (a name, synonym or id), if any: "Add '<query>'" is not offered then. */
    fun exact(query: String): EquipmentDef? {
        val q = norm(query)
        if (q.isEmpty()) return null
        return items.firstOrNull { e -> (listOf(e.name, e.id.replace('_', ' ')) + e.synonyms).any { norm(it) == q } }
    }

    /** Whether [id] may be stored as kit: a known id or a well-formed custom one. */
    fun accepts(id: String): Boolean = id in byId || isCustom(id)

    companion object {
        val GROUPS = listOf("Free weights", "Machines", "Cardio", "Bodyweight & bars", "Small kit", "Recovery")
        const val CUSTOM_PREFIX = "custom:"
        /** A custom id is at most this long, prefix included. */
        const val MAX_CUSTOM_ID = 40
        val CUSTOM_ID = Regex("custom:[a-z0-9](?:[a-z0-9_]{0,32}[a-z0-9])?")
        /** Plain catalogue ids: what a pack may name equipment. */
        val EQUIPMENT_ID = Regex("[a-z0-9_]{1,40}")

        fun isCustom(id: String): Boolean = id.length <= MAX_CUSTOM_ID && CUSTOM_ID.matches(id)

        /** "Peloton Tread+" → "custom:peloton_tread", or null when nothing usable is left. */
        fun customId(text: String): String? {
            val slug = text.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }.joinToString("")
                .replace(Regex("_+"), "_").trim('_').take(MAX_CUSTOM_ID - CUSTOM_PREFIX.length).trim('_')
            return if (slug.isEmpty()) null else CUSTOM_PREFIX + slug
        }

        /** "custom:peloton_tread" → "Peloton tread". */
        fun customName(id: String): String? =
            if (!id.startsWith(CUSTOM_PREFIX)) null else id.removePrefix(CUSTOM_PREFIX).replace('_', ' ').replaceFirstChar { it.uppercase() }

        private fun norm(s: String) = s.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")

        @Serializable private data class File(val equipment: List<EquipmentDef> = emptyList())

        /** The curated list shipped in this module (a copy of tools/equipment.json). */
        val BUILT_IN: EquipmentCatalog by lazy {
            val text = EquipmentCatalog::class.java.getResourceAsStream("/orbit/equipment.json")?.bufferedReader()?.use { it.readText() }
            EquipmentCatalog(text?.let { ContentJson.decodeFromString(File.serializer(), it).equipment }.orEmpty())
        }

        /** [pack]'s catalogue, or the built-in one when the pack has none. */
        fun of(pack: ContentPack): EquipmentCatalog = if (pack.equipment.isEmpty()) BUILT_IN else EquipmentCatalog(pack.equipment)
    }
}
