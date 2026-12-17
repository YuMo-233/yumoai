package com.yumo233.yumoai.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import com.yumo233.yumoai.YumoAiMod;

/**
 * 页面资源解包：把 jar 里的 html/css/version.txt 按 sha1 增量同步到游戏目录下的 apricity/yumoai/ai。
 */
final class PagesExtractor {
    private static final String PAGES_RES_PREFIX = "yumoai-ai/pages/";

   static final String[] PAGE_FILES = { "chat-hud.html", "chat-screen.html", "plan-detail.html", "chat.css", "config.html", "config.css" };

   private static final String VERSION_FILE = "version.txt";
    /** 主题覆盖层文件名：默认模板只含注释，运行期由外部模组经 {@code YumoAiTheme} 改写。 */
    public static final String THEME_FILE = "theme.css";

    /**
     * 把 jar 里的页面资源同步到 {@code <gameDir>/apricity/yumoai/ai/}。
     *
     * @return 是否真的写了文件（写了就需要调 {@code ClientLoader.reloadResources()}）
     */
    public static boolean extractPages() {
        Path dest = EngineHome.pagesDir();
        try {
            Files.createDirectories(dest);
        } catch (IOException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 创建页面目录失败：{}", e.toString());
            return false;
        }

        String jarVersion = readTextResource(PAGES_RES_PREFIX + VERSION_FILE);
        String localVersion = readTextFile(dest.resolve(VERSION_FILE));

        // 判据要「逐文件内容 sha1」为主、version.txt 为辅：只比版本号不够，
        // 上一轮真机就是 pages/version.txt 忘了跟着改（停在 8），
        // 于是 run/apricity/yumoai/ai/ 里的旧 CSS 一直没被覆盖，HUD 宽度实测还是 380。
        int changed = 0;
        for (String name : PAGE_FILES) {
            if (THEME_FILE.equals(name)) {
                // theme.css 是外部模组的主题覆盖层：只在本地缺失时铺一份默认空模板，
                // 已经有内容就绝不覆盖，否则每次同步都会把别人设的皮肤冲掉。
                changed += ensureDefaultOnly(PAGES_RES_PREFIX + name, dest.resolve(name));
            } else {
                changed += syncResource(PAGES_RES_PREFIX + name, dest.resolve(name));
            }
        }
        if (jarVersion == null) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] jar 内没有 {}，页面资源可能不完整（本分支未包含页面文件时属正常）",
                    PAGES_RES_PREFIX + VERSION_FILE);
        } else if (changed > 0 || !jarVersion.equals(localVersion)) {
            changed += syncResource(PAGES_RES_PREFIX + VERSION_FILE, dest.resolve(VERSION_FILE));
        }
        if (changed == 0) {
            return false;
        }
        YumoAiMod.LOGGER.info("[yumoai-ai] 已同步 {} 个页面文件到 {}（jar version={}，本地 version={}）",
                changed, dest.toAbsolutePath(), jarVersion, localVersion);
        return true;
    }

    /** 只在本地没有这个文件时铺一份默认模板；已有内容原样保留。返回 1 表示写了。 */
    private static int ensureDefaultOnly(String resource, Path target) {
        try {
            if (Files.isRegularFile(target)) {
                return 0;
            }
            return copyResource(resource, target);
        } catch (IOException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 检查 {} 失败：{}", target, e.toString());
            return 0;
        }
    }

    /**
     * 只在内容不同才覆盖：返回 1 表示这次真的写了。
     *
     * <p>用 sha1 比较（页面文件最大几 KB，成本可忽略），这样改了 CSS / HTML 但漏改
     * {@code version.txt} 的分支也能自愈，不会出现「改了样式真机却还读旧副本」。</p>
     */
    private static int syncResource(String resource, Path target) {
        try {
            byte[] want = readResourceBytes(resource);
            if (want == null) {
                return 0;
            }
            if (Files.isRegularFile(target)
                    && sha1(Files.readAllBytes(target)) == sha1(want)
                    && Files.size(target) == want.length) {
                return 0;
            }
            return copyResource(resource, target);
        } catch (IOException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 同步 {} 失败：{}", resource, e.toString());
            return 0;
        }
    }

    private static byte[] readResourceBytes(String resource) {
        try (InputStream in = PagesExtractor.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    private static String sha1(byte[] bytes) {
        try {
            return toHex(java.security.MessageDigest.getInstance("SHA-1").digest(bytes));
        } catch (Exception e) {
            return Integer.toHexString(bytes.hashCode());
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static int copyResource(String resource, Path target) {
        try (InputStream in = PagesExtractor.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return 0;
            }
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return 1;
        } catch (IOException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 解压 {} 失败：{}", resource, e.toString());
            return 0;
        }
    }

    private static String readTextResource(String resource) {
        try (InputStream in = PagesExtractor.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static String readTextFile(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            return Files.readString(file, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }
}
