package org.plary.genshin

import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.attribute.Attribute
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Arrow
import org.bukkit.entity.Cow
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.event.entity.EntityShootBowEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.plary.genshin.artifact.*
import org.plary.genshin.element.Element
import org.plary.genshin.element.Reaction
import org.plary.genshin.integration.GenshinExpansion
import java.io.File
import kotlin.random.Random
import kotlin.test.*

@Suppress("DEPRECATION")
class ArtifactTest {
    private lateinit var server: ServerMock
    private lateinit var plugin: Genshin
    private val rules get() = plugin.artifacts.rules

    @BeforeTest fun setup() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(Genshin::class.java)
        plugin.config.set("holograms.damage.enabled", false)
    }

    @AfterTest fun teardown() { MockBukkit.unmock() }

    private fun piece(slot: ArtifactSlot, main: ArtifactStat, set: String = "gladiators_finale", level: Int = 20, subs: Map<ArtifactStat, Double> = emptyMap()) =
        Artifact(set, slot, 5, level, main, subs)

    private fun equip(player: Player, vararg pieces: Artifact) = pieces.forEach { plugin.artifacts.setEquipped(player, it.slot, it) }

    private fun click(player: Player, rawSlot: Int, type: ClickType) = InventoryClickEvent(player.openInventory,
        InventoryType.SlotType.CONTAINER, rawSlot, type, InventoryAction.PICKUP_ALL).also(server.pluginManager::callEvent)

    /** Raw slot of a hotbar index below the 27-slot menu. */
    private fun hotbar(index: Int) = 27 + 27 + index

    @Test fun `artifact data round trips and malformed data is ignored`() {
        val artifact = piece(ArtifactSlot.SANDS, ArtifactStat.ATTACK, level = 8, subs = mapOf(ArtifactStat.CRIT_RATE to 2.7, ArtifactStat.HEALTH to 1.0))
        assertEquals(artifact, Artifact.decode(artifact.encode()))
        val plain = piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK)
        assertEquals(plain, Artifact.decode(plain.encode()))
        listOf(null, "", "a;b", "x;sands;9;0;attack;", "x;sands;5;21;attack;", "x;nose;5;0;attack;", "x;sands;5;0;attack;crit-rate=NaN", "x;sands;5;0;attack;crit-rate=-1")
            .forEach { assertNull(Artifact.decode(it), it) }
    }

    @Test fun `rolls respect slot stats star counts and enhancement limits`() {
        val random = Random(7)
        repeat(200) {
            val slot = ArtifactSlot.entries.random(random)
            val stars = random.nextInt(1, 6)
            var artifact = rules.roll("crimson_witch", slot, stars, random)
            assertTrue(artifact.main in rules.mainStats.getValue(slot))
            assertEquals(maxOf(0, stars - 2), artifact.subs.size)
            while (artifact.level < artifact.maxLevel) artifact = rules.enhance(artifact, random)
            assertEquals(stars * 4, artifact.level)
            assertFalse(artifact.main in artifact.subs)
            assertTrue(artifact.subs.size <= Artifact.MAX_SUBS)
            assertFailsWith<IllegalArgumentException> { rules.enhance(artifact, random) }
        }
        assertFailsWith<IllegalArgumentException> { rules.roll("missing", ArtifactSlot.SANDS, 5) }
        assertFailsWith<IllegalArgumentException> { rules.roll("crimson_witch", ArtifactSlot.SANDS, 6) }
    }

    @Test fun `main stat grows with level and stars`() {
        assertEquals(4.0, rules.mainValue(piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK, level = 0)), 1e-9)
        assertEquals(20.0, rules.mainValue(piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK)), 1e-9)
        assertEquals(12.0, rules.mainValue(Artifact("x", ArtifactSlot.PLUME, 3, 12, ArtifactStat.ATTACK)), 1e-9)
    }

    @Test fun `set bonuses unlock by piece count and unknown sets do nothing`() {
        val set = "crimson_witch"
        val pieces = listOf(piece(ArtifactSlot.FLOWER, ArtifactStat.HEALTH, set), piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK, set),
            piece(ArtifactSlot.SANDS, ArtifactStat.ATTACK, set), piece(ArtifactSlot.GOBLET, ArtifactStat.PYRO_DAMAGE, set))
        assertEquals(0.0, rules.totals(pieces.take(1))[ArtifactStat.PYRO_DAMAGE])
        assertEquals(15.0, rules.totals(pieces.take(2))[ArtifactStat.PYRO_DAMAGE], 1e-9)
        assertEquals(1.0, rules.totals(pieces.take(3)).reactionMultiplier(Reaction.OVERLOAD))
        val full = rules.totals(pieces)
        assertEquals(40.0, full[ArtifactStat.PYRO_DAMAGE], 1e-9)
        assertEquals(1.4, full.reactionMultiplier(Reaction.OVERLOAD), 1e-9)
        assertEquals(1.0, full.reactionMultiplier(Reaction.SWIRL))
        assertEquals(ArtifactTotals(), rules.totals(listOf(piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK, "removed"))))
        assertEquals(ArtifactTotals(), rules.copy(enabled = false).totals(pieces))
    }

    @Test fun `criticals and resistance use bounded percentages`() {
        val totals = ArtifactTotals(mapOf(ArtifactStat.ATTACK to 100.0, ArtifactStat.PYRO_DAMAGE to 50.0, ArtifactStat.CRIT_RATE to 100.0,
            ArtifactStat.CRIT_DAMAGE to 50.0, ArtifactStat.PYRO_RESISTANCE to 500.0))
        assertEquals(DirectBonus(6.0, true), totals.direct(Element.PYRO, 50.0))
        assertEquals(DirectBonus(4.0, true), totals.direct(null, 50.0))
        assertFalse(ArtifactTotals().direct(null, 50.0).critical)
        assertEquals(0.25, totals.resistanceMultiplier(Element.PYRO))
        assertEquals(1.0, totals.resistanceMultiplier(Element.HYDRO))
        assertEquals(1.0, totals.resistanceMultiplier(null))
    }

    @Test fun `invalid artifact files are rejected and keep the running rules`() {
        val file = File(plugin.dataFolder, "artifacts.yml")
        val original = file.readText()
        for ((path, value) in listOf("sets.crimson_witch.bonuses.6.stats.attack" to 5, "sets.crimson_witch.bonuses.2.stats.luck" to 5,
            "sets.crimson_witch.bonuses.4.reactions.boom" to 5, "sub-stats.attack" to -1, "models.sands" to "bad model", "main-stats.plume" to null,
            "drops.chance" to 101, "drops.stars.6" to 1, "drops.sets" to listOf("missing"), "drops.mobs.unicorn.chance" to 5)) {
            file.writeText(original)
            val config = YamlConfiguration.loadConfiguration(file).apply { set(path, value) }
            config.save(file)
            assertFailsWith<IllegalArgumentException>(path) { plugin.reloadAll() }
        }
        assertEquals(10, rules.sets.size)
    }

    @Test fun `menu equips swaps enhances and removes without duplicating items`() {
        val player = server.addPlayer()
        val first = piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK, level = 0)
        val second = piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK, "crimson_witch", level = 16)
        fun held() = player.inventory.contents.filterNotNull().mapNotNull(plugin.artifacts::read)
        player.inventory.setItem(0, plugin.artifacts.create(first))
        player.inventory.setItem(1, plugin.artifacts.create(second))
        ArtifactMenu.open(plugin, player)
        assertTrue(click(player, hotbar(0), ClickType.LEFT).isCancelled)
        assertEquals(first, plugin.artifacts.equipped(player)[ArtifactSlot.PLUME])
        assertEquals(listOf(second), held())
        assertFalse(plugin.artifacts.isArtifact(player.openInventory.topInventory.getItem(12)))
        click(player, hotbar(1), ClickType.SHIFT_LEFT)
        assertEquals(second, plugin.artifacts.equipped(player)[ArtifactSlot.PLUME])
        assertEquals(listOf(first), held())
        click(player, 12, ClickType.RIGHT)
        assertEquals(16, plugin.artifacts.equipped(player)[ArtifactSlot.PLUME]?.level)
        player.level = 12
        repeat(2) { click(player, 12, ClickType.RIGHT) }
        assertEquals(20, plugin.artifacts.equipped(player)[ArtifactSlot.PLUME]?.level)
        assertEquals(7, player.level)
        val filled = (0 until 36).filter { player.inventory.getItem(it) == null }.onEach { player.inventory.setItem(it, ItemStack(Material.STONE)) }
        click(player, 12, ClickType.LEFT)
        assertNotNull(plugin.artifacts.equipped(player)[ArtifactSlot.PLUME])
        player.inventory.setItem(filled.first(), null)
        click(player, 12, ClickType.LEFT)
        assertTrue(plugin.artifacts.equipped(player).isEmpty())
        assertEquals(2, held().size)
    }

    @Test fun `health and mastery follow equipped pieces`() {
        val player = server.addPlayer()
        val health = player.getAttribute(Attribute.MAX_HEALTH)!!
        val base = health.value
        equip(player, piece(ArtifactSlot.FLOWER, ArtifactStat.HEALTH), piece(ArtifactSlot.SANDS, ArtifactStat.ELEMENTAL_MASTERY, "crimson_witch"))
        assertEquals(base + 10, health.value)
        assertEquals(90, plugin.equipment.total(player, Element.PYRO, 10))
        plugin.reloadAll()
        assertEquals(base + 10, health.value)
        plugin.artifacts.setEquipped(player, ArtifactSlot.FLOWER, null)
        assertEquals(base, health.value)
        equip(player, piece(ArtifactSlot.FLOWER, ArtifactStat.HEALTH))
        server.pluginManager.disablePlugin(plugin)
        assertEquals(base, health.value)
    }

    @Test fun `melee and projectile hits use artifact damage with a launch snapshot`() {
        val world = server.addSimpleWorld("combat")
        val target = world.spawnEntity(Location(world, 0.0, 80.0, 0.0), EntityType.COW) as Cow
        val player = server.addPlayer()
        equip(player, piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK), piece(ArtifactSlot.GOBLET, ArtifactStat.PHYSICAL_DAMAGE, "crimson_witch"))
        fun hit(damager: org.bukkit.entity.Entity, cause: DamageCause) =
            EntityDamageByEntityEvent(damager, target, cause, 10.0).also(server.pluginManager::callEvent).damage
        assertEquals(15.6, hit(player, DamageCause.ENTITY_ATTACK), 1e-9)
        val arrow = world.spawnEntity(player.location, EntityType.ARROW) as Arrow
        arrow.shooter = player
        val bow = ItemStack(Material.BOW)
        server.pluginManager.callEvent(EntityShootBowEvent(player, bow, ItemStack(Material.ARROW), arrow, EquipmentSlot.HAND, 1f, true))
        ArtifactSlot.entries.forEach { plugin.artifacts.setEquipped(player, it, null) }
        assertEquals(10.0, hit(player, DamageCause.ENTITY_ATTACK), 1e-9)
        assertEquals(15.6, hit(arrow, DamageCause.PROJECTILE), 1e-9)
    }

    @Test fun `resistance reduces matching incoming damage only`() {
        val player = server.addPlayer()
        equip(player, piece(ArtifactSlot.FLOWER, ArtifactStat.HEALTH, "lavawalker"), piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK, "lavawalker"))
        fun taken(cause: DamageCause) = EntityDamageEvent(player, cause, 10.0).also(server.pluginManager::callEvent).damage
        assertEquals(6.0, taken(DamageCause.LAVA), 1e-9)
        assertEquals(10.0, taken(DamageCause.LIGHTNING), 1e-9)
        assertEquals(10.0, taken(DamageCause.FALL), 1e-9)
    }

    @Test fun `drop tables honour chance looting stars and sets`() {
        val random = Random(3)
        val drops = rules.drops
        assertNull(drops.table(EntityType.COW, false))
        assertEquals(drops.default, drops.table(EntityType.ZOMBIE, true))
        assertEquals(drops.default.stars, drops.table(EntityType.BLAZE, true)!!.stars)
        fun rate(looting: Int) = (1..20000).count { rules.rollDrop(drops.default, looting, random) != null } / 200.0
        assertEquals(2.0, rate(0), 0.5)
        assertEquals(3.5, rate(3), 0.6)
        val guardian = drops.table(EntityType.ELDER_GUARDIAN, true)!!.copy(chance = 100.0)
        val rolled = List(2000) { rules.rollDrop(guardian, 0, random)!! }
        assertEquals(setOf("heart_of_depth"), rolled.map { it.set }.toSet())
        assertEquals(setOf(4, 5), rolled.map { it.stars }.toSet())
        assertEquals(0.25, rolled.count { it.stars == 5 } / 2000.0, 0.05)
        assertNull(rules.rollDrop(guardian.copy(chance = 0.0), 3, random))
    }

    @Test fun `only player kills of eligible mobs add a drop`() {
        val file = File(plugin.dataFolder, "artifacts.yml")
        // MockBukkit cannot tell whether a mob came from a spawner, so allow both here.
        YamlConfiguration.loadConfiguration(file).apply { set("drops.chance", 100); set("drops.spawner-mobs", true) }.save(file)
        plugin.reloadAll()
        val world = server.addSimpleWorld("drops")
        val player = server.addPlayer()
        player.inventory.setItemInMainHand(ItemStack(Material.IRON_SWORD))
        fun drops(type: EntityType, killer: Player?, prepare: (org.bukkit.entity.LivingEntity) -> Unit = {}): Int {
            val mob = world.spawnEntity(Location(world, 0.0, 80.0, 0.0), type) as org.bukkit.entity.LivingEntity
            mob.killer = killer
            prepare(mob)
            val source = org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.GENERIC).build()
            val event = org.bukkit.event.entity.EntityDeathEvent(mob, source, mutableListOf<ItemStack>())
            server.pluginManager.callEvent(event)
            return event.drops.count(plugin.artifacts::isArtifact)
        }
        assertEquals(1, drops(EntityType.ZOMBIE, player))
        assertEquals(0, drops(EntityType.ZOMBIE, null))
        assertEquals(0, drops(EntityType.COW, player))
        assertEquals(0, drops(EntityType.ZOMBIE, player) { plugin.markTemporary(it) })
        world.setGameRule(org.bukkit.GameRules.MOB_DROPS, false)
        assertEquals(0, drops(EntityType.ZOMBIE, player))
    }

    @Test fun `give command checks permission and placeholders report artifacts`() {
        val player = server.addPlayer()
        server.dispatchCommand(player, "genshin giveartifact crimson_witch plume")
        assertTrue(player.inventory.contents.all { it == null })
        player.isOp = true
        server.dispatchCommand(player, "genshin giveartifact crimson_witch plume ${player.name} 4")
        val item = player.inventory.contents.filterNotNull().single()
        assertEquals(4, plugin.artifacts.read(item)?.stars)
        assertTrue(plugin.items.isPluginItem(item))
        val expansion = GenshinExpansion(plugin)
        assertTrue(expansion.onRequest(player, "artifact_sets")!!.contains("none"))
        equip(player, piece(ArtifactSlot.FLOWER, ArtifactStat.HEALTH), piece(ArtifactSlot.PLUME, ArtifactStat.ATTACK))
        assertEquals("2", expansion.onRequest(player, "artifact_count"))
        assertTrue(expansion.onRequest(player, "artifact_sets")!!.contains("Gladiator's Finale"))
        assertEquals("38%", expansion.onRequest(player, "artifact_stat_attack"))
        assertNull(expansion.onRequest(player, "artifact_stat_luck"))
    }
}
