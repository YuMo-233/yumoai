package com.yumo233.yumoai.net.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.model.NodeEntry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** N4：payload 编解码 roundtrip，全字段 + 中文玩家名。 */
class PayloadCodecTest {

    private static final UUID ID = UUID.fromString("12345678-90ab-cdef-1234-567890abcdef");

    private static NodeEntry sample() {
        return new NodeEntry(ID, "郁子酱", "192.168.10.23", 11437,
                "0123456789abcdef0123456789abcdef",
                "Qwen3.5-4B-Q4_K_M.gguf|2740937888|0a1b2c3d4e5f6071", 3, true);
    }

    @Test
    @DisplayName("单条 NodeEntry 全字段 roundtrip（含中文名）")
    void entryRoundtrip() {
        NodeEntry original = sample();
        NodeEntry decoded = NodePayloads.decodeEntry(NodePayloads.encodeEntry(original));
        assertEquals(original, decoded);
        assertEquals("郁子酱", decoded.playerName());
        assertEquals(3, decoded.slots());
        assertTrue(decoded.sharing());
    }

    @Test
    @DisplayName("节点表 roundtrip：多条、空表、顺序保持")
    void tableRoundtrip() {
        NodeEntry a = sample();
        NodeEntry b = new NodeEntry(UUID.randomUUID(), "Bob", "10.0.0.2", 11434, "k2",
                "m.gguf|1|deadbeefdeadbeef", 1, false);
        List<NodeEntry> list = List.of(a, b);

        List<NodeEntry> decoded = NodePayloads.decodeTable(NodePayloads.encodeTable(list));
        assertEquals(list, decoded);

        assertTrue(NodePayloads.decodeTable(NodePayloads.encodeTable(List.of())).isEmpty());
        assertTrue(NodePayloads.decodeTable(NodePayloads.encodeTable(null)).isEmpty());
    }

    @Test
    @DisplayName("超长字符串被截断到 256 字符，不炸编码")
    void longStringTruncated() {
        String longName = "长".repeat(400);
        NodeEntry e = new NodeEntry(ID, longName, "h", 1, "k", "m|1|deadbeefdeadbeef", 1, true);
        NodeEntry decoded = NodePayloads.decodeEntry(NodePayloads.encodeEntry(e));
        assertEquals(NodePayloads.MAX_STRING, decoded.playerName().length());
    }

    @Test
    @DisplayName("截断后仍是合法 UTF-8 / UTF-16 编码，不产生半个字符")
    void truncatedStringStillDecodes() throws IOException {
        NodeEntry e = new NodeEntry(ID, "郁".repeat(300), "h", 1, "k", "m|1|deadbeefdeadbeef", 1, true);
        byte[] raw = NodePayloads.encodeEntry(e);
        NodeEntry decoded = NodePayloads.decodeEntry(raw);
        assertEquals(256, decoded.playerName().length());
        assertTrue(decoded.playerName().chars().allMatch(c -> c == '郁'));
    }

    @Test
    @DisplayName("空 / null 字段都能安全编解码")
    void nullFields() {
        NodeEntry e = new NodeEntry(null, null, null, 0, null, null, 0, false);
        NodeEntry decoded = NodePayloads.decodeEntry(NodePayloads.encodeEntry(e));
        assertEquals("", decoded.playerName());
        assertEquals("", decoded.host());
        assertEquals("", decoded.apiKey());
        assertEquals(0, decoded.port());
    }

    @Test
    @DisplayName("超过 256 KiB 的脏 payload 直接拒绝")
    void oversizedRejected() {
        byte[] huge = new byte[NodePayloads.MAX_BYTES + 1];
        assertThrows(java.io.UncheckedIOException.class, () -> NodePayloads.decodeEntry(huge));
        assertThrows(java.io.UncheckedIOException.class, () -> NodePayloads.decodeTable(huge));
    }

    @Test
    @DisplayName("端口 / 槽位越界在构造时被钳制")
    void clamps() {
        NodeEntry e = new NodeEntry(ID, "x", "h", 99999, "k", "m|1|deadbeefdeadbeef", 999, true);
        assertEquals(65535, e.port());
        assertEquals(64, e.slots());

        NodeEntry neg = new NodeEntry(ID, "x", "h", -5, "k", "m|1|deadbeefdeadbeef", -1, true);
        assertEquals(0, neg.port());
        assertEquals(0, neg.slots());
    }

    @Test
    @DisplayName("writeEntry/readEntry 以流的形式也能 roundtrip")
    void streamRoundtrip() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            NodePayloads.writeEntry(dos, sample());
            NodePayloads.writeEntry(dos, null);
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            assertEquals(sample(), NodePayloads.readEntry(in));
            assertEquals("", NodePayloads.readEntry(in).playerName());
        }
    }
}
