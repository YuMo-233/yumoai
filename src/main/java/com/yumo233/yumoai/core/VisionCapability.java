package com.yumo233.yumoai.core;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.model.NodeStatus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 当前这个引擎到底能不能看图 —— 问它自己的 {@code GET /props}。
 *
 * <p>以前是看 {@code [engine] mmproj} 配没配来猜；配了也可能配错、也可能模型本身不支持，
 * 猜错了要么白拍一张要么直接死路。现在改成问引擎要答案：{@code /props} 里的
 * {@code modalities.vision} 是它自己报的能力。</p>
 *
 * <p><b>什么时候查：</b>引擎就绪（每次重启都重来一遍）时查一次，结果缓存到下次重启 / 换节点。
 * 查不到（超时、连不上、返回看不懂）就停在 {@link State#UNKNOWN}，调用方按「看不了图」处理，
 * 但状态留着 UNKNOWN 以便下次再查 —— 别把一次网络抖动当成永久结论。</p>
 *
 * <p><b>{@code mmproj} 只剩一个用处：</b>没配视觉投影文件时连查都不用查，直接判
 * {@link State#NO}（引擎那边肯定没有视觉塔，省一次请求）。</p>
 *
 * <p>这个类不碰界面、不碰 {@code Minecraft}，只做「问 + 记」，所以纯 Java 单测能直接跑。</p>
 */
public final class VisionCapability {

    private static final Logger LOGGER = LoggerFactory.getLogger("yumoai-ai");

    /** 判定不了 / 没有视觉 / 有视觉。 */
    public enum State {
        /** 还没查到，或者查失败了；调用方按「看不了图」处理。 */
        UNKNOWN,
        /** 引擎自报能看图。 */
        YES,
        /** 引擎自报看不了图（或者压根没配视觉投影文件）。 */
        NO
    }

    /** 降级时给玩家看的那句话；真正的提示文案由 {@code YumoAi.sendPhoto} 拼（要带第几张）。 */
    public static final String DEGRADED_NOTICE = "当前模型看不了图，这次只发文字。";

    /** 一次 {@code /props} 的结果：{@code status <= 0} 表示压根没连上。 */
    public record Props(int status, String body) {
    }

    /** 取 {@code /props} 的手段；单测换成假实现，真机走 HTTP。 */
    @FunctionalInterface
    public interface Fetcher {
        Props fetch(String baseUrl, String apiKey);
    }

    /** 查询超时：引擎刚起来时可能慢一点，但别把拍照卡住。 */
    static final Duration PROBE_TIMEOUT = Duration.ofSeconds(5);

    /** 同一个节点两次自动重查之间的最小间隔，别每轮对话都去打一次。 */
    static final long REPROBE_INTERVAL_MS = 10_000L;

    private static final Object LOCK = new Object();
    private static final long NODE_CAPABILITY_TTL_MS = 60_000L;
    private static final ConcurrentHashMap<Endpoint, NodeProbe> NODE_PROBES = new ConcurrentHashMap<>();

    private record Endpoint(String baseUrl, String apiKey) {
        static Endpoint of(NodeStatus node) {
            return new Endpoint(keyOf(node.baseUrl()), node.apiKey());
        }
    }

    private record NodeProbe(State state, long refreshAfterMs) {
    }

    private static volatile State state = State.UNKNOWN;

    /** 上次查的是哪个 baseUrl；空串 = 还没有可信结论。 */
    private static volatile String probedKey = "";

    private static volatile long lastProbeAtMs;

    private static volatile boolean probing;

    private static volatile Fetcher fetcher = VisionCapability::httpFetch;

    private VisionCapability() {
    }

    public static State state() {
        return state;
    }

    /** 能看图才返回 true；没查到（UNKNOWN）也算不能。 */
    public static boolean canSeeImages() {
        return state == State.YES;
    }

    /** 回到「不知道」：引擎重启、换节点、手填配置之后都要来一下。 */
    public static void reset() {
        synchronized (LOCK) {
            state = State.UNKNOWN;
            probedKey = "";
            NODE_PROBES.clear();
        }
    }

    /** 单测注入用：{@code null} 恢复成真的 HTTP。 */
    public static void setFetcher(Fetcher stub) {
        fetcher = stub == null ? VisionCapability::httpFetch : stub;
        reset();
    }

    /**
     * 引擎就绪：先回到 UNKNOWN，再在后台查一次（不占调用方线程）。
     *
     * @param baseUrl           引擎地址，形如 {@code http://127.0.0.1:8080}
     * @param apiKey            引擎密钥
     * @param mmprojConfigured  配没配视觉投影文件；没配就直接判 {@link State#NO}，不发请求
     */
    public static void noteEngineReady(String baseUrl, String apiKey, boolean mmprojConfigured) {
        reset();
        if (!mmprojConfigured) {
            state = State.NO;
            probedKey = keyOf(baseUrl);
            LOGGER.info("[yumoai-ai] 没配视觉投影文件，按看不了图处理");
            return;
        }
        Thread t = new Thread(() -> probeNow(baseUrl, apiKey, true), "yumoai-ai-vision-probe");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 换了节点 / 换了 baseUrl：结论作废，需要时再查。
     *
     * <p>同一个地址且已经有结论就不动；地址变了立刻回到 UNKNOWN（这期间拍照走降级），
     * 同时按间隔节流补一次后台查询。</p>
     */
    public static void noteBaseUrl(String baseUrl, String apiKey, boolean mmprojConfigured) {
        String key = keyOf(baseUrl);
        if (key.isEmpty() || key.equals(probedKey)) {
            return;
        }
        synchronized (LOCK) {
            if (key.equals(probedKey)) {
                return;
            }
            state = State.UNKNOWN;
            probedKey = "";
        }
        ensureProbed(baseUrl, apiKey, mmprojConfigured);
    }

    /**
     * 该查就查（节流）：没结论、没在查、离上次够久了，才在后台补一次。
     *
     * <p>拍照前调一下就行，不阻塞；查完之前按「看不了图」走降级，不会误发图。</p>
     */
    public static void ensureProbed(String baseUrl, String apiKey, boolean mmprojConfigured) {
        if (!mmprojConfigured) {
            if (state != State.NO) {
                state = State.NO;
            }
            return;
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            return;
        }
        if (state != State.UNKNOWN) {
            return;
        }
        synchronized (LOCK) {
            if (probing) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastProbeAtMs < REPROBE_INTERVAL_MS) {
                return;
            }
            probing = true;
            lastProbeAtMs = now;
        }
        Thread t = new Thread(() -> {
            try {
                probeNow(baseUrl, apiKey, true);
            } finally {
                probing = false;
            }
        }, "yumoai-ai-vision-probe");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 同步查一次，返回查完的状态；单测和后台线程都走这里。
     *
     * @param mmprojConfigured 没配直接 NO，不发请求
     */
    public static State probeNow(String baseUrl, String apiKey, boolean mmprojConfigured) {
        String key = keyOf(baseUrl);
        State result;
        if (!mmprojConfigured) {
            result = State.NO;
        } else if (key.isEmpty()) {
            result = State.UNKNOWN;
        } else {
            Props props;
            try {
                props = fetcher.fetch(baseUrl, apiKey);
            } catch (Throwable t) {
                props = new Props(-1, t.toString());
            }
            result = parseProps(props == null ? -1 : props.status(), props == null ? null : props.body());
        }
        synchronized (LOCK) {
            state = result;
            // 查失败不认这个地址：下次还能再查一次（节流由 ensureProbed 管）。
            probedKey = result == State.UNKNOWN ? "" : key;
            lastProbeAtMs = System.currentTimeMillis();
        }
        if (result == State.UNKNOWN) {
            LOGGER.warn("[yumoai-ai] 没查到视觉能力（{}），这次按看不了图处理", baseUrl);
        } else {
            LOGGER.info("[yumoai-ai] 视觉能力：{}", result);
        }
        return result;
    }

    /**
     * 解析 {@code /props} 的响应。
     *
     * <ul>
     *   <li>HTTP 失败（非 2xx、body 不是 JSON）→ {@link State#UNKNOWN}：不是「没有」，是「没问到」</li>
     *   <li>{@code modalities.vision=true} → {@link State#YES}</li>
     *   <li>{@code modalities.vision=false} → {@link State#NO}</li>
     *   <li>没有 {@code modalities} 字段 / 没有 {@code vision} 字段 → {@link State#NO}（老引擎不报就是不支持）</li>
     * </ul>
     */
    public static State parseProps(int status, String body) {
        if (status < 200 || status >= 300 || body == null || body.isBlank()) {
            return State.UNKNOWN;
        }
        JsonNode root;
        try {
            root = new ObjectMapper().readTree(body);
        } catch (Exception e) {
            return State.UNKNOWN;
        }
        if (root == null || !root.isObject()) {
            return State.UNKNOWN;
        }
        JsonNode modalities = root.get("modalities");
        if (modalities == null || !modalities.isObject()) {
            return State.NO;
        }
        JsonNode vision = modalities.get("vision");
        if (vision == null || vision.isNull()) {
            return State.NO;
        }
        if (!vision.isBoolean()) {
            return State.UNKNOWN;
        }
        return vision.asBoolean() ? State.YES : State.NO;
    }

    /** 拍照发送前确认真实目标节点的视觉能力。查不到时在后台查，调用方可以稍后重试。 */
    static State probeFor(NodeStatus node) {
        Endpoint endpoint = Endpoint.of(node);
        synchronized (LOCK) {
            if (node.source() == NodeStatus.Source.LOCAL && endpoint.baseUrl().equals(probedKey)) {
                return state;
            }
        }
        long now = System.currentTimeMillis();
        NodeProbe probe = NODE_PROBES.get(endpoint);
        if (probe != null && now < probe.refreshAfterMs()) {
            return probe.state();
        }
        NodeProbe pending = new NodeProbe(State.UNKNOWN, Long.MAX_VALUE);
        boolean started = probe == null ? NODE_PROBES.putIfAbsent(endpoint, pending) == null
                : NODE_PROBES.replace(endpoint, probe, pending);
        if (started) {
            Thread worker = new Thread(() -> {
                NodeProbe result = fetchCapability(endpoint);
                NODE_PROBES.replace(endpoint, pending, result);
            }, "yumoai-ai-node-vision-probe");
            worker.setDaemon(true);
            worker.start();
        }
        return State.UNKNOWN;
    }

    /** 发送线程换节点时，可以等备用节点答复，避免把图交给不支持视觉的节点。 */
    static State confirmFor(NodeStatus node) {
        Endpoint endpoint = Endpoint.of(node);
        NodeProbe cached = NODE_PROBES.get(endpoint);
        if (cached != null && cached.state() != State.UNKNOWN
                && System.currentTimeMillis() < cached.refreshAfterMs()) {
            return cached.state();
        }
        NodeProbe result = fetchCapability(endpoint);
        if (cached == null) {
            NODE_PROBES.putIfAbsent(endpoint, result);
        } else {
            NODE_PROBES.replace(endpoint, cached, result);
        }
        return result.state();
    }

    private static NodeProbe fetchCapability(Endpoint endpoint) {
        State result;
        try {
            Props props = fetcher.fetch(endpoint.baseUrl(), endpoint.apiKey());
            result = props == null ? State.UNKNOWN : parseProps(props.status(), props.body());
        } catch (RuntimeException ex) {
            result = State.UNKNOWN;
        }
        long ttl = result == State.UNKNOWN ? REPROBE_INTERVAL_MS : NODE_CAPABILITY_TTL_MS;
        return new NodeProbe(result, System.currentTimeMillis() + ttl);
    }

    /** 拍照前的判定：能看图返回 null，看不了返回一句降级说明（不是拦截）。 */
    public static String guardMessage() {
        return canSeeImages() ? null : DEGRADED_NOTICE;
    }

    private static String keyOf(String baseUrl) {
        if (baseUrl == null) {
            return "";
        }
        String s = baseUrl.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /** 真的去问引擎；连不上 / 超时也算一次结果（{@code status=-1}）。 */
    private static Props httpFetch(String baseUrl, String apiKey) {
        String url = keyOf(baseUrl) + "/props";
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(PROBE_TIMEOUT).GET();
            if (apiKey != null && !apiKey.isBlank()) {
                request.header("x-api-key", apiKey).header("Authorization", "Bearer " + apiKey);
            }
            HttpRequest req = request.build();
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();
            HttpResponse<String> resp = client.send(req,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Props(resp.statusCode(), resp.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Props(-1, "interrupted");
        } catch (Exception e) {
            return new Props(-1, e.toString());
        }
    }
}
