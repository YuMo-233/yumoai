package com.yumo233.yumoai.model;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 模型标识：{@code 文件名|字节数|短哈希}。
 *
 * <p>短哈希 = SHA-256(前 4 MiB + 后 4 MiB) 取前 8 字节十六进制。2.7 GB 的模型全量哈希要好几秒，
 * 首启一次也不行，所以只取头尾。结果缓存到 {@code config/yumoai-model.id}，文件大小与修改时间没变
 * 就直接复用缓存。
 *
 * <p>本类刻意不引用任何 Minecraft / NeoForge 类，单测可以脱离游戏跑。
 */
public final class ModelIdentity {

    /** 模型缺失或读不出来时的占位标识：不允许共享，也不允许借。 */
    public static final String UNKNOWN = "unknown";

    private static final long CHUNK = 4L * 1024 * 1024;
    private static final int HASH_PREFIX_BYTES = 8;
    private static final String CACHE_SEPARATOR = "|";

    /** 真正读文件算哈希的次数。缓存命中不增加，N3 用它断言。 */
    private static final AtomicLong HASH_READS = new AtomicLong();

    private ModelIdentity() {
    }

    /** 统计真正读了文件内容的次数（不含 stat）。 */
    public static long hashReads() {
        return HASH_READS.get();
    }

    public static void resetHashReads() {
        HASH_READS.set(0);
    }

    /**
     * 计算模型标识。文件不存在或读失败返回 {@link #UNKNOWN}。
     *
     * @param ggufFile  模型文件
     * @param cacheFile 缓存文件，{@code null} 表示不读写缓存
     */
    public static String compute(Path ggufFile, Path cacheFile) {
        if (ggufFile == null) {
            return UNKNOWN;
        }
        try {
            if (!Files.isRegularFile(ggufFile)) {
                return UNKNOWN;
            }
            long size = Files.size(ggufFile);
            long mtime = Files.getLastModifiedTime(ggufFile).toMillis();
            String absolute = ggufFile.toAbsolutePath().normalize().toString();

            String cached = readCache(cacheFile, absolute, size, mtime);
            if (cached != null) {
                return cached;
            }

            String identity = ggufFile.getFileName().toString()
                    + CACHE_SEPARATOR + size
                    + CACHE_SEPARATOR + shortHash(ggufFile, size);
            writeCache(cacheFile, absolute, size, mtime, identity);
            return identity;
        } catch (IOException e) {
            return UNKNOWN;
        }
    }

    /** 只算不缓存（模型文件在的时候给调用方一个干净值）。 */
    public static String compute(Path ggufFile) {
        return compute(ggufFile, null);
    }

    private static String shortHash(Path file, long size) throws IOException {
        HASH_READS.incrementAndGet();
        MessageDigest digest = sha256();
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long head = Math.min(CHUNK, size);
            readChunk(raf, 0, head, digest);
            if (size > CHUNK) {
                long tailStart = Math.max(CHUNK, size - CHUNK);
                readChunk(raf, tailStart, size - tailStart, digest);
            }
        }
        byte[] full = digest.digest();
        StringBuilder sb = new StringBuilder(HASH_PREFIX_BYTES * 2);
        for (int i = 0; i < HASH_PREFIX_BYTES; i++) {
            sb.append(Character.forDigit((full[i] >> 4) & 0xF, 16));
            sb.append(Character.forDigit(full[i] & 0xF, 16));
        }
        return sb.toString();
    }

    private static void readChunk(RandomAccessFile raf, long offset, long length, MessageDigest digest)
            throws IOException {
        raf.seek(offset);
        byte[] buffer = new byte[64 * 1024];
        long remaining = length;
        while (remaining > 0) {
            int want = (int) Math.min(buffer.length, remaining);
            int read = raf.read(buffer, 0, want);
            if (read <= 0) {
                break;
            }
            digest.update(buffer, 0, read);
            remaining -= read;
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
    }

    private static String readCache(Path cacheFile, String path, long size, long mtime) {
        if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(Files.newInputStream(cacheFile))) {
            String entryPath = in.readUTF();
            long entrySize = in.readLong();
            long entryMtime = in.readLong();
            String identity = in.readUTF();
            if (entryPath.equals(path) && entrySize == size && entryMtime == mtime && !identity.isEmpty()) {
                return identity;
            }
        } catch (IOException ignored) {
            // 缓存坏了就当没有
        }
        return null;
    }

    private static void writeCache(Path cacheFile, String path, long size, long mtime, String identity) {
        if (cacheFile == null) {
            return;
        }
        try {
            Path parent = cacheFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(tmp,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING))) {
                out.writeUTF(path);
                out.writeLong(size);
                out.writeLong(mtime);
                out.writeUTF(identity);
            }
            Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // 缓存写不进去不影响主流程
        }
    }
}