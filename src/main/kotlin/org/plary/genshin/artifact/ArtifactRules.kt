package org.plary.genshin.artifact

import org.bukkit.NamespacedKey
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.entity.EntityType
import org.plary.genshin.element.Element
import org.plary.genshin.element.Reaction
import org.plary.genshin.util.number
import kotlin.random.Random

data class SetBonus(val pieces: Int, val stats: Map<ArtifactStat, Double>, val reactions: Map<Reaction, Double>)
data class ArtifactSet(val id: String, val name: String, val bonuses: List<SetBonus>)
data class DirectBonus(val multiplier: Double, val critical: Boolean)

/** Everything a player's equipped pieces add up to. Percentages are stored as whole numbers. */
data class ArtifactTotals(val stats: Map<ArtifactStat, Double> = emptyMap(), val reactions: Map<Reaction, Double> = emptyMap()) {
    operator fun get(stat: ArtifactStat): Double = stats[stat] ?: 0.0

    fun reactionMultiplier(reaction: Reaction): Double =
        1.0 + (get(ArtifactStat.REACTION_DAMAGE) + (reactions[reaction] ?: 0.0)) / 100.0

    fun resistanceMultiplier(type: Element?): Double =
        1.0 - (ArtifactStat.resistance(type)?.let(::get) ?: 0.0).coerceIn(0.0, MAX_RESISTANCE) / 100.0

    fun direct(type: Element?, baseCritDamage: Double, random: Random = Random): DirectBonus {
        val damage = (1.0 + get(ArtifactStat.ATTACK) / 100.0) * (1.0 + (ArtifactStat.damage(type)?.let(::get) ?: 0.0) / 100.0)
        val critical = random.nextDouble() * 100.0 < get(ArtifactStat.CRIT_RATE)
        return DirectBonus(if (critical) damage * (1.0 + (baseCritDamage + get(ArtifactStat.CRIT_DAMAGE)) / 100.0) else damage, critical)
    }

    companion object { const val MAX_RESISTANCE = 75.0 }
}

