package org.plary.genshin.artifact

import org.plary.genshin.element.Element
import java.util.Locale

enum class ArtifactSlot(val label: String) {
    FLOWER("Flower of Life"), PLUME("Plume of Death"), SANDS("Sands of Eon"),
    GOBLET("Goblet of Eonothem"), CIRCLET("Circlet of Logos");

    val key: String get() = name.lowercase(Locale.ROOT)

    companion object { fun parse(value: String?): ArtifactSlot? = entries.firstOrNull { it.key.equals(value, true) } }
}

enum class ArtifactStat(val label: String, val percent: Boolean = true) {
    HEALTH("Max Health", false), ELEMENTAL_MASTERY("Elemental Mastery", false), ATTACK("Attack"),
    CRIT_RATE("Crit Rate"), CRIT_DAMAGE("Crit Damage"), REACTION_DAMAGE("Reaction Damage"),
    PHYSICAL_DAMAGE("Physical Damage"), ANEMO_DAMAGE("Anemo Damage"), CRYO_DAMAGE("Cryo Damage"),
    DENDRO_DAMAGE("Dendro Damage"), ELECTRO_DAMAGE("Electro Damage"), GEO_DAMAGE("Geo Damage"),
    HYDRO_DAMAGE("Hydro Damage"), PYRO_DAMAGE("Pyro Damage"), ANEMO_RESISTANCE("Anemo Resistance"),
    CRYO_RESISTANCE("Cryo Resistance"), DENDRO_RESISTANCE("Dendro Resistance"), ELECTRO_RESISTANCE("Electro Resistance"),
    GEO_RESISTANCE("Geo Resistance"), HYDRO_RESISTANCE("Hydro Resistance"), PYRO_RESISTANCE("Pyro Resistance");

    val key: String = name.lowercase(Locale.ROOT).replace('_', '-')
    fun format(value: Double): String = String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0") + if (percent) "%" else ""

    companion object {
        fun parse(value: String?): ArtifactStat? = entries.firstOrNull { it.key.equals(value, true) }
        private val damage = Element.base.associateWith { valueOf("${it.name}_DAMAGE") }
        private val resistance = Element.base.associateWith { valueOf("${it.name}_RESISTANCE") }
        /** A null type is physical damage. */
        fun damage(type: Element?): ArtifactStat? = if (type == null) PHYSICAL_DAMAGE else damage[type]
        fun resistance(type: Element?): ArtifactStat? = type?.let(resistance::get)
    }
}

/** One rolled piece. The main stat's value comes from the rules; substat values are fixed when rolled. */
data class Artifact(val set: String, val slot: ArtifactSlot, val stars: Int, val level: Int,
    val main: ArtifactStat, val subs: Map<ArtifactStat, Double> = emptyMap()) {
    val maxLevel: Int get() = stars * LEVELS_PER_STEP

    fun encode(): String = listOf(set, slot.key, "$stars", "$level", main.key,
        subs.entries.joinToString(",") { (stat, value) -> "${stat.key}=$value" }).joinToString(";")

    companion object {
        const val LEVELS_PER_STEP = 4
        const val MAX_SUBS = 4

        /** Returns null for malformed data, so a damaged item is ignored instead of breaking combat. */
        fun decode(text: String?): Artifact? {
            val parts = text?.split(';')?.takeIf { it.size == 6 } ?: return null
            val stars = parts[2].toIntOrNull()?.takeIf { it in 1..5 } ?: return null
            val level = parts[3].toIntOrNull()?.takeIf { it in 0..stars * LEVELS_PER_STEP } ?: return null
            val subs = parts[5].split(',').filter(String::isNotEmpty).associate { entry ->
                val stat = ArtifactStat.parse(entry.substringBefore('=')) ?: return null
                val value = entry.substringAfter('=').toDoubleOrNull()?.takeIf { it in 0.0..10000.0 } ?: return null
                stat to value
            }
            return Artifact(parts[0], ArtifactSlot.parse(parts[1]) ?: return null, stars, level,
                ArtifactStat.parse(parts[4]) ?: return null, subs)
        }
    }
}
