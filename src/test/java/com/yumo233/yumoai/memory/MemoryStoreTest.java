package com.yumo233.yumoai.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryStoreTest {
    @TempDir
    Path root;

    @Test
    void entriesAndSummarySurviveReopening() {
        MemoryStore first = open("玩家甲", "旧存档");
        assertTrue(first.list().isEmpty());
        assertEquals("", first.summary());
        assertEquals("已保存个人偏好。", first.add(true, "  喜欢短回答  "));
        assertEquals("已保存世界记忆。", first.add(false, "在雪原\n建立营地 🏕"));
        first.summary("  已找到村庄  ");

        MemoryStore reopened = open("玩家甲", "旧存档");
        List<ChatMemory.Item> saved = first.list();
        assertEquals(saved, reopened.list());
        assertEquals("喜欢短回答", saved.getFirst().text());
        assertEquals("在雪原\n建立营地 🏕", saved.getLast().text());
        assertTrue(saved.getFirst().global());
        assertFalse(saved.getLast().global());
        assertNotEquals(saved.getFirst().id(), saved.getLast().id());
        assertEquals("已找到村庄", reopened.summary());
        assertThrows(UnsupportedOperationException.class, saved::clear);

        String id = saved.getLast().id();
        assertEquals("已更新记忆。", reopened.update(id, "在村庄过夜"));
        ChatMemory.Item updated = open("玩家甲", "旧存档").list().getLast();
        assertEquals(new ChatMemory.Item(id, false, "在村庄过夜"), updated);
        assertEquals("已找到村庄", reopened.summary());
        assertEquals("已删除记忆。", reopened.delete(id));
        reopened.summary("  ");
        MemoryStore afterDelete = open("玩家甲", "旧存档");
        assertEquals(List.of(saved.getFirst()), afterDelete.list());
        assertEquals("", afterDelete.summary());
        assertThrows(IllegalArgumentException.class, () -> afterDelete.delete(id));
    }

    @Test
    void worldDataStaysWithItsPlayerAndSave() {
        MemoryStore first = open("../Player", "../旧存档:一");
        first.add(true, "个人偏好");
        first.add(false, "第一世界的记忆");
        first.summary("第一世界的摘要");
        String worldId = first.list().getLast().id();
        String globalId = first.list().getFirst().id();

        MemoryStore second = open("../Player", "../旧存档:二");
        assertEquals(List.of(first.list().getFirst()), second.list());
        assertEquals("", second.summary());
        assertThrows(IllegalArgumentException.class, () -> second.update(worldId, "越界更新"));
        second.add(false, "第二世界的记忆");
        second.summary("第二世界的摘要");
        second.update(globalId, "通用偏好");

        MemoryStore other = open("../player", "../旧存档:一");
        assertTrue(other.list().isEmpty());
        assertEquals("", other.summary());
        assertThrows(IllegalArgumentException.class, () -> other.delete(globalId));
        assertEquals(List.of("通用偏好", "第一世界的记忆"), texts(first));
        assertEquals(List.of("通用偏好", "第二世界的记忆"), texts(second));
        assertEquals("第一世界的摘要", first.summary());
        assertEquals("第二世界的摘要", second.summary());
    }

    @Test
    void emptyWorldSupportsPersonalPreferencesOnly() {
        MemoryStore inWorld = open("玩家", "存档");
        inWorld.add(false, "世界记忆");
        inWorld.summary("世界摘要");
        String worldId = inWorld.list().getFirst().id();

        MemoryStore menu = open("玩家", "");
        assertTrue(menu.list().isEmpty());
        assertEquals("", menu.summary());
        assertThrows(IllegalStateException.class, () -> menu.add(false, "菜单世界记忆"));
        assertThrows(IllegalStateException.class, () -> menu.update(worldId, "菜单修改世界记忆"));
        assertThrows(IllegalStateException.class, () -> menu.delete(worldId));
        assertThrows(IllegalStateException.class, () -> menu.summary("菜单世界摘要"));

        menu.add(true, "菜单偏好");
        String id = menu.list().getFirst().id();
        menu.update(id, "更新偏好");
        assertEquals(List.of("更新偏好", "世界记忆"), texts(inWorld));
        menu.delete(id);
        assertTrue(menu.list().isEmpty());
        assertEquals(List.of("世界记忆"), texts(inWorld));
        assertEquals("世界摘要", inWorld.summary());
    }

    @Test
    void duplicateTextIsRejectedWithinOneScope() {
        MemoryStore store = open("玩家", "存档");
        store.add(true, "偏好甲");
        store.add(true, "偏好乙");
        List<ChatMemory.Item> before = store.list();
        String id = before.getLast().id();
        assertThrows(IllegalArgumentException.class, () -> store.add(true, "  偏好甲  "));
        assertThrows(IllegalArgumentException.class, () -> store.update(id, "  偏好甲  "));
        assertEquals("记忆内容没有变化。", store.update(id, "  偏好乙  "));
        assertEquals(before, store.list());

        store.add(false, "偏好甲");
        assertThrows(IllegalArgumentException.class, () -> store.add(false, "偏好甲"));
        assertEquals(List.of("偏好甲", "偏好乙", "偏好甲"), texts(store));
    }

    @Test
    void lengthAndCapacityLimitsPreserveSavedData() {
        MemoryStore store = open("玩家", "存档");
        String item = "🌲".repeat(MemoryStore.MAX_ITEM_LENGTH);
        String summary = "纪".repeat(MemoryStore.MAX_SUMMARY_LENGTH);
        store.add(true, item);
        store.summary(summary);
        for (int i = 1; i < MemoryStore.MAX_ITEMS_PER_SCOPE; i++) {
            store.add(true, "记忆 " + i);
        }
        store.add(false, "世界记忆有自己的额度");
        List<ChatMemory.Item> before = store.list();
        String id = before.getFirst().id();

        assertThrows(IllegalStateException.class, () -> store.add(true, "超出条数"));
        assertThrows(IllegalArgumentException.class, () -> store.add(false, item + "字"));
        assertThrows(IllegalArgumentException.class, () -> store.update(id, item + "字"));
        assertThrows(IllegalArgumentException.class, () -> store.add(false, " \n "));
        assertThrows(IllegalArgumentException.class, () -> store.update(id, null));
        assertThrows(IllegalArgumentException.class, () -> store.summary(summary + "字"));
        assertEquals(before, store.list());
        assertEquals(summary, store.summary());
    }

    @Test
    void invalidJsonIsKeptAndOnlyBlocksTheAffectedScope() throws IOException {
        MemoryStore store = open("玩家", "存档");
        store.add(false, "原来的记忆");
        String id = store.list().getFirst().id();
        Path saved;
        try (var files = Files.walk(root)) {
            saved = files.filter(Files::isRegularFile).findFirst().orElseThrow();
        }
        String validJson = Files.readString(saved);
        for (String corrupt : List.of("", "{", "[]", "{\"version\":2,\"summary\":\"\",\"items\":[]}",
                "{\"version\":1,\"version\":1,\"summary\":\"\",\"items\":[]}", validJson + " {}")) {
            Files.writeString(saved, corrupt);
            assertThrows(IllegalStateException.class, store::list);
            assertThrows(IllegalStateException.class, () -> store.add(false, "新记忆"));
            assertThrows(IllegalStateException.class, () -> store.update(id, "更新记忆"));
            assertThrows(IllegalStateException.class, () -> store.delete(id));
            assertThrows(IllegalStateException.class, () -> store.summary("新摘要"));
            assertEquals(corrupt, Files.readString(saved));
        }

        store.add(true, "仍可保存个人偏好");
        assertEquals(List.of("仍可保存个人偏好"), texts(open("玩家", "")));
        Files.writeString(saved, validJson);
        assertEquals(List.of("仍可保存个人偏好", "原来的记忆"), texts(store));
    }

    @Test
    void concurrentInstancesKeepEverySuccessfulWrite() throws Exception {
        List<Callable<String>> writes = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String text = "偏好 " + i;
            String world = "存档 " + i;
            writes.add(() -> open("同一玩家", world).add(true, text));
        }
        try (var executor = Executors.newFixedThreadPool(4)) {
            for (var result : executor.invokeAll(writes)) {
                assertEquals("已保存个人偏好。", result.get());
            }
        }
        List<ChatMemory.Item> saved = open("同一玩家", "").list();
        assertEquals(writes.size(), saved.size());
        assertEquals(writes.size(), saved.stream().map(ChatMemory.Item::text).distinct().count());
        try (var files = Files.walk(root)) {
            assertEquals(1, files.filter(Files::isRegularFile).count());
        }
    }

    private MemoryStore open(String player, String world) {
        return new MemoryStore(root, player, world);
    }

    private static List<String> texts(MemoryStore store) {
        return store.list().stream().map(ChatMemory.Item::text).toList();
    }
}
