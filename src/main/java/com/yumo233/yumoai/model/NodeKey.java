package com.yumo233.yumoai.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;

/**
 * 节点密钥：首启生成 32 位十六进制随机串，存 {@code config/yumoai-node.key}，之后固定。
 *
 * <p>本机自用也带这把 key（共享时 {@code --api-key} 写的就是它）。纯 Java，无 MC 依赖，方便单测。
 */
public final class NodeKey {

    private static final int HEX_CHARS = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private NodeKey() {
    }

    /** 没有就生成并落盘，有就读。读不出来就现生成一份（不落盘失败就不影响启动）。 */
    public static String loadOrCreate(Path file) {
        String existing = read(file);
        if (isGood(existing)) {
            return existing;
        }
        String generated = generate();
        write(file, generated);
        return generated;
    }

    public static String generate() {
        byte[] bytes = new byte[HEX_CHARS / 2];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(HEX_CHARS);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static boolean isGood(String value) {
        if (value == null || value.length() != HEX_CHARS) {
            return false;
        }
        for (int i = 0; i < HEX_CHARS; i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static String read(Path file) {
        if (file == null) {
            return null;
        }
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            int newline = text.indexOf('\n');
            return (newline < 0 ? text : text.substring(0, newline)).trim();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void write(Path file, String key) {
        if (file == null) {
            return;
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, key + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.setPosixFilePermissions(file,
                        java.util.Set.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ));
            } catch (UnsupportedOperationException ignored) {
                // Windows 上 setPosixFilePermissions 不支持，靠 NTFS 默认权限兜着
            }
        } catch (IOException e) {
            // 写不进去就用内存里那份，不因为密钥文件卡住启动
        }
    }

    /** 给日志/指令输出用的打码串，永远只露前 4 位。 */
    public static String mask(String key) {
        if (key == null || key.isEmpty()) {
            return "****";
        }
        String head = key.length() <= 4 ? key : key.substring(0, 4);
        return head + "****";
    }
}