package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * G-AICORE-47：截图落盘的文件名唯一性，以及「保留最近 20 张、但被历史引用的不许删」。
 *
 * <p>翻车场景是两种：连发两张图时取到同一个文件名（第二张显示成第一张的图），
 * 或者磁盘清理把历史里还挂着的那张照片删掉，气泡变成加载失败。</p>
 */
class PhotoStoreTest {

    private static final byte[] PNG = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A };

    @TempDir
    Path gameDir;

    @Test
    @DisplayName("G47：连发三张，文件名三个都不撞")
    void filenamesAreUnique() {
        String a = PhotoStore.save(gameDir, PNG, List.of());
        String b = PhotoStore.save(gameDir, PNG, List.of());
        String c = PhotoStore.save(gameDir, PNG, List.of());

        assertTrue(a.startsWith("photos/shot-") && b.startsWith("photos/shot-")
                && c.startsWith("photos/shot-"), "落盘路径都应是 photos/shot-* 相对路径：" + a + " " + b + " " + c);
        assertEquals(3, List.of(a, b, c).stream().distinct().count(), "三张图三个不同路径：" + a + " " + b + " " + c);
        assertTrue(Files.exists(PhotoStore.photosDir(gameDir).resolve(PhotoStore.fileNameOf(a))), "文件真落盘了：" + a);
    }

    @Test
    @DisplayName("G47：落盘内容就是那张 PNG")
    void writesPngBytes() throws IOException {
        Path dir = PhotoStore.photosDir(gameDir);
        String src = PhotoStore.save(gameDir, PNG, List.of());
        Path file = dir.resolve(PhotoStore.fileNameOf(src));
        assertTrue(Files.exists(file));
        assertArrayEquals(PNG, Files.readAllBytes(file));
    }

    @Test
    @DisplayName("G47：保留最近 20 张，被历史引用的老照片不删")
    void pruneKeepsReferencedOldestAndTrimsOthers() throws IOException, InterruptedException {
        Path dir = PhotoStore.photosDir(gameDir);
        Files.createDirectories(dir);

        // 25 张，按写入顺序给递增的修改时间，让「最近 20 张」有确定判据。
        List<String> names = new java.util.ArrayList<>();
        for (int i = 0; i < 25; i++) {
            String name = "shot-" + i + "-" + (1000L + i) + ".png";
            Path file = dir.resolve(name);
            Files.write(file, PNG);
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L + i * 1000L));
            names.add(name);
        }
        String oldest = "photos/" + names.get(0); // 最老那张，历史里还挂着
        String newest = "photos/" + names.get(24);

        int deleted = PhotoStore.prune(dir, List.of(oldest, newest));

        assertEquals(5, deleted, "未引用的 5 张该被删：老图 5 张（索引 1..5），其余保留");
        assertTrue(Files.exists(dir.resolve(names.get(0))), "被历史引用的最老那张不能删：" + oldest);
        assertTrue(Files.exists(dir.resolve(names.get(24))), "最新的那张要留着");
        long left = Files.list(dir).count();
        assertEquals(20, left, "盘上应剩 20 张（25 - 5 删掉的未引用者）");
    }

    @Test
    @DisplayName("G47：引用的 21 张都保住，盘上超过 20 也允许")
    void pruneNeverDeletesReferencedEvenBeyondBudget() throws IOException {
        Path dir = PhotoStore.photosDir(gameDir);
        Files.createDirectories(dir);
        List<String> refs = new java.util.ArrayList<>();
        for (int i = 0; i < 21; i++) {
            String name = "shot-" + i + "-" + (2000L + i) + ".png";
            Files.write(dir.resolve(name), PNG);
            refs.add("photos/" + name);
        }
        // 再加 4 张没被引用的
        for (int i = 0; i < 4; i++) {
            Files.write(dir.resolve("shot-x-" + i + ".png"), PNG);
        }
        int deleted = PhotoStore.prune(dir, refs);
        assertEquals(4, deleted, "只删未引用的 4 张");
        assertEquals(21, Files.list(dir).count(), "21 张被引用的全保住（可超 20 张）");
    }

    @Test
    @DisplayName("G47：空 gameDir / 空 PNG 不抛，返回空串（退化成文字气泡）")
    void degenerateInputReturnsEmpty() {
        assertEquals("", PhotoStore.save(null, PNG, List.of()));
        assertEquals("", PhotoStore.save(gameDir, null, List.of()));
        assertEquals("", PhotoStore.save(gameDir, new byte[0], List.of()));
        assertEquals(0, PhotoStore.prune(gameDir.resolve("no-such-dir"), Collections.emptyList()));
    }

    @Test
    @DisplayName("G47：清理只碰 shot-*.png，别误删别的文件")
    void pruneOnlyTouchesShotFiles() throws IOException {
        Path dir = PhotoStore.photosDir(gameDir);
        Files.createDirectories(dir);
        Files.write(dir.resolve("shot-1-1.png"), PNG);
        Files.write(dir.resolve("shot-2-2.png"), PNG);
        Files.write(dir.resolve("keep-me.txt"), "keep".getBytes(StandardCharsets.UTF_8));

        PhotoStore.prune(dir, List.of());

        assertTrue(Files.exists(dir.resolve("keep-me.txt")), "非截图文件不许动");
    }
}
