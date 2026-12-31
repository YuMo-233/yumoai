package com.yumo233.yumoai.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import com.yumo233.yumoai.YumoAiMod;

/**
 * 页面资源解包：把 jar 里的 html/css/version.txt 按内容增量同步到游戏目录下的 apricity/yumoai/ai。
 */
final class PagesExtractor {
    private static final String PAGES_RES_PREFIX = "yumoai-ai/pages/";

   static final String[] PAGE_FILES = { "chat-hud.html", "chat-screen.html", "plan-detail.html", "chat.css",
           "config.html", "config.css", "theme.css" };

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

        // 判据要「逐文件内容」为主、version.txt 为辅：只比版本号不够，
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
        if (Files.isRegularFile(target)) {
            return 0;
        }
        return copyResource(resource, target);
    }

    // 页面先带上固定样式。用户的 theme.css 保持外链，换肤与手工重载仍读取运行目录。
    private static String styledPage(String page) {
        String ore = readTextResource("assets/apricityui/apricity/apricityui/theme/ore/ore.css");
        if (ore != null) {
            // 内联后，字体路径不再相对于原来的 ore.css。
            page = inline(page, "/apricityui/theme/ore/ore.css",
                    ore.replace("url(\"fonts/", "url(\"/apricityui/theme/ore/fonts/"));
        }
        for (String name : new String[] {"chat.css", "config.css"}) {
            if (page.contains("href=\"" + name + "\"")) {
                page = inline(page, name, readTextResource(PAGES_RES_PREFIX + name));
            }
        }
        return page;
    }

    private static String inline(String page, String href, String css) {
        if (css == null || css.isBlank()) return page;
        return page.replace("<link rel=\"stylesheet\" href=\"" + href + "\">",
                "<style>\n" + css + "\n</style>");
    }

    static int syncResource(String resource, Path target) {
        try {
            byte[] want = readResourceBytes(resource);
            if (want == null) return 0;
            if (resource.endsWith(".html")) {
                want = styledPage(new String(want, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
            }
            if (Files.isRegularFile(target) && Files.size(target) == want.length
                    && java.util.Arrays.equals(Files.readAllBytes(target), want)) return 0;
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, want);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return 1;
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
