package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.ChatTurn;
import com.yumo233.yumoai.ContextProvider;
import com.yumo233.yumoai.ContextSource;
import com.yumo233.yumoai.PhotoAim;

/**
 * 多来源上下文注册（G189-03）。
 *
 * <p>验的是「谁都盖不掉谁、顺序就是注册顺序、坏来源不拖累别的、老接口还是同一个 default 来源」。</p>
 */
class ContextSourceTest {

    @AfterEach
    void cleanup() {
        YumoAiSession.clearContextSources();
        YumoAiSession.setSystemPrompt(null);
        YumoAiSession.clear();
    }

    private static ContextSource source(String id, String text) {
        return new ContextSource() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public String textFor(ChatTurn turn) {
                return text;
            }
        };
    }

    private static String prompt(ChatTurn turn) {
        return YumoAiSession.resolveSystemPrompt(turn);
    }

    // ------------------------------------------------------------------ 注册 / 注销

    @Test
    void registered_source_lands_in_system_prompt() {
        YumoAiSession.registerContextSource(source("world", "第 3 回合，木国金币 120"));
        String text = prompt(ChatTurn.chat("在干嘛"));
        assertTrue(text.contains("第 3 回合，木国金币 120"), "来源文本要进系统提示：" + text);
        assertTrue(text.indexOf(YumoAiSession.DEFAULT_SYSTEM_PROMPT)
                < text.indexOf("第 3 回合，木国金币 120"), "来源段要拼在基础提示词后面：" + text);
    }

    @Test
    void unregistered_source_is_gone() {
        YumoAiSession.registerContextSource(source("world", "第 3 回合"));
        YumoAiSession.unregisterContextSource("world");
        assertFalse(prompt(ChatTurn.chat("在干嘛")).contains("第 3 回合"), "注销之后不能再出现");

        // 注销不存在的 id：静默，不抛。
        YumoAiSession.unregisterContextSource("从来没有注册过");
        assertEquals(YumoAiSession.DEFAULT_SYSTEM_PROMPT, prompt(ChatTurn.chat("在干嘛")),
                "空表时系统提示就是基础提示本身");
    }

    @Test
    void blank_id_is_rejected() {
        assertThrows(IllegalArgumentException.class,
                () -> YumoAiSession.registerContextSource(source("", "有文本")));
        assertThrows(IllegalArgumentException.class,
                () -> YumoAiSession.registerContextSource(source("   ", "有文本")));
        assertThrows(IllegalArgumentException.class,
                () -> YumoAiSession.registerContextSource(source(null, "有文本")), "null 的 id 也要拒");
        assertThrows(IllegalArgumentException.class,
                () -> YumoAiSession.registerContextSource(null), "null 来源也要拒");
        assertTrue(YumoAiSession.contextSources().isEmpty(), "被拒的注册不该进表");
    }

    // ------------------------------------------------------------------ 同 id 覆盖

    @Test
    void same_id_reregister_overwrites_in_place() {
        YumoAiSession.registerContextSource(source("world", "旧的一段"));
        YumoAiSession.registerContextSource(source("world", "新的一段"));
        String text = prompt(ChatTurn.chat("在干嘛"));
        assertTrue(text.contains("新的一段"), "同 id 再注册要覆盖：" + text);
        assertFalse(text.contains("旧的一段"), "被覆盖的不能还在：" + text);
        assertEquals(1, YumoAiSession.contextSources().size(), "覆盖是换内容，不是多一份");
    }

    // ------------------------------------------------------------------ 顺序合并 / 空白跳过

    @Test
    void merge_keeps_registration_order() {
        YumoAiSession.registerContextSource(source("a", "AAA"));
        YumoAiSession.registerContextSource(source("b", "BBB"));
        YumoAiSession.registerContextSource(source("c", "CCC"));
        String text = prompt(ChatTurn.chat("在干嘛"));
        int a = text.indexOf("AAA");
        int b = text.indexOf("BBB");
        int c = text.indexOf("CCC");
        assertTrue(a < b && b < c, "合并顺序就是注册顺序：" + text);
        // 各段之间空行分隔，沿用原来 contextFor 的做法。
        assertTrue(text.contains("AAA\n\nBBB"), "段之间要空行分隔：" + text);
    }

    @Test
    void blank_or_null_source_text_is_skipped() {
        YumoAiSession.registerContextSource(source("a", "AAA"));
        YumoAiSession.registerContextSource(source("b", "   "));
        YumoAiSession.registerContextSource(source("c", null));
        YumoAiSession.registerContextSource(source("d", "\n\t"));
        String text = prompt(ChatTurn.chat("在干嘛"));
        assertEquals("AAA", text.substring(text.indexOf(YumoAiSession.DEFAULT_SYSTEM_PROMPT)
                + YumoAiSession.DEFAULT_SYSTEM_PROMPT.length() + 2).trim(),
                "空白来源一个字符都不该留下：" + text);
    }

    @Test
    void throwing_source_does_not_affect_others() {
        YumoAiSession.registerContextSource(source("a", "AAA"));
        YumoAiSession.registerContextSource(new ContextSource() {
            @Override
            public String id() {
                return "bad";
            }

            @Override
            public String textFor(ChatTurn turn) {
                throw new IllegalStateException("模拟来源炸了");
            }
        });
        YumoAiSession.registerContextSource(source("c", "CCC"));
        String text = prompt(ChatTurn.chat("在干嘛"));
        assertTrue(text.contains("AAA"), "前面来源不能受影响：" + text);
        assertTrue(text.contains("CCC"), "后面来源也不能受影响：" + text);
        assertFalse(text.contains("模拟来源炸了"), "异常不能当成文本塞进提示词");
    }

    // ------------------------------------------------------------------ 拍照轮

    @Test
    void photo_turn_adds_its_own_section_only_on_photo_turns() {
        YumoAiSession.registerContextSource(source("world", "第 3 回合"));
        String chat = prompt(ChatTurn.chat("在干嘛"));
        assertFalse(chat.contains(YumoAiSession.PHOTO_TURN_HEADER), "普通对话轮不该有拍照轮那一句：" + chat);

        String photo = prompt(ChatTurn.photo(PhotoAim.block(12, 64, 34), "看看这"));
        assertTrue(photo.contains(YumoAiSession.PHOTO_TURN_HEADER), "拍照轮要有拍照轮小节：" + photo);
        assertTrue(photo.contains("方块坐标 (12, 64, 34)"), "小节里要带取景坐标：" + photo);
        // 拍照轮也是这一轮，来源照样拼在后面。
        assertTrue(photo.contains("第 3 回合"), "来源文本在拍照轮同样要拼：" + photo);
    }

    @Test
    void photo_turn_with_flat_aim_uses_flat_text() {
        String text = prompt(ChatTurn.photo(PhotoAim.flat(12, 64, 34), "看看这"));
        assertTrue(text.contains("沙盘平面格 (12, 34)，地表 y=64"), "平面格的文案要对：" + text);
        assertTrue(text.contains("没打到地面") == false, "有坐标就不该是没打到地面：" + text);
    }

    @Test
    void photo_turn_without_aim_still_has_the_section() {
        String text = prompt(ChatTurn.photo(PhotoAim.none(), "看看这"));
        assertTrue(text.contains(YumoAiSession.PHOTO_TURN_HEADER), "没打到地面也要说清是拍照轮：" + text);
        assertTrue(text.contains("没打到地面"), "没有坐标时补上这句话：" + text);
    }

    // ------------------------------------------------------------------ 老接口兼容

    @Test
    void legacy_supplier_becomes_the_default_source() {
        YumoAiSession.setContextProvider((java.util.function.Supplier<String>) () -> "第 5 回合；金币 12");
        String text = prompt(ChatTurn.chat("在干嘛"));
        assertTrue(text.contains(YumoAiSession.WORLD_CONTEXT_HEADER), "老接口的标题要留着：" + text);
        assertTrue(text.contains("第 5 回合；金币 12"), "老接口的文本要照拼：" + text);
        assertEquals(1, YumoAiSession.contextSources().size(), "老接口就是 default 这一个来源");
        assertEquals("default", YumoAiSession.contextSources().get(0).id(), "老接口注册的就是 default 来源");
    }

    @Test
    void legacy_provider_is_same_source_and_still_overwrites() {
        ContextProvider first = msg -> "第一个来源";
        YumoAiSession.setContextProvider(first);
        String afterFirst = prompt(ChatTurn.chat("在干嘛"));
        assertTrue(afterFirst.contains("第一个来源"), "老接口的文本要照拼：" + afterFirst);
        assertFalse(afterFirst.contains(YumoAiSession.WORLD_CONTEXT_HEADER),
                "ContextProvider 版不带世界状态标题：" + afterFirst);

        // 同一个 default：后设置的覆盖先设置的（位置不变）。
        YumoAiSession.setContextProvider((ContextProvider) msg -> "第二个来源");
        String afterSecond = prompt(ChatTurn.chat("在干嘛"));
        assertTrue(afterSecond.contains("第二个来源"), "后设置的要赢：" + afterSecond);
        assertFalse(afterSecond.contains("第一个来源"), "先设置的要被盖掉：" + afterSecond);
        assertEquals(1, YumoAiSession.contextSources().size(), "还是同一个来源，没有多出一份");
    }

    @Test
    void other_sources_are_unaffected_when_default_is_set() {
        YumoAiSession.registerContextSource(source("world", "世界信息"));
        YumoAiSession.setContextProvider((ContextProvider) msg -> "模组自己的");
        String text = prompt(ChatTurn.chat("在干嘛"));
        int world = text.indexOf("世界信息");
        int mod = text.indexOf("模组自己的");
        assertTrue(world < mod, "default 在注册之后，还是按顺序往后接：" + text);
        YumoAiSession.unregisterContextSource("default");
        assertFalse(prompt(ChatTurn.chat("在干嘛")).contains("模组自己的"),
                "default 注销之后其它来源还在，只是它自己没了");
    }

    @Test
    void clear_context_sources_removes_everything() {
        YumoAiSession.registerContextSource(source("a", "AAA"));
        YumoAiSession.setContextProvider((ContextProvider) msg -> "BBB");
        YumoAiSession.clearContextSources();
        assertTrue(YumoAiSession.contextSources().isEmpty(), "全清之后表是空的");
        assertEquals(YumoAiSession.DEFAULT_SYSTEM_PROMPT, prompt(ChatTurn.chat("在干嘛")));
    }

    @Test
    void sources_are_asked_every_round_in_the_same_order() {
        List<String> asked = new ArrayList<>();
        YumoAiSession.registerContextSource(new ContextSource() {
            @Override
            public String id() {
                return "a";
            }

            @Override
            public String textFor(ChatTurn turn) {
                asked.add("a");
                return "A";
            }
        });
        YumoAiSession.registerContextSource(new ContextSource() {
            @Override
            public String id() {
                return "b";
            }

            @Override
            public String textFor(ChatTurn turn) {
                asked.add("b");
                return "B";
            }
        });
        prompt(ChatTurn.chat("第一轮"));
        prompt(ChatTurn.chat("第二轮"));
        assertEquals(List.of("a", "b", "a", "b"), asked, "每轮都按顺序问一遍");
    }
}
