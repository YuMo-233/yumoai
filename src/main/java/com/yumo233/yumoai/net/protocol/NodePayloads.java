package com.yumo233.yumoai.net.protocol;

import com.yumo233.yumoai.model.NodeEntry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * payload 的字段级编解码，刻意不碰 {@code FriendlyByteBuf}。
 *
 * <p>测试类路径里没有 netty（JUnit 单测拿不到 MC 的类），所以把字节布局放在这层纯 Java 里，
 * MC 侧的 {@code StreamCodec} 只做「写一个 byte[] / 读一个 byte[]」的薄包装。N4 的 roundtrip 直接测这里。
 */
public final class NodePayloads {

    /** 单条 payload 的字节上限，超了就当脏数据丢掉。 */
    public static final int MAX_BYTES = 256 * 1024;
    /** 表里最多几条，防止被刷爆。 */
    public static final int MAX_ENTRIES = 256;
    /** host / playerName / modelId / apiKey 各自的字符上限。 */
    public static final int MAX_STRING = 256;

    private NodePayloads() {
    }

    public static byte[] encodeEntry(NodeEntry entry) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(160);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            writeEntry(out, entry);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    public static NodeEntry decodeEntry(byte[] raw) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(require(raw)))) {
            return readEntry(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static byte[] encodeTable(List<NodeEntry> entries) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            List<NodeEntry> list = entries == null ? List.of() : entries;
            int count = Math.min(list.size(), MAX_ENTRIES);
            out.writeShort(count);
            for (int i = 0; i < count; i++) {
                writeEntry(out, list.get(i));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    public static List<NodeEntry> decodeTable(byte[] raw) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(require(raw)))) {
            int count = in.readUnsignedShort();
            if (count > MAX_ENTRIES) {
                throw new IOException("节点表条目过多：" + count);
            }
            List<NodeEntry> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                list.add(readEntry(in));
            }
            return List.copyOf(list);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void writeEntry(DataOutputStream out, NodeEntry entry) throws IOException {
        NodeEntry e = entry == null
                ? new NodeEntry(null, "", "", 0, "", "", 0, false)
                : entry;
        out.writeLong(e.playerId().getMostSignificantBits());
        out.writeLong(e.playerId().getLeastSignificantBits());
        writeString(out, e.playerName());
        writeString(out, e.host());
        out.writeInt(e.port());
        writeString(out, e.apiKey());
        writeString(out, e.modelId());
        out.writeByte(e.slots());
        out.writeBoolean(e.sharing());
    }

    public static NodeEntry readEntry(DataInputStream in) throws IOException {
        UUID id = new UUID(in.readLong(), in.readLong());
        String name = readString(in);
        String host = readString(in);
        int port = in.readInt();
        String apiKey = readString(in);
        String modelId = readString(in);
        int slots = in.readUnsignedByte();
        boolean sharing = in.readBoolean();
        return new NodeEntry(id, name, host, port, apiKey, modelId, slots, sharing);
    }

    static void writeString(DataOutputStream out, String value) throws IOException {
        String s = value == null ? "" : value;
        if (s.length() > MAX_STRING) {
            s = s.substring(0, MAX_STRING);
        }
        out.writeUTF(s);
    }

    static String readString(DataInputStream in) throws IOException {
        String s = in.readUTF();
        if (s.length() > MAX_STRING) {
            throw new IOException("字符串过长：" + s.length());
        }
        return s;
    }

    private static byte[] require(byte[] raw) throws IOException {
        if (raw == null) {
            throw new IOException("payload 是 null");
        }
        if (raw.length > MAX_BYTES) {
            throw new IOException("payload 过大：" + raw.length);
        }
        return raw;
    }
}