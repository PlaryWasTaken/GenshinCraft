package org.plary.genshin.equipment

import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.plary.genshin.Genshin
import org.plary.genshin.artifact.ArtifactStat
import org.plary.genshin.element.Element
import org.plary.genshin.util.*
import java.util.UUID
import kotlin.random.Random

enum class EquipmentEffect(val key: String, val defaultLore: String) {
    PADDED("padded", "&fPadded"), WATERPROOF("waterproof", "&3Waterproof"),
    FIREPROOF("fireproof", "&cFireproof"), ANTISTATIC("antistatic", "&5Antistatic")
}

data class TemporaryBonus(val multiplier: Double, val expiresAt: Long)

class EquipmentManager(private val plugin: Genshin) {
    private val temporary = mutableMapOf<UUID, MutableMap<Element, TemporaryBonus>>()
    val armorEnabled get() = plugin.config.getBoolean("effects.armor", true)

    @Suppress("DEPRECATION")
    private fun lore(item: ItemStack?): List<String> = item?.itemMeta?.lore?.map(::normalizedName).orEmpty()

    fun active(player: Player, effect: EquipmentEffect): Boolean {
        if (!armorEnabled) return false
        val expected = normalizedName(plugin.config.getString("armor.lores.${effect.key}", effect.defaultLore)!!)
        if (expected.isBlank()) return false
        return player.inventory.armorContents.let { pieces -> pieces.size == 4 && pieces.all { it != null && expected in lore(it) } }
    }

    /** Adds artifact mastery, temporary multipliers and class levels to a base elemental amount. */
    fun total(player: Player, element: Element, base: Int): Int {
        val mastery = plugin.artifacts.totals(player)[ArtifactStat.ELEMENTAL_MASTERY]
        val multiplier = temporary(player, element)?.multiplier ?: 1.0
        return roundedAmount((base + mastery) * multiplier + plugin.integrations.perLevel(player, element))
    }

    fun temporary(player: Player, element: Element): TemporaryBonus? = temporary[player.uniqueId]?.get(element)?.takeIf { it.expiresAt > plugin.ticks }
    fun hasTemporary(player: Player): Boolean = temporary[player.uniqueId]?.values?.any { it.expiresAt > plugin.ticks } == true

    fun addTemporary(player: Player, element: Element, multiplier: Double, duration: Long) {
        require(multiplier.isFinite() && multiplier >= 0.0) { "Multiplier must be a finite, non-negative number." }
        temporary.getOrPut(player.uniqueId) { mutableMapOf() }[element] = TemporaryBonus(multiplier, Math.addExact(plugin.ticks, duration))
    }

    fun cleanup() {
        temporary.values.forEach { it.values.removeIf { bonus -> bonus.expiresAt <= plugin.ticks } }
        temporary.values.removeIf { it.isEmpty() }
    }

    fun clear(player: UUID) { temporary.remove(player) }
    fun clear() { temporary.clear() }

    fun blocks(player: Player, element: Element, ambient: Boolean): Boolean {
        val effects = when (element) {
            Element.PYRO -> listOf(EquipmentEffect.FIREPROOF)
            Element.ELECTRO -> listOf(EquipmentEffect.ANTISTATIC)
            Element.ANEMO, Element.GEO -> listOf(EquipmentEffect.PADDED)
            Element.CRYO -> if (ambient) listOf(EquipmentEffect.PADDED) else listOf(EquipmentEffect.WATERPROOF)
            Element.HYDRO, Element.DENDRO -> listOf(EquipmentEffect.WATERPROOF)
            Element.ELEMENTAL -> emptyList()
        }
        if (effects.none { active(player, it) }) return false
        if (ambient) return true
        val probability = plugin.config.numeric("protection.elementAvoid.baseChance", plugin.config.numeric("protections.base-chance-avoid-element-from-weapons-and-commands", 0.15)).coerceIn(0.0, 1.0)
        if (Random.nextDouble() >= probability) return false
        val message = plugin.config.getString("protection.elementAvoid.message", "&7You avoided {element}.")!!
        if (message.isNotBlank()) player.sendMessage(component(message.replace("{element}", element.displayName)))
        return true
    }
}
