package com.yumo233.yumoai.memory;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 本地记忆。个人偏好按玩家保存，世界条目和摘要按玩家及世界保存。 */
final class MemoryStore {
    static final int MAX_ITEM_LENGTH = 300;
    static final int MAX_SUMMARY_LENGTH = 2_000;
    static final int MAX_ITEMS_PER_SCOPE = 32;

    private static final int FORMAT_VERSION = 1;
    private static final int MAX_FILE_BYTES = 128 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectReader READER = JSON.reader().with(
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    // 同一客户端切换世界时，多个实例也可能读写同一份个人偏好。
    private static final Object FILE_LOCK = new Object();

    private final Scope preferences;
    private final Scope world;

    MemoryStore(Path root, String player, String world) {
        if (root == null || player == null || player.isBlank() || world == null) {
            throw new IllegalArgumentException("记忆目录、玩家和世界标识无效。");
        }
        Path playerDir = root.toAbsolutePath().normalize().resolve("player-" + pathKey(player));
        this.preferences = new Scope(playerDir.resolve("preferences.json"), true);
        this.world = world.isEmpty() ? null : new Scope(
                playerDir.resolve("world-" + pathKey(world) + ".json"), false);
    }

    List<ChatMemory.Item> list() {
        synchronized (FILE_LOCK) {
            List<ChatMemory.Item> items = new ArrayList<>(read(preferences).items());
            if (world != null) {
                items.addAll(read(world).items());
            }
            return List.copyOf(items);
        }
    }

    String add(boolean global, String text) {
        String value = itemText(text);
        Scope scope = global ? preferences : requireWorld();
        synchronized (FILE_LOCK) {
            Snapshot snapshot = read(scope);
            List<ChatMemory.Item> items = snapshot.items();
            rejectDuplicate(items, value);
            if (items.size() >= MAX_ITEMS_PER_SCOPE) {
                throw new IllegalStateException("每处最多保存 " + MAX_ITEMS_PER_SCOPE + " 条记忆，请先删除旧条目。");
            }
            String id = scope.idPrefix() + UUID.randomUUID();
            items.add(new ChatMemory.Item(id, global, value));
            write(scope, snapshot);
            return global ? "已保存个人偏好。" : "已保存世界记忆。";
        }
    }

    String update(String id, String text) {
        String value = itemText(text);
        Scope scope = scopeOf(id);
        synchronized (FILE_LOCK) {
            Snapshot snapshot = read(scope);
            List<ChatMemory.Item> items = snapshot.items();
            int index = indexOf(items, id);
            if (items.get(index).text().equals(value)) {
                return "记忆内容没有变化。";
            }
            rejectDuplicate(items, value);
            items.set(index, new ChatMemory.Item(id, scope.global(), value));
            write(scope, snapshot);
            return "已更新记忆。";
        }
    }

    String delete(String id) {
        Scope scope = scopeOf(id);
        synchronized (FILE_LOCK) {
            Snapshot snapshot = read(scope);
            List<ChatMemory.Item> items = snapshot.items();
            items.remove(indexOf(items, id));
            write(scope, snapshot);
            return "已删除记忆。";
        }
    }

    String summary() {
        synchronized (FILE_LOCK) {
            return world == null ? "" : read(world).summary();
        }
    }

    void summary(String text) {
        Scope scope = requireWorld();
        String value = boundedText(text, MAX_SUMMARY_LENGTH, "摘要");
        synchronized (FILE_LOCK) {
            Snapshot snapshot = read(scope);
            if (!snapshot.summary().equals(value)) {
                write(scope, new Snapshot(snapshot.items(), value));
            }
        }
    }

    private Scope requireWorld() {
        if (world == null) {
            throw new IllegalStateException("进入世界后才能保存或修改世界记忆。");
        }
        return world;
    }

    private Scope scopeOf(String id) {
        if (validId(id, preferences.idPrefix())) {
            return preferences;
        }
        if (validId(id, "w-")) {
            return requireWorld();
        }
        throw new IllegalArgumentException("记忆编号无效。");
    }

    private static int indexOf(List<ChatMemory.Item> items, String id) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id().equals(id)) {
                return i;
            }
        }
        throw new IllegalArgumentException("这里没有这条记忆。");
    }

    private static void rejectDuplicate(List<ChatMemory.Item> items, String text) {
        if (items.stream().anyMatch(item -> item.text().equals(text))) {
            throw new IllegalArgumentException("这条记忆已经存在。");
        }
    }

    private static String itemText(String text) {
        String value = boundedText(text, MAX_ITEM_LENGTH, "记忆");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("记忆内容不能为空。");
        }
        return value;
    }

    private static String boundedText(String text, int maxLength, String label) {
        if (text == null || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            throw new IllegalArgumentException(label + "内容无效。");
        }
        String value = text.strip();
        if (value.codePointCount(0, value.length()) > maxLength) {
            throw new IllegalArgumentException(label + "最多 " + maxLength + " 字。");
        }
        return value;
    }

    private static boolean validId(String id, String prefix) {
        if (id == null || id.length() != prefix.length() + 36 || !id.startsWith(prefix)) {
            return false;
        }
        String uuid = id.substring(prefix.length());
        try {
            return UUID.fromString(uuid).toString().equals(uuid);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static Snapshot read(Scope scope) {
        try (var input = Files.newInputStream(scope.file(), LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes(MAX_FILE_BYTES + 1);
            if (data.length > MAX_FILE_BYTES) {
                throw new IllegalArgumentException("记忆文件超出大小上限。");
            }
            return decode(scope, READER.readTree(data));
        } catch (NoSuchFileException e) {
            return new Snapshot(new ArrayList<>(), "");
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalStateException("无法读取记忆文件，原文件已保留。", e);
        }
    }

    private static Snapshot decode(Scope scope, JsonNode document) {
        if (document == null || !document.isObject() || !document.path("version").isInt()
                || document.path("version").intValue() != FORMAT_VERSION) {
            throw new IllegalArgumentException("记忆文件格式不受支持。");
        }
        JsonNode entries = document.path("items");
        String summary = document.path("summary").textValue();
        String checkedSummary = boundedText(summary, MAX_SUMMARY_LENGTH, "摘要");
        if (!entries.isArray() || entries.size() > MAX_ITEMS_PER_SCOPE
                || (scope.global() && !checkedSummary.isEmpty())) {
            throw new IllegalArgumentException("记忆文件内容无效。");
        }
        List<ChatMemory.Item> items = new ArrayList<>(entries.size());
        Set<String> ids = new HashSet<>();
        Set<String> texts = new HashSet<>();
        for (JsonNode entry : entries) {
            String id = entry.path("id").textValue();
            String text = itemText(entry.path("text").textValue());
            if (!validId(id, scope.idPrefix()) || !ids.add(id) || !texts.add(text)) {
                throw new IllegalArgumentException("记忆文件中有无效或重复条目。");
            }
            items.add(new ChatMemory.Item(id, scope.global(), text));
        }
        return new Snapshot(items, checkedSummary);
    }

    private static void write(Scope scope, Snapshot snapshot) {
        var document = JSON.createObjectNode();
        document.put("version", FORMAT_VERSION);
        document.put("summary", snapshot.summary());
        var entries = document.putArray("items");
        for (ChatMemory.Item item : snapshot.items()) {
            entries.addObject().put("id", item.id()).put("text", item.text());
        }
        Path dir = scope.file().getParent();
        Path temporary = null;
        try {
            Files.createDirectories(dir);
            temporary = Files.createTempFile(dir, "memory-", ".tmp");
            Files.writeString(temporary, JSON.writeValueAsString(document));
            // 文件系统不支持原子替换时直接报错，保住原存档。
            Files.move(temporary, scope.file(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
            }
            throw new IllegalStateException("无法保存记忆文件。", e);
        }
    }

    private static String pathKey(String identity) {
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(identity)) {
            throw new IllegalArgumentException("记忆标识包含无效字符。");
        }
        try {
            byte[] bytes = identity.getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法生成记忆文件路径。", e);
        }
    }

    private record Scope(Path file, boolean global) {
        String idPrefix() {
            return global ? "g-" : "w-";
        }
    }

    private record Snapshot(List<ChatMemory.Item> items, String summary) {
    }
}
