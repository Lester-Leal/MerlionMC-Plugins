package xyz.merlionmchost.badges;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * badges.yml, written by MerlionMC: who shows which badge, and where the icon pack is. Reread when it changes. Players are
 * listed by a salted hash of their key (UUID, or name:<name>), so the file doesn't reveal who is linked to MerlionMC.
 */
final class BadgeFile {
    private final File file;
    private long loadedAt = -1;
    // Read from the chat thread too: each refresh swaps in new values whole.
    private volatile Map<String, String> players = Map.of();
    private volatile Set<String> staff = Set.of();
    private String packUrl = "";
    private String packSha1 = "";
    private volatile String salt = "";
    private volatile boolean packRequired;

    BadgeFile(File file) {
        this.file = file;
    }

    /** Reads the file again if it changed since the last read. True when it did. */
    boolean refresh() {
        long modified = file.lastModified();
        if (modified == loadedAt) return false;
        loadedAt = modified;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        Map<String, String> next = new HashMap<>();
        ConfigurationSection section = yml.getConfigurationSection("players");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                String badge = section.getString(key, "");
                if (Glyphs.of(badge) != null) next.put(key.toLowerCase(Locale.ROOT), badge);
            }
        }
        players = next;
        Set<String> nextStaff = new HashSet<>();
        for (String key : yml.getStringList("staff")) nextStaff.add(key.toLowerCase(Locale.ROOT));
        staff = nextStaff;
        packUrl = yml.getString("pack.url", "").trim();
        packSha1 = yml.getString("pack.sha1", "").trim().toLowerCase(Locale.ROOT);
        salt = yml.getString("salt", "");
        packRequired = yml.getBoolean("pack.required", false);
        return true;
    }

    String byUuid(UUID id) {
        return players.get(hash(id.toString()));
    }

    String byName(String name) {
        return players.get(hash("name:" + name.toLowerCase(Locale.ROOT)));
    }

    /** MerlionMC staff (shown with the STAFF pill in chat), listed like players. */
    boolean staffByUuid(UUID id) {
        return staff.contains(hash(id.toString()));
    }

    boolean staffByName(String name) {
        return staff.contains(hash("name:" + name.toLowerCase(Locale.ROOT)));
    }

    /** First 32 hex characters of SHA-256(salt + ":" + key): the same as badgetags.ts in MerlionMC. */
    private String hash(String key) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((salt + ":" + key).getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 16; i++) out.append(String.format("%02x", d[i]));
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has SHA-256
        }
    }

    boolean packRequired() {
        return packRequired;
    }

    String packUrl() {
        return packUrl;
    }

    /** The pack's SHA-1 as 20 bytes, or null when it's missing or malformed. */
    byte[] packHash() {
        if (!packSha1.matches("[0-9a-f]{40}")) return null;
        byte[] out = new byte[20];
        for (int i = 0; i < 20; i++) out[i] = (byte) Integer.parseInt(packSha1.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    int size() {
        return players.size();
    }
}