/** Validated contents of artifacts.yml, plus the maths that depends only on them. */
data class ArtifactRules(
    val enabled: Boolean, val baseCritDamage: Double, val xpLevels: Int,
    val models: Map<ArtifactSlot, NamespacedKey>,
    val mainStats: Map<ArtifactSlot, Map<ArtifactStat, Double>>,
    val subStats: Map<ArtifactStat, Double>, val sets: Map<String, ArtifactSet>, val drops: DropRules,
) {
    /** Starts at 20% of the maximum and grows linearly; stars scale the maximum. */
    fun mainValue(artifact: Artifact): Double = (mainStats[artifact.slot]?.get(artifact.main) ?: 0.0) *
        artifact.stars / 5.0 * (0.2 + 0.8 * artifact.level / artifact.maxLevel)

    fun roll(set: String, slot: ArtifactSlot, stars: Int, random: Random = Random): Artifact {
        require(set in sets) { "Unknown artifact set '$set'." }
        require(stars in 1..5) { "Stars must be between 1 and 5." }
        var artifact = Artifact(set, slot, stars, 0, mainStats.getValue(slot).keys.random(random))
        repeat((stars - 2).coerceAtLeast(0)) { artifact = improve(artifact, random) }
        return artifact
    }

    fun enhance(artifact: Artifact, random: Random = Random): Artifact {
        require(artifact.level < artifact.maxLevel) { "This artifact is already at its maximum level." }
        return improve(artifact.copy(level = (artifact.level + Artifact.LEVELS_PER_STEP).coerceAtMost(artifact.maxLevel)), random)
    }

    /** Adds a substat, or strengthens one once every line is filled. */
    private fun improve(artifact: Artifact, random: Random): Artifact {
        val unused = subStats.keys - artifact.main - artifact.subs.keys
        val stat = (if (artifact.subs.size < Artifact.MAX_SUBS) unused.randomOrNull(random) else null)
            ?: artifact.subs.keys.filter { it in subStats }.randomOrNull(random) ?: return artifact
        val rolled = subStats.getValue(stat) * artifact.stars / 5.0 * random.nextDouble(0.7, 1.0)
        val value = Math.round(((artifact.subs[stat] ?: 0.0) + rolled) * 10.0) / 10.0
        return artifact.copy(subs = artifact.subs + (stat to value))
    }

    fun activeBonuses(equipped: Collection<Artifact>): List<Pair<ArtifactSet, SetBonus>> =
        equipped.groupingBy { it.set }.eachCount().flatMap { (id, count) ->
            sets[id]?.let { set -> set.bonuses.filter { it.pieces <= count }.map { set to it } }.orEmpty()
        }

    fun totals(equipped: Collection<Artifact>): ArtifactTotals {
        if (!enabled || equipped.isEmpty()) return ArtifactTotals()
        val stats = mutableMapOf<ArtifactStat, Double>()
        val reactions = mutableMapOf<Reaction, Double>()
        // Pieces of a set removed from the configuration stay equipped but have no effect.
        for (artifact in equipped.filter { it.set in sets }) {
            stats.merge(artifact.main, mainValue(artifact), Double::plus)
            artifact.subs.forEach { (stat, value) -> stats.merge(stat, value, Double::plus) }
        }
        for ((_, bonus) in activeBonuses(equipped)) {
            bonus.stats.forEach { (stat, value) -> stats.merge(stat, value, Double::plus) }
            bonus.reactions.forEach { (reaction, value) -> reactions.merge(reaction, value, Double::plus) }
        }
        return ArtifactTotals(stats, reactions)
    }

    companion object {
        fun parse(config: ConfigurationSection): ArtifactRules {
            fun value(path: String, default: Double = Double.NaN, max: Double = 1000.0): Double {
                val value = if (config.contains(path)) number(config.get(path), Double.NaN) else default
                require(value in 0.0..max) { "artifacts.yml: '$path' must be between 0 and ${max.toInt()}." }
                return value
            }
            fun <K> values(path: String, parse: (String) -> K?): Map<K, Double> =
                config.getConfigurationSection(path)?.getKeys(false).orEmpty().associate { key ->
                    requireNotNull(parse(key)) { "artifacts.yml: '$path' has unknown entry '$key'." } to value("$path.$key")
                }
            val sets = config.getConfigurationSection("sets")?.getKeys(false).orEmpty().associateWith { id ->
                require(id.matches(Regex("[a-z0-9_-]{1,64}"))) { "artifacts.yml: set ID '$id' may contain only lowercase letters, numbers, underscores and hyphens." }
                val path = "sets.$id"
                val bonuses = config.getConfigurationSection("$path.bonuses")?.getKeys(false).orEmpty().map { pieces ->
                    val count = requireNotNull(pieces.toIntOrNull()?.takeIf { it in 1..5 }) { "artifacts.yml: '$path.bonuses' keys must be piece counts from 1 to 5." }
                    SetBonus(count, values("$path.bonuses.$pieces.stats", ArtifactStat::parse),
                        values("$path.bonuses.$pieces.reactions") { key -> Reaction.entries.firstOrNull { key in it.configKeys } })
                }
                ArtifactSet(id, config.getString("$path.name", id)!!, bonuses.sortedBy { it.pieces })
            }
            fun table(path: String, default: DropTable): DropTable {
                val stars = values("$path.stars") { key -> key.toIntOrNull()?.takeIf { it in 1..5 } }.ifEmpty { default.stars }
                require(stars.values.sum() > 0.0) { "artifacts.yml: '$path.stars' needs a weight above 0." }
                val ids = if (config.contains("$path.sets")) config.getStringList("$path.sets") else default.sets
                ids.forEach { id -> require(id in sets) { "artifacts.yml: '$path.sets' has unknown set '$id'." } }
                return DropTable(value("$path.chance", default.chance, 100.0), stars, ids)
            }
            val defaultDrops = table("drops", DropTable(0.0, mapOf(1 to 1.0), emptyList()))
            val mobs = config.getConfigurationSection("drops.mobs")?.getKeys(false).orEmpty().associate { key ->
                val type = EntityType.entries.firstOrNull { it.name.equals(key, true) && it.isAlive && it != EntityType.PLAYER }
                requireNotNull(type) { "artifacts.yml: 'drops.mobs' has unknown mob '$key'." } to table("drops.mobs.$key", defaultDrops)
            }
            return ArtifactRules(
                config.getBoolean("enabled", true), value("base-crit-damage", 50.0),
                value("enhancement.xp-levels", 5.0).toInt(),
                ArtifactSlot.entries.associateWith { slot ->
                    val model = config.getString("models.${slot.key}", "minecraft:echo_shard")!!
                    requireNotNull(NamespacedKey.fromString(model)) { "artifacts.yml: invalid model '$model' for ${slot.key}." }
                },
                ArtifactSlot.entries.associateWith { slot ->
                    values("main-stats.${slot.key}", ArtifactStat::parse).also {
                        require(it.isNotEmpty()) { "artifacts.yml: 'main-stats.${slot.key}' needs at least one stat." }
                    }
                },
                values("sub-stats", ArtifactStat::parse), sets,
                DropRules(config.getBoolean("drops.enabled", false), config.getBoolean("drops.spawner-mobs", false),
                    value("drops.looting-bonus", 0.0, 100.0), defaultDrops, mobs))
        }
    }
}
