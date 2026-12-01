package xyz.merlionmchost.badges.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Who really runs a command: /mmbadges claim and reload are only for the server console and RCON (MerlionMC). */
@Mixin(CommandSourceStack.class)
public interface SourceStackAccess {
    @Accessor("source")
    CommandSource merlionmcbadges$source();
}
