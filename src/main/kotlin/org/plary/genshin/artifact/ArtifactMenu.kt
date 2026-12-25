package org.plary.genshin.artifact

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.plary.genshin.Genshin
import org.plary.genshin.util.component

class ArtifactMenu(private val plugin: Genshin) : Listener {
    private class Menu : InventoryHolder {
        lateinit var menu: Inventory
        override fun getInventory(): Inventory = menu
    }

    companion object {
        private const val FIRST_SLOT = 11
        private const val SUMMARY_SLOT = 22

        fun open(plugin: Genshin, player: Player) {
            require(plugin.artifacts.rules.enabled) { "Artifacts are disabled in artifacts.yml." }
            val holder = Menu()
            holder.menu = Bukkit.createInventory(holder, 27, component("Artifacts"))
            render(plugin, player, holder.menu)
            player.openInventory(holder.menu)
        }

        /** Used on reload and shutdown, when an open menu would be stale or unprotected. */
        fun closeAll() {
            Bukkit.getOnlinePlayers().filter { (it.openInventory.topInventory as Inventory?)?.holder is Menu }.forEach { it.closeInventory() }
        }

        private fun render(plugin: Genshin, player: Player, menu: Inventory) {
            val artifacts = plugin.artifacts
            fun label(material: Material, name: String, lore: List<String>) = ItemStack(material).apply {
                editMeta { it.displayName(artifacts.text(name)); it.lore(lore.map(artifacts::text)) }
            }
            val equipped = artifacts.equipped(player)
            for (slot in ArtifactSlot.entries) menu.setItem(FIRST_SLOT + slot.ordinal, equipped[slot]?.let {
                artifacts.icon(it, listOf("", "&eLeft-click &7to remove",
                    if (it.level < it.maxLevel) "&eRight-click &7to enhance (${artifacts.rules.xpLevels} XP levels)" else "&6Maximum level"))
            } ?: label(Material.GRAY_STAINED_GLASS_PANE, "&7${slot.label}", listOf("&8Click an artifact in your inventory to equip it")))
            val stats = artifacts.totals(player).stats.entries.sortedBy { it.key }.map { (stat, value) -> "&7${stat.label}: &f+${stat.format(value)}" }
            val bonuses = artifacts.rules.activeBonuses(equipped.values).flatMap { (set, bonus) ->
                listOf(set.name, "&a${bonus.pieces}-piece: &7${artifacts.describe(bonus)}")
            }
            menu.setItem(SUMMARY_SLOT, label(Material.BOOK, "&6Total Bonuses", stats.ifEmpty { listOf("&8No artifacts equipped") } + bonuses))
        }
    }

    @EventHandler
    fun click(event: InventoryClickEvent) {
        val top = event.view.topInventory
        if (top.holder !is Menu) return
        event.isCancelled = true
        val player = event.whoClicked as? Player ?: return
        if (!event.isLeftClick && !event.isRightClick) return
        try {
            if (event.clickedInventory == player.inventory) { if (!equip(player, event.slot)) return }
            else {
                val slot = ArtifactSlot.entries.getOrNull(event.rawSlot - FIRST_SLOT) ?: return
                val artifact = plugin.artifacts.equipped(player)[slot] ?: return
                if (event.isRightClick) enhance(player, artifact) else remove(player, artifact)
            }
        } catch (ex: IllegalArgumentException) {
            player.sendMessage(component("&c${ex.message}"))
        }
        render(plugin, player, top)
    }

    private fun equip(player: Player, index: Int): Boolean {
        val item = player.inventory.getItem(index) ?: return false
        val artifact = plugin.artifacts.read(item) ?: return false
        require(item.amount == 1) { "Split this stack before equipping an artifact." }
        val previous = plugin.artifacts.equipped(player)[artifact.slot]
        player.inventory.setItem(index, previous?.let(plugin.artifacts::create))
        plugin.artifacts.setEquipped(player, artifact.slot, artifact)
        player.playSound(player.location, Sound.ITEM_ARMOR_EQUIP_GOLD, 1f, 1f)
        return true
    }

    private fun remove(player: Player, artifact: Artifact) {
        val free = player.inventory.storageContents.indexOfFirst { it == null || it.type.isAir }
        require(free >= 0) { "Your inventory is full." }
        plugin.artifacts.setEquipped(player, artifact.slot, null)
        player.inventory.setItem(free, plugin.artifacts.create(artifact))
    }

    private fun enhance(player: Player, artifact: Artifact) {
        val cost = plugin.artifacts.rules.xpLevels
        val enhanced = plugin.artifacts.rules.enhance(artifact)
        require(player.level >= cost) { "You need $cost experience levels to enhance this artifact." }
        player.level -= cost
        plugin.artifacts.setEquipped(player, artifact.slot, enhanced)
        player.playSound(player.location, Sound.BLOCK_ANVIL_USE, 0.6f, 1.4f)
    }

    @EventHandler
    fun drag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is Menu) event.isCancelled = true
    }

    @EventHandler
    fun use(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_AIR || !plugin.artifacts.rules.enabled || !plugin.artifacts.isArtifact(event.item)) return
        if (event.player.hasPermission("genshin.artifacts")) open(plugin, event.player)
    }
}
