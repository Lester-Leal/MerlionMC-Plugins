package xyz.merlionmchost.auth;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.Prediction;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * What a player who hasn't logged in yet is kept from seeing: where the real player is and what they carry. Like the
 * Paper plugin's Holding: their state is saved on the player first (Held), and only then is the inventory emptied and
 * the player moved to the world spawn. release() puts everything back. State already there on join (the server went
 * down while they were held) is their real state: kept.
 */
final class FabricHolding {
    static final int BLIND_TICKS = (MerlionMCAuthFabric.LOGIN_SECONDS + 30) * 20; // runs out on its own if anything goes wrong

    static final AttachmentType<Held> HELD = AttachmentRegistry.create(
            Identifier.fromNamespaceAndPath("merlionmcauth", "held"),
            b -> b.persistent(Held.CODEC).copyOnDeath());

    private FabricHolding() {}

    static boolean isHeld(ServerPlayer p) {
        return p.hasAttached(HELD);
    }

    /** Where held players wait: the world spawn, in the middle of its block. */
    static Vec3 limbo(ServerPlayer p) {
        BlockPos spawn = p.level().getServer().overworld().getRespawnData().pos();
        return new Vec3(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5);
    }

    static void hold(ServerPlayer p) {
        if (p.isPassenger()) p.stopRiding(); // a rejoin on a horse or boat could otherwise still steer it
        Inventory inv = p.getInventory();
        if (!isHeld(p)) {
            List<ItemStack> contents = new ArrayList<>(inv.getContainerSize());
            for (int i = 0; i < inv.getContainerSize(); i++) contents.add(inv.getItem(i).copy());
            MobEffectInstance blind = p.getEffect(MobEffects.BLINDNESS);
            p.setAttached(HELD, new Held(contents, p.isDeadOrDying() ? Optional.empty() : Optional.of(p.level().dimension()),
                    p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(), p.getAbilities().mayfly,
                    blind == null ? 0 : blind.getDuration(), blind == null ? 0 : blind.getAmplifier()));
        }
        // Saved first, emptied second.
        inv.clearContent();
        p.getAbilities().mayfly = true; // standing still in the air must not count as "flying" and kick them
        p.onUpdateAbilities();
        p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, BLIND_TICKS, 0, false, false, false));
        if (!p.isDeadOrDying()) {
            Vec3 at = limbo(p);
            p.teleportTo(p.level().getServer().overworld(), at.x, at.y, at.z, Set.of(), p.getYRot(), p.getXRot(), false);
        }
    }

    static void release(ServerPlayer p) {
        Held held = p.getAttached(HELD);
        if (held == null) return;
        Inventory inv = p.getInventory();
        // Anything they got meanwhile (an admin's /give) isn't lost: it goes back in after, or drops if full.
        List<ItemStack> meanwhile = new ArrayList<>();
        for (int i = 0; i < inv.getContainerSize(); i++) if (!inv.getItem(i).isEmpty()) meanwhile.add(inv.getItem(i).copy());
        inv.clearContent();
        for (int i = 0; i < held.inventory().size() && i < inv.getContainerSize(); i++) inv.setItem(i, held.inventory().get(i));
        for (ItemStack extra : meanwhile) if (!inv.add(extra)) p.drop(extra, false, Prediction.SERVER_ONLY);

        if (held.dimension().isPresent() && !p.isDeadOrDying()) {
            ServerLevel level = p.level().getServer().getLevel(held.dimension().get());
            if (level != null) p.teleportTo(level, held.x(), held.y(), held.z(), Set.of(), held.yaw(), held.pitch(), false);
        }
        p.getAbilities().mayfly = held.couldFly();
        if (!held.couldFly()) p.getAbilities().flying = false;
        p.onUpdateAbilities();
        p.removeEffect(MobEffects.BLINDNESS);
        if (held.blindTicks() > 0) p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, held.blindTicks(), held.blindAmplifier()));
        p.removeAttached(HELD);
    }
}
