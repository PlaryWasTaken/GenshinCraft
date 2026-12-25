package org.plary.genshin.artifact

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.plary.genshin.Genshin
import org.plary.genshin.element.Element
import org.plary.genshin.element.Reaction
import org.plary.genshin.util.component
import java.util.UUID

/** Owns artifact items and each player's equipped pieces, which live in the player's persistent data. */
class ArtifactManager(private val plugin: Genshin) {
    private val itemKey = NamespacedKey(plugin, "artifact")
    private val healthKey = NamespacedKey(plugin, "artifact-health")
    private val multiplierKey = NamespacedKey(plugin, "projectile-artifact-multiplier")
    private val criticalKey = NamespacedKey(plugin, "projectile-artifact-critical")
    private val slotKeys = ArtifactSlot.entries.associateWith { NamespacedKey(plugin, "artifact-${it.key}") }
    private val cache = mutableMapOf<UUID, ArtifactTotals>()
    lateinit var rules: ArtifactRules
        private set

    fun load(updated: ArtifactRules) {
        rules = updated
        cache.clear()
        Bukkit.getOnlinePlayers().forEach(::refresh)
    }

    fun equipped(player: Player): Map<ArtifactSlot, Artifact> = buildMap {
        for ((slot, key) in slotKeys) {
            val artifact = Artifact.decode(player.persistentDataContainer.get(key, PersistentDataType.STRING))
            if (artifact?.slot == slot) put(slot, artifact)
        }
    }

    fun setEquipped(player: Player, slot: ArtifactSlot, artifact: Artifact?) {
        require(artifact == null || artifact.slot == slot) { "This artifact belongs in another slot." }
        val key = slotKeys.getValue(slot)
        if (artifact == null) player.persistentDataContainer.remove(key)
        else player.persistentDataContainer.set(key, PersistentDataType.STRING, artifact.encode())
        refresh(player)
    }

    fun totals(player: Player): ArtifactTotals = cache.getOrPut(player.uniqueId) { rules.totals(equipped(player).values) }
    fun reactionMultiplier(sourceId: UUID?, reaction: Reaction): Double =
        sourceId?.let(Bukkit::getPlayer)?.let(::totals)?.reactionMultiplier(reaction) ?: 1.0

    fun directBonus(player: Player, type: Element?): DirectBonus = totals(player).direct(type, rules.baseCritDamage)

    /** Projectiles keep the bonus from launch, like their element and mastery. */
    fun mark(projectile: Projectile, player: Player, type: Element?) {
        val bonus = directBonus(player, type)
        if (bonus.multiplier == 1.0) return
        projectile.persistentDataContainer.set(multiplierKey, PersistentDataType.DOUBLE, bonus.multiplier)
        if (bonus.critical) projectile.persistentDataContainer.set(criticalKey, PersistentDataType.BYTE, 1.toByte())
    }

    fun projectileBonus(projectile: Projectile): DirectBonus? =
        projectile.persistentDataContainer.get(multiplierKey, PersistentDataType.DOUBLE)?.let {
            DirectBonus(it, projectile.persistentDataContainer.has(criticalKey, PersistentDataType.BYTE))
        }

    /** Recomputes cached totals and the max-health modifier. The modifier is transient, so it never outlives the plugin. */
    fun refresh(player: Player) {
        cache.remove(player.uniqueId)
        val health = totals(player)[ArtifactStat.HEALTH]
        val attribute = player.getAttribute(Attribute.MAX_HEALTH) ?: return
        val current = attribute.getModifier(healthKey)
        if ((current?.amount ?: 0.0) == health) return
        if (current != null) attribute.removeModifier(healthKey)
        if (health > 0.0) attribute.addTransientModifier(AttributeModifier(healthKey, health, AttributeModifier.Operation.ADD_NUMBER))
    }

    fun forget(id: UUID) { cache.remove(id) }

    fun disable() {
        Bukkit.getOnlinePlayers().forEach { it.getAttribute(Attribute.MAX_HEALTH)?.removeModifier(healthKey) }
        cache.clear()
    }

    fun read(item: ItemStack?): Artifact? = Artifact.decode(item?.itemMeta?.persistentDataContainer?.get(itemKey, PersistentDataType.STRING))
    fun isArtifact(item: ItemStack?): Boolean = item?.itemMeta?.persistentDataContainer?.has(itemKey, PersistentDataType.STRING) == true

    fun create(artifact: Artifact): ItemStack = icon(artifact).apply {
        editMeta { it.persistentDataContainer.set(itemKey, PersistentDataType.STRING, artifact.encode()) }
    }

    fun text(value: String): Component = component(value).decoration(TextDecoration.ITALIC, false)
    fun setName(id: String): String = rules.sets[id]?.name ?: "&8Unknown set ($id)"

    /** Appearance only: menus use this, so a displayed piece is never a real artifact. */
    fun icon(artifact: Artifact, extra: List<String> = emptyList()): ItemStack = ItemStack(Material.ECHO_SHARD).apply {
        editMeta { meta ->
            meta.displayName(text(setName(artifact.set)).append(text("&7 - ${artifact.slot.label}")))
            meta.setMaxStackSize(1)
            meta.itemModel = rules.models.getValue(artifact.slot)
            if (artifact.stars == 5) meta.setEnchantmentGlintOverride(true)
            val lines = mutableListOf("&6${"★".repeat(artifact.stars)} &7+${artifact.level}/${artifact.maxLevel}",
                "&e${artifact.main.label} +${artifact.main.format(rules.mainValue(artifact))}")
            artifact.subs.forEach { (stat, value) -> lines += "&7${stat.label} +${stat.format(value)}" }
            rules.sets[artifact.set]?.bonuses?.forEach { lines += "&a${it.pieces}-piece: &7${describe(it)}" }
            meta.lore((lines + extra).map(::text))
        }
    }

    fun describe(bonus: SetBonus): String = (bonus.stats.map { (stat, value) -> "${stat.label} +${stat.format(value)}" } +
        bonus.reactions.map { (reaction, value) -> "${reaction.label} +${ArtifactStat.REACTION_DAMAGE.format(value)}" }).joinToString(", ")
}
