package net.azisaba.itemFinder.util

import io.papermc.paper.adventure.PaperAdventure
import net.azisaba.itemFinder.ItemFinder
import net.kyori.adventure.text.event.HoverEvent
import org.bukkit.Bukkit
import org.bukkit.ChunkSnapshot
import org.bukkit.Material
import org.bukkit.block.BlockState
import org.bukkit.block.Chest
import org.bukkit.block.DoubleChest
import org.bukkit.craftbukkit.inventory.CraftItemStack
import org.bukkit.inventory.DoubleChestInventory
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.BlockStateMeta
import java.time.LocalDateTime
import java.util.Base64
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CompletableFuture
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

object Util {
    private fun ItemStack.toNMS() = (this as CraftItemStack).handle

    fun ItemStack.toHoverEvent() =
        HoverEvent.showItem(this.type, this.amount.coerceAtMost(99), PaperAdventure.asAdventure(this.toNMS().componentsPatch))

    fun <R> (() -> R).runOnMain(): CompletableFuture<R> {
        if (Bukkit.isPrimaryThread()) return CompletableFuture.completedFuture(this())
        val future = CompletableFuture<R>()
        Bukkit.getScheduler().runTask(
            ItemFinder.instance,
            Runnable {
                future.complete(this())
            }
        )
        return future
    }

    fun ChunkSnapshot.getBlockState(
        x: Int,
        y: Int,
        z: Int,
    ): CompletableFuture<BlockState?> {
        val world = Bukkit.getWorld(this.worldName) ?: return CompletableFuture.completedFuture(null)
        return { world.getBlockAt(this.x * 16 + x, y, this.z * 16 + z).state }.runOnMain()
    }

    infix fun String?.or(another: String) = if (this.isNullOrBlank()) another else this

    fun Double.wellRound() = (this * 100.0).roundToInt() / 100.0

    fun String.encodeBase64(): String = Base64.getEncoder().encodeToString(this.toByteArray())

    fun String.decodeBase64() = String(Base64.getDecoder().decode(this))

    fun InventoryHolder.check(): Map<ItemStack, Int> {
        val inventory = this.inventory
        val holder = { inventory.holder }.runOnMain().join()
        if (this is Chest && inventory is DoubleChestInventory && holder is DoubleChest) {
            if ((holder.leftSide as? Chest)?.location == this.location) {
                return inventory.leftSide.check()
            }
            if ((holder.rightSide as? Chest)?.location == this.location) {
                return inventory.rightSide.check()
            }
        }
        return this.inventory.check()
    }

    fun Inventory.check(): Map<ItemStack, Int> =
        { this.contents }
            .runOnMain()
            .join()
            .filterNotNull()
            .asIterable()
            .check()

    fun Iterable<ItemStack>.check(): Map<ItemStack, Int> {
        val map = mutableMapOf<ItemStack, Int>()
        forEach { itemStack ->
            @Suppress("UNNECESSARY_SAFE_CALL", "SAFE_CALL_WILL_CHANGE_NULLABILITY")
            itemStack?.check()?.forEach { (k, v) ->
                map.merge(k, v, Integer::sum)
            }
        }
        return map
    }

    fun ItemStack?.check(): Map<ItemStack, Int> {
        if (this == null || this.type == Material.AIR) return emptyMap()
        val map = mutableMapOf<ItemStack, Int>()
        map.merge(this.clone().apply { amount = 1 }, this.amount, Integer::sum)
        this.itemMeta?.let {
            if (it is BlockStateMeta && it.hasBlockState()) {
                it.blockState.let { bs ->
                    if (bs is InventoryHolder) {
                        bs.check().forEach { (t, u) -> map.merge(t, u * this.amount, Integer::sum) }
                    }
                }
            }
        }
        return map
    }

    fun getCurrentDateTimeAsString(): String {
        val zone = TimeZone.getDefault()
        val zoneName = zone.getDisplayName(false, TimeZone.SHORT, Locale.ENGLISH)
        val now = LocalDateTime.now(zone.toZoneId())
        val date = "${padStartZero(now.year, 4)}-${padStartZero(now.monthValue, 2)}-${padStartZero(now.dayOfMonth, 2)}"
        val time = "${padStartZero(now.hour, 2)}-${padStartZero(now.minute, 2)}-${padStartZero(now.second, 2)}"
        return "${date}_${time}_$zoneName"
    }

    private fun padStartZero(
        value: Int,
        len: Int,
    ): String {
        val str = value.toString()
        return "0".repeat(max(0, len - str.length)) + str
    }

    fun <T> List<T>.split(toSize: Int): List<List<T>> = chunked(ceil(size / toSize.toDouble()).toInt())
}
