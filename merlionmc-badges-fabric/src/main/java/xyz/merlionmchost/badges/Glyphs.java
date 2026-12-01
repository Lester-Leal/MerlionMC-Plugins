package xyz.merlionmchost.badges;

import java.util.List;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.resources.Identifier;

/** Each badge's icon: a private-use character in the font "merlionmc:badges" (pack/build-pack.mjs draws them). */
final class Glyphs {
    /** Same order as BADGES in pack/build-pack.mjs: the first is U+E100. */
    static final List<String> ORDER = List.of(
            "staff", "founding", "early", "creator", "champion", "bughunter", "veteran1y", "veteran6m", "veteran3m",
            "supporter", "upvoter", "booster", "booster3m", "booster6m", "booster1y");
    static final FontDescription FONT = new FontDescription.Resource(Identifier.fromNamespaceAndPath("merlionmc", "badges"));
    /** The wide STAFF pill shown before staff members' chat messages. */
    static final String STAFF_PILL = new String(Character.toChars(0xE200));

    private Glyphs() {}

    /** The badge's character, or null for an id this version doesn't know. */
    static String of(String badge) {
        int i = ORDER.indexOf(badge);
        return i < 0 ? null : new String(Character.toChars(0xE100 + i));
    }
}
