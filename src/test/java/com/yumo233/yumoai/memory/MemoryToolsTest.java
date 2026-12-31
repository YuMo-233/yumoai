package com.yumo233.yumoai.memory;

import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.core.YumoAiTools;
import java.nio.file.Path;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MemoryToolsTest {
    @TempDir Path root;
    @BeforeEach void setup() {
        ChatMemory.connect(root, "user", "server");
        ChatMemory.switchWorld("save/1");
    }
    @AfterEach void reset() { ChatMemory.disconnect(); }

    private ApiTool tool(String words, String name) {
        return YumoAiTools.snapshot(words).stream().filter(t -> t.name().equals(name)).findFirst().orElse(null);
    }

    @Test void onlyExplicitRequestCanWrite() {
        assertNull(tool("帮我建城", "memory_write"));
        assertNull(tool("不要记住", "memory_write"));
        assertNull(tool("你记住了吗？", "memory_write"));
        assertNull(tool("取消计划", "memory_delete"));
        assertNotNull(tool("记住我喜欢和平", "memory_write"));
    }

    @Test void crudThroughWorker() {
        assertTrue(YumoAiTools.execute(tool("请记住", "memory_write"),
                "{\"scope\":\"world\",\"text\":\"守住北方\"}", 5000).ok);
        String id = ChatMemory.list().getFirst().id();
        assertTrue(YumoAiTools.execute(tool("查找", "memory_search"), "{\"query\":\"北方\"}", 5000).text.contains(id));
        String json = "{\"id\":\"" + id + "\"}";
        assertTrue(YumoAiTools.execute(tool("修改记忆", "memory_update"),
                json.replace("}", ",\"text\":\"转向南方\"}"), 5000).ok);
        assertTrue(YumoAiTools.execute(tool("查询", "memory_read"), json, 5000).text.contains("南方"));
        assertTrue(YumoAiTools.execute(tool("忘掉这条", "memory_delete"), json, 5000).ok);
        assertTrue(ChatMemory.list().isEmpty());
    }

    @Test void switchInvalidatesToolsAndSummaries() {
        var old = tool("记住", "memory_write");
        long epoch = ChatMemory.epoch();
        ChatMemory.add(true, "先讲结果");
        ChatMemory.add(false, "向北扩张");
        ChatMemory.summary(epoch, "旧局讨论");
        assertFalse(ChatMemory.switchWorld("save/1"));
        ChatMemory.switchWorld("save/2");
        ChatMemory.summary(epoch, "迟到");
        assertFalse(YumoAiTools.execute(old, "{\"scope\":\"world\",\"text\":\"迟到\"}", 5000).ok);
        assertEquals(1, ChatMemory.list().size());
        assertTrue(ChatMemory.summary().isEmpty());
        assertFalse(ChatMemory.context().contains("北"));
        ChatMemory.switchWorld("save/1");
        assertTrue(ChatMemory.context().contains("旧局讨论"));
        ChatMemory.clearSummary();
        assertEquals(2, ChatMemory.list().size());
        assertEquals("", ChatMemory.summary());
    }
}
