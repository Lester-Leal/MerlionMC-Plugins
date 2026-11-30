package xyz.merlionmchost.auth;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Optional;

/**
 * What hold() saved about a player who hasn't logged in: their real inventory, where they were, whether they could
 * fly, and blindness they already had. Stored on the player itself (Fabric data attachment), so it's written in the
 * same player file as the emptied inventory: a crash can't lose items (FabricHolding).
 */
record Held(List<ItemStack> inventory, Optional<ResourceKey<Level>> dimension, double x, double y, double z, float yaw, float pitch,
            boolean couldFly, int blindTicks, int blindAmplifier) {
    static final Codec<Held> CODEC = RecordCodecBuilder.create(i -> i.group(
            ItemStack.OPTIONAL_CODEC.listOf().fieldOf("inventory").forGetter(Held::inventory),
            Level.RESOURCE_KEY_CODEC.optionalFieldOf("dimension").forGetter(Held::dimension),
            Codec.DOUBLE.fieldOf("x").forGetter(Held::x),
            Codec.DOUBLE.fieldOf("y").forGetter(Held::y),
            Codec.DOUBLE.fieldOf("z").forGetter(Held::z),
            Codec.FLOAT.fieldOf("yaw").forGetter(Held::yaw),
            Codec.FLOAT.fieldOf("pitch").forGetter(Held::pitch),
            Codec.BOOL.fieldOf("couldFly").forGetter(Held::couldFly),
            Codec.INT.optionalFieldOf("blindTicks", 0).forGetter(Held::blindTicks),
            Codec.INT.optionalFieldOf("blindAmplifier", 0).forGetter(Held::blindAmplifier)
    ).apply(i, Held::new));
}
