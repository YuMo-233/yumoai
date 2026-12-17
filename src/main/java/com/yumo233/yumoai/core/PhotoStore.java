package com.yumo233.yumoai.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.model.PngSize;

/**
 * 玩家拍下来的截图落盘，返回给界面用的相对路径。
 *
 * <p>界面那侧（AUI 的 {@code <img src=...>}）只能按路径读文件，base64 塞不进历史文本，
 * 所以拍照时先把 PNG 写到磁盘上，历史里只留这条相对路径（G-AICORE-45）。</p>
 *
 * <p>落盘位置固定为 {@code <gameDir>/apricity/yumoai/ai/photos/}：AUI 的
 * {@code Loader.getResourceStream} 读的是 {@code gameDir/apricity/<path>}，而对话面板的
 * 文档路径是 {@code yumoai/ai/chat-screen.html}，所以 {@code photos/xxx.png} 正好解析到
 * {@code yumoai/ai/photos/xxx.png}，与这个目录一致。</p>
 *
 * <p>文件名带自增序号 + {@code nanoTime}，两张图一定不同名；AUI 的异步图片加载按路径缓存，
 * 同名会取到上一张的图。</p>
 */
public final class PhotoStore {

    /** 落盘目录相对面板文档的路径，直接用作 {@code <img src>} 的前缀。 */
    public static final String RELATIVE_DIR = "photos";
    /** 文件名的公共后缀，清理时按这个前缀挑选自己写的那批。 */
    static final String FILE_PREFIX = "shot-";
    /** 文件名后缀。 */
    static final String FILE_SUFFIX = ".png";
    /** 磁盘上最多保留多少张（仍被历史引用的除外）。 */
    static final int MAX_KEPT = 20;

    /** 自增序号：同一进程内连发三张照片时保证文件名不撞。 */
    private static final AtomicLong SEQ = new AtomicLong();

    private PhotoStore() {
    }

    /**
     * 这个进程到现在一共成功落盘几张（含已经被清理掉的）。
     *
     * <p>玩家提示里的「第 N 张」用它：说「你拍的第几张」比说「盘上还剩几张」自然。</p>
     */
    public static long savedCount() {
        return SEQ.get();
    }

    /**
     * 写盘，返回相对 {@code yumoai/ai/} 的路径（形如 {@code photos/shot-1-123.png}），
     * 可以直接当 {@code <img src>} 用。
     *
     * <p>写盘失败返回空串，调用方退化成纯文字气泡：拍照不该因为磁盘问题整个失败
     * （G-AICORE-48 那条链路）。</p>
     *
     * @param gameDir    游戏目录，可为 {@code null}
     * @param png        PNG 字节
     * @param referenced 历史里仍被气泡引用的相对路径，清理时必须保住
     */
    public static String save(Path gameDir, byte[] png, Collection<String> referenced) {
        if (gameDir == null || png == null || png.length == 0) {
            return "";
        }
        String fileName = FILE_PREFIX + SEQ.incrementAndGet() + "-" + System.nanoTime() + FILE_SUFFIX;
        Path dir = photosDir(gameDir);
        Path file = dir.resolve(fileName);
        Path tmp = dir.resolve(fileName + ".part");
        try {
            Files.createDirectories(dir);
            // 先写临时文件再改名：避免半张 PNG 被界面读到。
            Files.write(tmp, png);
            moveReplace(tmp, file);
        } catch (IOException | RuntimeException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 截图落盘失败：{}", e.toString());
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 临时文件删不掉不影响这次拍照，下次清理也只会当普通文件放着。
            }
            return "";
        }
        prune(dir, referenced);
        return RELATIVE_DIR + "/" + fileName;
    }

    /**
     * 一次照片对话里那个相对路径（{@code photos/xxx.png}）对应文件的固有尺寸，读 PNG 头。
     *
     * <p>界面按原图比例给 {@code width}/{@code height} 用（G-AICORE-57），所以这里必须拿得到
     * 真宽高：读不出来就返回 {@code null}，界面退化成不带尺寸的 {@code <img>}，
     * 至少别拿一个瞎猜的比例去画。</p>
     *
     * @param gameDir    游戏目录，可为 {@code null}
     * @param relativePath 历史里存的相对路径（也接受绝对写法，只取文件名）
     * @return 原图尺寸；文件不在了 / 不是 PNG 时 {@code null}
     */
    public static PngSize.Size sizeOf(Path gameDir, String relativePath) {
        if (gameDir == null || relativePath == null || relativePath.isBlank()) {
            return null;
        }
        return PngSize.read(photosDir(gameDir).resolve(fileNameOf(relativePath)));
    }

    /** 磁盘上的截图目录。 */
    public static Path photosDir(Path gameDir) {
        return gameDir.resolve("apricity").resolve("yumoai").resolve("ai").resolve(RELATIVE_DIR);
    }

    /** 历史里所有还挂着的图片路径：清理时这些必须保住。 */
    public static List<String> referencedPaths(List<YumoAiHistory.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (YumoAiHistory.Entry e : entries == null ? List.<YumoAiHistory.Entry>of() : entries) {
            if (e.imagePath != null && !e.imagePath.isBlank()) {
                out.add(e.imagePath);
            }
        }
        return out;
    }

    /**
     * 删掉老的、又没被历史引用的截图。
     *
     * <p>被气泡引用的路径先全部保住，再删未引用的；所以盘上超过 {@link #MAX_KEPT} 张是
     * 允许的（那些都是历史里还看得见的老照片）。删不动的（占用 / 权限）只记日志，不抛。</p>
     *
     * @return 实际删掉的张数
     */
    static int prune(Path dir, Collection<String> referenced) {
        if (dir == null || !Files.isDirectory(dir)) {
            return 0;
        }
        List<String> keep = new ArrayList<>();
        for (String r : referenced == null ? List.<String>of() : referenced) {
            if (r != null && !r.isBlank()) {
                keep.add(fileNameOf(r));
            }
        }
        List<Path> photos = new ArrayList<>();
        try (var stream = Files.newDirectoryStream(dir, FILE_PREFIX + "*" + FILE_SUFFIX)) {
            for (Path p : stream) {
                if (Files.isRegularFile(p)) {
                    photos.add(p);
                }
            }
        } catch (IOException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 列截图目录失败：{}", e.toString());
            return 0;
        }
        // 老的在最前：最后修改时间升序，同时间的按名字，保证删的顺序可复现。
        photos.sort((a, b) -> {
            try {
                int t = Files.getLastModifiedTime(a).compareTo(Files.getLastModifiedTime(b));
                return t != 0 ? t : a.getFileName().toString().compareTo(b.getFileName().toString());
            } catch (IOException e) {
                return a.getFileName().toString().compareTo(b.getFileName().toString());
            }
        });
        int deleted = 0;
        for (Path p : photos) {
            if (photos.size() - deleted <= MAX_KEPT) {
                break;
            }
            String name = p.getFileName().toString();
            if (keep.contains(name)) {
                continue;
            }
            try {
                Files.deleteIfExists(p);
                deleted++;
            } catch (IOException e) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] 删旧截图失败 {}：{}", name, e.toString());
            }
        }
        return deleted;
    }

    /** 从相对路径里取出文件名，和历史里存的写法比对用。 */
    static String fileNameOf(String relative) {
        String s = relative.replace('\\', '/');
        int i = s.lastIndexOf('/');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    private static void moveReplace(Path tmp, Path file) throws IOException {
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.deleteIfExists(file);
            Files.move(tmp, file);
        }
    }
}
