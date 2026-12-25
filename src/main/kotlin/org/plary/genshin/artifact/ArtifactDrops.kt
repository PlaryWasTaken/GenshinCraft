package org.plary.genshin.artifact

import org.bukkit.GameRules
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Enemy
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason
import org.bukkit.event.entity.EntityDeathEvent
import org.plary.genshin.Genshin
import kotlin.random.Random

/** Chance is a percentage; star values are relative weights. No sets means every configured set. */
data class DropTable(val chance: Double, val stars: Map<Int, Double>, val sets: List<String>)

data class DropRules(val enabled: Boolean, val spawnerMobs: Boolean, val lootingBonus: Double,
    val default: DropTable, val mobs: Map<EntityType, DropTable>) {
    /** Hostile mobs use the default table; any other mob only drops artifacts when it is listed. */
    fun table(type: EntityType, hostile: Boolean): DropTable? = mobs[type] ?: default.takeIf { hostile }
}

class ArtifactDrops(private val plugin: Genshin) : Listener {
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onDeath(event: EntityDeathEvent) {
        val rules = plugin.artifacts.rules
        val entity = event.entity
        if (!rules.enabled || !rules.drops.enabled || entity is Player || plugin.isTemporary(entity) || plugin.protection.npc(entity)) return
        val killer = entity.killer ?: return
        val table = rules.drops.table(entity.type, entity is Enemy) ?: return
        if (entity.world.getGameRuleValue(GameRules.MOB_DROPS) == false) return
        if (!rules.drops.spawnerMobs && entity.entitySpawnReason == SpawnReason.SPAWNER) return
        val looting = killer.inventory.itemInMainHand.getEnchantmentLevel(Enchantment.LOOTING)
        rules.rollDrop(table, looting)?.let { event.drops += plugin.artifacts.create(it) }
    }
}

fun ArtifactRules.rollDrop(table: DropTable, looting: Int, random: Random = Random): Artifact? {
    if (table.chance <= 0.0 || random.nextDouble() * 100.0 >= table.chance + looting * drops.lootingBonus) return null
    val set = table.sets.ifEmpty { sets.keys.toList() }.randomOrNull(random) ?: return null
    var pick = random.nextDouble() * table.stars.values.sum()
    val stars = table.stars.entries.firstOrNull { pick -= it.value; pick < 0.0 }?.key ?: table.stars.entries.last { it.value > 0.0 }.key
    return roll(set, ArtifactSlot.entries.random(random), stars, random)
}
