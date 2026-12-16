package net.azisaba.itemFinder.listener

import net.azisaba.itemFinder.ItemFinder
import net.azisaba.itemFinder.util.Util.check
import net.azisaba.itemFinder.util.Util.getBlockState
import net.azisaba.itemFinder.util.Util.runOnMain
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.minecraft.core.NonNullList
import net.minecraft.nbt.CompoundTag
import net.minecraft.util.ProblemReporter
import net.minecraft.world.ContainerHelper
import net.minecraft.world.level.storage.TagValueInput
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.ChunkSnapshot
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.command.CommandSender
import org.bukkit.craftbukkit.CraftWorld
import org.bukkit.craftbukkit.inventory.CraftItemStack
import org.bukkit.entity.EntityType
import org.bukkit.entity.ItemFrame
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import xyz.acrylicstyle.storageBox.utils.StorageBox
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

object ScanChunkListener : Listener {
    var enabled = false
    val chunkScannerExecutor = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors() * 4)!!

    @EventHandler
    fun onChunkLoad(e: ChunkLoadEvent) {
        if (ItemFinder.instance.config.getBoolean(
                "removeItem",
                false,
            ) && !ItemFinder.seen.getOrPut(e.chunk.world.name) { mutableListOf() }.contains(e.chunk.x to e.chunk.z)
        ) {
            e.chunk.entities.forEach { entity ->
                if (entity.type == EntityType.ITEM) entity.remove()
            }
        }
        if (!enabled || e.isNewChunk) return
        checkChunkAsync(e.chunk) { item, amount, _ ->
            StorageBox.getStorageBox(item).let { box ->
                val vanillaItem = box?.type?.let { ItemStack(it) }
                ItemFinder.itemsToFind.any { itemStack ->
                    if (vanillaItem?.isSimilar(itemStack) == true && box.amount >= itemStack.amount) {
                        amount.set(box.amount)
                        true
                    } else {
                        item.isSimilar(itemStack) && amount.get() >= itemStack.amount
                    }
                }
            }
        }
    }

    fun checkChunkAsync(
        chunk: Chunk,
        sender: CommandSender? = null,
        andThen: () -> Unit = {
        },
        predicate: (item: ItemStack, amount: AtomicLong, location: Location) -> Boolean,
    ): Future<*> {
        if (ItemFinder.seen
                .getOrPut(chunk.world.name) { mutableListOf() }
                .contains(chunk.x to chunk.z)
        ) {
            CompletableFuture.completedFuture(null)
        }
        val wasLoaded = chunk.isLoaded

        val snapshot =
            {
                if (!wasLoaded) chunk.load()
                val check: (map: Map<ItemStack, Int>, loc: Location) -> Unit = { map, loc ->
                    map.forEach { (item, origAmount) ->
                        val amount = AtomicLong(origAmount.toLong())
                        if (predicate(item, amount, loc)) {
                            val x = loc.blockX
                            val y = loc.blockY
                            val z = loc.blockZ
                            val text =
                                Component.empty()
                                    .append(Component.text("[", NamedTextColor.GOLD))
                                    .append(item.displayName())
                                    .append(Component.text("]", NamedTextColor.GOLD))
                                    .append(Component.text("x$amount ", NamedTextColor.GOLD))
                                    .append(Component.text("が以下の座標から見つかりました:", NamedTextColor.GOLD))
                            val posText =
                                Component.empty()
                                    .append(Component.text("X: ", NamedTextColor.GREEN))
                                    .append(Component.text(x, NamedTextColor.GOLD))
                                    .append(Component.text(", Y: ", NamedTextColor.GREEN))
                                    .append(Component.text(y, NamedTextColor.GOLD))
                                    .append(Component.text(", Z: ", NamedTextColor.GREEN))
                                    .append(Component.text(z, NamedTextColor.GOLD))
                                    .hoverEvent(HoverEvent.showText(Component.text("クリックでテレポート")))
                                    .clickEvent(ClickEvent.runCommand("/tppos $x $y $z 0 0 ${chunk.world.name}"))
                            notify(sender, text, posText)
                        }
                    }
                }
                chunk.entities.filter { it is InventoryHolder && it !is Player }.forEach {
                    check((it as InventoryHolder).check(), it.location)
                }
                chunk.entities.filterIsInstance<ItemFrame>().forEach { itemFrame ->
                    check(itemFrame.item.check(), itemFrame.location)
                }
                val snapshot = chunk.getChunkSnapshot(true, false, false)
                if (!wasLoaded) chunk.unload()
                snapshot
            }.runOnMain().join()
        return chunkScannerExecutor.submit {
            try {
                { checkChunk(snapshot, sender, predicate) }.runOnMain().join()
                andThen()
            } catch (e: Exception) {
                ItemFinder.instance.logger.warning("Could not check chunk ${chunk.x to chunk.z}")
                e.printStackTrace()
            }
        }
    }

    fun checkChunk(
        snapshot: ChunkSnapshot,
        sender: CommandSender? = null,
        predicate: (item: ItemStack, amount: AtomicLong, location: Location) -> Boolean,
    ) {
        if (ItemFinder.seen.getOrPut(snapshot.worldName) { mutableListOf() }.contains(snapshot.x to snapshot.z)) return
        ItemFinder.seen[snapshot.worldName]!!.add(snapshot.x to snapshot.z)
        for (x in 0..15) {
            for (z in 0..15) {
                // cap at 255, for now
                val maxY = min(255, snapshot.getHighestBlockYAt(x, z))
                for (y in 0..maxY) {
                    val data = snapshot.getBlockData(x, y, z)
                    if (
                        !data::class.java.name.contains("Chest") &&
                        !data::class.java.name.contains("ShulkerBox") &&
                        !data::class.java.name.contains("Barrel") &&
                        !data::class.java.name.contains("Furnace") && // BlastFurnace
                        !data::class.java.name.contains("Hopper") &&
                        !data::class.java.name.contains("Dropper") &&
                        !data::class.java.name.contains("Dispenser") &&
                        !data::class.java.name.contains("Smoker")
                    ) {
                        continue
                    }
                    val state = snapshot.getBlockState(x, y, z).join()
                    if (state !is InventoryHolder) continue
                    state.check().forEach { (item, origAmount) ->
                        val amount = AtomicLong(origAmount.toLong())
                        if (predicate(item, amount, state.location)) {
                            val absX = snapshot.x * 16 + x
                            val absZ = snapshot.z * 16 + z
                            val text =
                                Component.empty()
                                    .append(Component.text("[", NamedTextColor.GOLD))
                                    .append(item.displayName())
                                    .append(Component.text("]", NamedTextColor.GOLD))
                                    .append(Component.text("x$amount ", NamedTextColor.GOLD))
                                    .append(Component.text("が以下の座標から見つかりました:", NamedTextColor.GOLD))
                            val posText =
                                Component.empty()
                                    .append(Component.text("X: ", NamedTextColor.GREEN))
                                    .append(Component.text(absX, NamedTextColor.GOLD))
                                    .append(Component.text(", Y: ", NamedTextColor.GREEN))
                                    .append(Component.text(y, NamedTextColor.GOLD))
                                    .append(Component.text(", Z: ", NamedTextColor.GREEN))
                                    .append(Component.text(absZ, NamedTextColor.GOLD))
                                    .hoverEvent(HoverEvent.showText(Component.text("クリックでテレポート")))
                                    .clickEvent(ClickEvent.runCommand("/tppos $absX $y $absZ 0 0 ${snapshot.worldName}"))
                            notify(sender, text, posText)
                        }
                    }
                }
            }
        }
    }

    fun checkChunk(
        world: World,
        root: CompoundTag,
        sender: CommandSender? = null,
        predicate: (item: ItemStack, amount: AtomicLong, location: Location) -> Boolean,
    ) {
        root
            .getList("block_entities")
            .get()
            .filterIsInstance<CompoundTag>()
            .forEach { blockEntity ->
                val itemsListTag = blockEntity.getList("Items").orElse(null)
                if (itemsListTag?.isEmpty != false) return@forEach
                val nmsItems = NonNullList.withSize(54, net.minecraft.world.item.ItemStack.EMPTY)
                val valueInput = TagValueInput.create(ProblemReporter.DISCARDING, (world as CraftWorld).handle.registryAccess(), blockEntity)
                ContainerHelper.loadAllItems(valueInput, nmsItems)
                val x = blockEntity.getIntOr("x", 0)
                val y = blockEntity.getIntOr("y", 0)
                val z = blockEntity.getIntOr("z", 0)
                val bukkitItems = nmsItems.map { CraftItemStack.asBukkitCopy(it) }
                bukkitItems.check().forEach { (item, origAmount) ->
                    val amount = AtomicLong(origAmount.toLong())
                    if (predicate(item, amount, Location(world, x.toDouble(), y.toDouble(), z.toDouble()))) {
                        val text =
                            Component.empty()
                                .append(Component.text("[", NamedTextColor.GOLD))
                                .append(item.displayName())
                                .append(Component.text("]", NamedTextColor.GOLD))
                                .append(Component.text("x$amount ", NamedTextColor.GOLD))
                                .append(Component.text("が以下の座標から見つかりました:", NamedTextColor.GOLD))
                        val posText =
                            Component.empty()
                                .append(Component.text("X: ", NamedTextColor.GREEN))
                                .append(Component.text(x, NamedTextColor.GOLD))
                                .append(Component.text(", Y: ", NamedTextColor.GREEN))
                                .append(Component.text(y, NamedTextColor.GOLD))
                                .append(Component.text(", Z: ", NamedTextColor.GREEN))
                                .append(Component.text(z, NamedTextColor.GOLD))
                                .hoverEvent(HoverEvent.showText(Component.text("クリックでテレポート")))
                                .clickEvent(ClickEvent.runCommand("/tppos $x $y $z 0 0 ${world.name}"))
                        notify(sender, text, posText)
                    }
                }
            }
    }

    private fun notify(
        sender: CommandSender? = null,
        vararg components: Component,
    ) {
        if (sender == null) {
            Bukkit
                .getOnlinePlayers()
                .filter { it.hasPermission("itemfinder.notify") }
                .forEach { p -> components.forEach { p.sendMessage(it) } }
            components.forEach { Bukkit.getConsoleSender().sendMessage(it) }
        } else {
            components.forEach {
                sender.sendMessage(it)
                Bukkit.getConsoleSender().sendMessage(it)
            }
        }
    }
}
