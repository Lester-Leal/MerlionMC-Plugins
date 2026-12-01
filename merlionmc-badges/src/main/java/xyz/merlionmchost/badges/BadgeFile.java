package xyz.merlionmchost.badges;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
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
    private Map<String, String> players = Map.of();
    private String packUrl = "";
    private String packSha1 = "";
    private String salt = "";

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
        packUrl = yml.getString("pack.url", "").trim();
        packSha1 = yml.getString("pack.sha1", "").trim().toLowerCase(Locale.ROOT);
        salt = yml.getString("salt", "");
        return true;
    }

    String byUuid(UUID id) {
        return players.get(hash(id.toString()));
    }

    String byName(String name) {
        return players.get(hash("name:" + name.toLowerCase(Locale.ROOT)));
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
