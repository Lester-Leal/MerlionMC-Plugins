package xyz.merlionmchost.badges;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * badges.yml, written by MerlionMC (orchestrator badgetags.ts) before each start: the salt, the icon pack, players'
 * badges and the staff list, keyed by a salted hash so the file doesn't reveal who is linked. Fabric has no YAML
 * library, and MerlionMC always writes the same simple shape, so it's read line by line. Reread when it changes.
 */
final class BadgeFile {
    private static final Pattern VALUE = Pattern.compile("^(\\s*)([A-Za-z0-9_.:-]+|'[^']*'):\\s*'?([^']*)'?\\s*$");
    private static final Pattern ITEM = Pattern.compile("^\\s*-\\s*'?([0-9a-fA-F]+)'?\\s*$");

    private final Path file;
    private long loadedAt = -1;
    // Read from the chat thread too: each refresh swaps in new values whole.
    private volatile Map<String, String> players = Map.of();
    private volatile Set<String> staff = Set.of();
    private volatile String salt = "";
    private volatile String packUrl = "";
    private volatile String packSha1 = "";
    private volatile boolean packRequired;

    BadgeFile(Path file) {
        this.file = file;
    }

    /** Reads the file again if it changed since the last read. True when it did. */
    boolean refresh() {
        long modified;
        List<String> lines;
        try {
            modified = Files.exists(file) ? Files.getLastModifiedTime(file).toMillis() : 0;
            if (modified == loadedAt) return false;
            lines = modified == 0 ? List.of() : Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return false;
        }
        loadedAt = modified;
        Map<String, String> nextPlayers = new HashMap<>();
        Set<String> nextStaff = new HashSet<>();
        String section = "", nextSalt = "", url = "", sha1 = "";
        boolean required = false;
        for (String line : lines) {
            if (line.isBlank() || line.trim().startsWith("#")) continue;
            Matcher item = ITEM.matcher(line);
            if (item.matches()) {
                if (section.equals("staff")) nextStaff.add(item.group(1).toLowerCase(Locale.ROOT));
                continue;
            }
            Matcher m = VALUE.matcher(line);
            if (!m.matches()) continue;
            String key = m.group(2).replace("'", ""), value = m.group(3).trim();
            if (m.group(1).isEmpty()) {
                section = key;
                if (key.equals("salt")) nextSalt = value;
                continue;
            }
            switch (section) {
                case "pack" -> {
                    if (key.equals("url")) url = value;
                    if (key.equals("sha1")) sha1 = value.toLowerCase(Locale.ROOT);
                    if (key.equals("required")) required = value.equals("true");
                }
                case "players" -> {
                    if (Glyphs.of(value) != null) nextPlayers.put(key.toLowerCase(Locale.ROOT), value);
                }
                default -> {}
            }
        }
        players = nextPlayers;
        staff = nextStaff;
        salt = nextSalt;
        packUrl = url;
        packSha1 = sha1;
        packRequired = required;
        return true;
    }

    String byUuid(UUID id) {
        return players.get(hash(id.toString()));
    }

    String byName(String name) {
        return players.get(hash("name:" + name.toLowerCase(Locale.ROOT)));
    }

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

    /** The owner's switch: players who decline the icon pack can't join. */
    boolean packRequired() {
        return packRequired;
    }

    String packUrl() {
        return packUrl;
    }

    /** The pack's SHA-1 (40 hex characters), or null when it's missing or malformed. */
    String packSha1() {
        return packSha1.matches("[0-9a-f]{40}") ? packSha1 : null;
    }

    int size() {
        return players.size();
    }
}
