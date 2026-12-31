package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PagesExtractorTest {
    @Test void bundlesBaseStylesInOrderAndSkipsUnchangedPages(@TempDir Path dir) throws Exception {
        for (String name : new String[] {"chat-hud", "chat-screen", "plan-detail", "config"}) {
            String resource = "yumoai-ai/pages/" + name + ".html";
            Path target = dir.resolve(name + ".html");
            assertEquals(1, PagesExtractor.syncResource(resource, target));
            String page = Files.readString(target);
            assertFalse(page.contains("<link rel=\"stylesheet\" href=\"chat.css"));
            assertFalse(page.contains("href=\"config.css"));
            assertTrue(page.contains("/apricityui/theme/ore/fonts/minecraft-regular.otf"));
            assertTrue(page.lastIndexOf("</style>") < page.indexOf("href=\"theme.css"));
            assertEquals(0, PagesExtractor.syncResource(resource, target));
            Files.writeString(target, "X" + page.substring(1));
            assertEquals(1, PagesExtractor.syncResource(resource, target));
            assertEquals(page, Files.readString(target));
        }
    }
}