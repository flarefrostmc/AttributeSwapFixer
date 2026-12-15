package com.example.attributeswapfixer;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class AttributeSwapFixerPlugin extends JavaPlugin implements Listener {

    private static final String TARGET_NAME = "Gravity";
    private static final double SMASH_DAMAGE = 20.0;
    private static final double FIXED_BASE_ATTACK_DAMAGE = 6.0;
    private static final double SWAP_ATTACK_SPEED_BOOST = 1000.0;
    private static final long SWAP_WINDOW_TICKS = 20L;

    // Wind-charge style launch tuning (works on ground and mid-air, no cooldown)
    private static final double WIND_LAUNCH_UPWARD_VELOCITY = 1.05;
    private static final double WIND_LAUNCH_FORWARD_VELOCITY = 0.35;

    private final Map<UUID, BukkitTask> pendingBoostClearTasks = new HashMap<>();

    private NamespacedKey gravityTagKey;
    private NamespacedKey fixedAttackDamageKey;
    private NamespacedKey swapAttackSpeedKey;

    @Override
    public void onEnable() {
        this.gravityTagKey = new NamespacedKey(this, "gravity_mace");
        this.fixedAttackDamageKey = new NamespacedKey(this, "fixed_attack_damage");
        this.swapAttackSpeedKey = new NamespacedKey(this, "swap_attack_speed_boost");

        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        for (BukkitTask task : pendingBoostClearTasks.values()) {
            task.cancel();
        }
        pendingBoostClearTasks.clear();

        for (Player player : Bukkit.getOnlinePlayers()) {
            clearSwapAttackSpeedBoost(player);
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can run this command.");
            return true;
        }

        ItemStack mace = new ItemStack(Material.MACE);
        enforceFixedMeta(mace);
        player.getInventory().addItem(mace);
        player.sendMessage(Component.text("Given a fixed Gravity Mace.", NamedTextColor.GREEN));
        return true;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHotbarSwitch(PlayerItemHeldEvent event) {
        armSwapAttackSpeedBoost(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHandSwap(PlayerSwapHandItemsEvent event) {
        armSwapAttackSpeedBoost(event.getPlayer());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        BukkitTask task = pendingBoostClearTasks.remove(uuid);
        if (task != null) {
            task.cancel();
        }
        clearSwapAttackSpeedBoost(event.getPlayer());
    }

    private void armSwapAttackSpeedBoost(Player player) {
        AttributeInstance attr = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attr == null) {
            return;
        }

        clearSwapAttackSpeedBoost(player);

        AttributeModifier boost = new AttributeModifier(
                swapAttackSpeedKey,
                SWAP_ATTACK_SPEED_BOOST,
                AttributeModifier.Operation.ADD_NUMBER
        );
        attr.addTransientModifier(boost);

        UUID uuid = player.getUniqueId();
        BukkitTask existing = pendingBoostClearTasks.remove(uuid);
        if (existing != null) {
            existing.cancel();
        }

        BukkitTask task = Bukkit.getScheduler().runTaskLater(this, () -> {
            pendingBoostClearTasks.remove(uuid);
            Player online = Bukkit.getPlayer(uuid);
            if (online != null) {
                clearSwapAttackSpeedBoost(online);
            }
        }, SWAP_WINDOW_TICKS);

        pendingBoostClearTasks.put(uuid, task);
    }

    private void clearSwapAttackSpeedBoost(Player player) {
        AttributeInstance attr = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attr == null) {
            return;
        }

        for (AttributeModifier mod : attr.getModifiers()) {
            if (mod.getKey().equals(swapAttackSpeedKey)) {
                attr.removeModifier(mod);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player attacker)) {
            return;
        }

        clearSwapAttackSpeedBoost(attacker);
        BukkitTask task = pendingBoostClearTasks.remove(attacker.getUniqueId());
        if (task != null) {
            task.cancel();
        }

        ItemStack weapon = attacker.getInventory().getItemInMainHand();
        if (!isGravityMace(weapon)) {
            return;
        }

        enforceFixedMeta(weapon);

        boolean isFallingSmash = !attacker.isOnGround() && attacker.getFallDistance() > 0.0f;
        if (isFallingSmash) {
            event.setDamage(SMASH_DAMAGE);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }

        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }

        ItemStack item = event.getItem();
        if (!isGravityMace(item)) {
            return;
        }

        enforceFixedMeta(item);
        launchLikeWindCharge(event.getPlayer());
    }

    private void launchLikeWindCharge(Player player) {
        Vector horizontalLook = player.getLocation().getDirection().setY(0.0);
        if (horizontalLook.lengthSquared() > 0.0001) {
            horizontalLook.normalize().multiply(WIND_LAUNCH_FORWARD_VELOCITY);
        } else {
            horizontalLook = new Vector(0.0, 0.0, 0.0);
        }

        Vector launchVelocity = new Vector(
                horizontalLook.getX(),
                WIND_LAUNCH_UPWARD_VELOCITY,
                horizontalLook.getZ()
        );

        player.setVelocity(launchVelocity);
        player.setFallDistance(0.0f);

        Location loc = player.getLocation();
        player.getWorld().spawnParticle(Particle.GUST, loc, 8, 0.25, 0.15, 0.25, 0.02);
        player.getWorld().playSound(loc, Sound.ENTITY_WIND_CHARGE_THROW, 1.0f, 1.0f);
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        ItemStack current = event.getCurrentItem();
        if (isGravityMace(current)) {
            enforceFixedMeta(current);
        }
    }

    private boolean isGravityMace(ItemStack item) {
        if (item == null || item.getType() != Material.MACE || !item.hasItemMeta()) {
            return false;
        }

        ItemMeta meta = item.getItemMeta();
        if (meta.getPersistentDataContainer().has(gravityTagKey, PersistentDataType.BYTE)) {
            return true;
        }

        if (!meta.hasDisplayName()) {
            return false;
        }

        String plainName = PlainTextComponentSerializer.plainText().serialize(meta.displayName());
        return TARGET_NAME.equals(plainName);
    }

    private void enforceFixedMeta(ItemStack item) {
        if (item == null || item.getType() != Material.MACE) {
            return;
        }

        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }

        meta.getPersistentDataContainer().set(gravityTagKey, PersistentDataType.BYTE, (byte) 1);
        meta.displayName(
                Component.text(TARGET_NAME, NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false)
        );

        if (meta.hasAttributeModifiers()) {
            meta.removeAttributeModifier(Attribute.ATTACK_DAMAGE);
        }

        AttributeModifier fixedModifier = new AttributeModifier(
                fixedAttackDamageKey,
                FIXED_BASE_ATTACK_DAMAGE,
                AttributeModifier.Operation.ADD_NUMBER,
                EquipmentSlotGroup.MAINHAND
        );
        meta.addAttributeModifier(Attribute.ATTACK_DAMAGE, fixedModifier);

        item.setItemMeta(meta);
    }
}
