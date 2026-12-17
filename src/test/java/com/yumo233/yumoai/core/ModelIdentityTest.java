package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.model.ModelIdentity;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** N3：模型标识的稳定性、变化敏感性、缓存命中不重读。 */
class ModelIdentityTest {

    /** 造一个 9 MiB 的假模型：足够跨过「只读头尾各 4 MiB」的边界。 */
    private static Path fakeModel(Path dir, String name, long size, byte fill) throws IOException {
        Path file = dir.resolve(name);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(size);
            byte[] block = new byte[64 * 1024];
            java.util.Arrays.fill(block, fill);
            // 头 4 MiB + 尾 4 MiB 写实，中间留空洞（稀疏文件，不占磁盘）。
            long chunk = 4L * 1024 * 1024;
            long written = 0;
            while (written < chunk) {
                int n = (int) Math.min(block.length, chunk - written);
                raf.write(block, 0, n);
                written += n;
            }
            raf.seek(size - chunk);
            written = 0;
            while (written < chunk) {
                int n = (int) Math.min(block.length, chunk - written);
                raf.write(block, 0, n);
                written += n;
            }
        }
        return file;
    }

    private static final long SIZE = 9L * 1024 * 1024;

    @Test
    @DisplayName("同一文件算两次结果完全一样")
    void stable(@TempDir Path dir) throws IOException {
        Path model = fakeModel(dir, "m.gguf", SIZE, (byte) 0x41);
        String first = ModelIdentity.compute(model, dir.resolve("m.id"));
        String second = ModelIdentity.compute(model, dir.resolve("m.id"));
        assertEquals(first, second);
        assertTrue(first.startsWith("m.gguf|" + SIZE + "|"), "格式是 文件名|字节数|短哈希，实际：" + first);
    }

    @Test
    @DisplayName("格式是 文件名|字节数|短哈希，短哈希 16 位十六进制")
    void format(@TempDir Path dir) throws IOException {
        Path model = fakeModel(dir, "Qwen3.5-4B-Q4_K_M.gguf", SIZE, (byte) 0x11);
        String id = ModelIdentity.compute(model);
        String[] parts = id.split("\\|");
        assertEquals(3, parts.length);
        assertEquals("Qwen3.5-4B-Q4_K_M.gguf", parts[0]);
        assertEquals(String.valueOf(SIZE), parts[1]);
        assertTrue(parts[2].matches("[0-9a-f]{16}"), "短哈希应该是 16 位小写十六进制，实际：" + parts[2]);
    }

    @Test
    @DisplayName("改一个字节结果就变（内容不同不能混着借）")
    void changesWhenContentChanges(@TempDir Path dir) throws IOException {
        Path model = fakeModel(dir, "m.gguf", SIZE, (byte) 0x41);
        String before = ModelIdentity.compute(model);

        try (RandomAccessFile raf = new RandomAccessFile(model.toFile(), "rw")) {
            raf.seek(1234);
            int b = raf.read();
            raf.seek(1234);
            raf.write(b ^ 0xFF);
        }

        String after = ModelIdentity.compute(model);
        assertNotEquals(before, after);
    }

    @Test
    @DisplayName("缓存命中时不重新读文件内容")
    void cacheAvoidsRehash(@TempDir Path dir) throws IOException {
        Path model = fakeModel(dir, "m.gguf", SIZE, (byte) 0x22);
        Path cache = dir.resolve("yumoai-model.id");

        ModelIdentity.resetHashReads();
        String first = ModelIdentity.compute(model, cache);
        assertEquals(1L, ModelIdentity.hashReads(), "第一次必须真读一遍");

        ModelIdentity.resetHashReads();
        String second = ModelIdentity.compute(model, cache);
        assertEquals(0L, ModelIdentity.hashReads(), "缓存命中不该再读文件");
        assertEquals(first, second);
    }

    @Test
    @DisplayName("缓存文件坏了不影响结果，只是重新算一遍")
    void corruptCache(@TempDir Path dir) throws IOException {
        Path model = fakeModel(dir, "m.gguf", SIZE, (byte) 0x33);
        Path cache = dir.resolve("yumoai-model.id");
        String expected = ModelIdentity.compute(model);
        Files.write(cache, new byte[] { 1, 2, 3, 4, 5 });

        ModelIdentity.resetHashReads();
        String actual = ModelIdentity.compute(model, cache);
        assertEquals(expected, actual);
        assertEquals(1L, ModelIdentity.hashReads(), "缓存坏了就得重算");
    }

    @Test
    @DisplayName("文件不存在返回 unknown，不允许共享")
    void missingFile(@TempDir Path dir) {
        String id = ModelIdentity.compute(dir.resolve("nope.gguf"), dir.resolve("m.id"));
        assertEquals(ModelIdentity.UNKNOWN, id);
        assertFalse(id.contains("|"));
    }
}
