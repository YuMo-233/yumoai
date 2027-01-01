package com.yumo233.yumoai.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** 专用 llama-server 子进程与原生分词、续写协议。 */
final class FunctionGemmaServer implements FunctionGemmaClient.Server {
    private static final String LOOPBACK = "127.0.0.1";
    private static final int CONTEXT = 8192;
    private static final int MAX_GENERATION = 256;
    private static final String END_CALL = "<end_function_call>";
    private static final String START_RESPONSE = "<start_function_response>";
    private static final List<String> TEMPLATE_MARKERS = List.of("<bos>", "<start_of_turn>", "<end_of_turn>",
            "<start_function_declaration>", "<end_function_declaration>",
            "<start_function_call>", END_CALL, "<escape>", START_RESPONSE);
    private static final Pattern CALL_MARKERS = Pattern.compile("<start_function_call>|<end_function_call>|<escape>");
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .proxy(ProxySelector.of(null))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private final Process process;
    private final URI endpoint;
    private final String key;
    private Map<Integer, String> completionMarkers;

    private FunctionGemmaServer(Process process, int port, String key) {
        this.process = process;
        this.endpoint = URI.create("http://" + LOOPBACK + ":" + port);
        this.key = key;
    }

    static FunctionGemmaServer start(Path executable, Path model) throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(LOOPBACK, 0));
            port = socket.getLocalPort();
        }
        String key = UUID.randomUUID().toString();
        ProcessBuilder builder = new ProcessBuilder(command(executable, model, port, key));
        builder.directory(executable.getParent().toFile());
        // 本进程的 CPU、模型、端口和访问范围由上面的专用参数独立设置。
        builder.environment().keySet().removeIf(name -> name.regionMatches(true, 0, "LLAMA_ARG_", 0, 10));
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        return new FunctionGemmaServer(builder.start(), port, key);
    }

    static List<String> command(Path executable, Path model, int port, String key) {
        int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
        return List.of(executable.toString(), "-m", model.toString(), "--host", LOOPBACK,
                "--port", Integer.toString(port), "--api-key", key, "--parallel", "1",
                "--device", "none", "-ngl", "0", "-t", Integer.toString(threads), "-c", Integer.toString(CONTEXT),
                "--special", "--no-webui", "--no-context-shift");
    }

    @Override
    public boolean isAlive() {
        return process.isAlive();
    }

    @Override
    public void stop() {
        process.destroyForcibly();
    }

    @Override
    public void awaitReady() throws IOException, InterruptedException {
        while (isAlive()) {
            if (healthy()) {
                JsonObject probe = tokenizerInput(String.join("", TEMPLATE_MARKERS), false);
                probe.addProperty("with_pieces", true);
                completionMarkers = validateTokenizer(post("/tokenize", probe));
                if (isAlive()) {
                    return;
                }
                break;
            }
            Thread.sleep(200);
        }
        throw new IOException("FunctionGemma 进程在启动期间退出");
    }

    @Override
    public String complete(String prompt) throws IOException, InterruptedException {
        JsonObject tokenized = post("/tokenize", tokenizerInput(prompt, !prompt.startsWith("<bos>")));
        JsonArray tokens = array(tokenized, "tokens");
        if (tokens.isEmpty() || tokens.size() > CONTEXT - MAX_GENERATION) {
            throw new IOException("FunctionGemma 模板令牌数超出可用上下文");
        }
        return completionContent(post("/completion", completionInput(tokens)), completionMarkers);
    }

    private boolean healthy() throws InterruptedException {
        try {
            HttpRequest request = request("/health").timeout(Duration.ofSeconds(2)).GET().build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200;
        } catch (IOException ignored) {
            return false;
        }
    }

    private JsonObject post(String path, JsonObject payload) throws IOException, InterruptedException {
        if (!isAlive()) {
            throw new IOException("FunctionGemma 进程已退出");
        }
        HttpRequest request = request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("FunctionGemma " + path + " 返回 HTTP " + response.statusCode());
        }
        try {
            return JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (IllegalStateException | com.google.gson.JsonSyntaxException error) {
            throw new IOException("FunctionGemma " + path + " 返回了无效 JSON", error);
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(endpoint.resolve(path)).header("Authorization", "Bearer " + key);
    }

    static JsonObject tokenizerInput(String content, boolean addSpecial) {
        JsonObject input = new JsonObject();
        input.addProperty("content", content);
        input.addProperty("add_special", addSpecial);
        input.addProperty("parse_special", true);
        return input;
    }

    static JsonObject completionInput(JsonArray prompt) {
        JsonObject input = new JsonObject();
        input.add("prompt", prompt);
        input.addProperty("stream", false);
        input.addProperty("temperature", 0);
        input.addProperty("n_predict", MAX_GENERATION);
        input.addProperty("cache_prompt", false);
        input.addProperty("return_tokens", true);
        JsonArray stop = new JsonArray();
        stop.add(START_RESPONSE);
        input.add("stop", stop);
        return input;
    }

    static Map<Integer, String> validateTokenizer(JsonObject response) throws IOException {
        JsonArray tokens = array(response, "tokens");
        if (tokens.size() != TEMPLATE_MARKERS.size()) {
            throw new IOException("FunctionGemma 模板控制符没有被解析成独立令牌");
        }
        Map<Integer, String> markers = new HashMap<>();
        for (int i = 0; i < tokens.size(); i++) {
            String expected = TEMPLATE_MARKERS.get(i);
            JsonElement token = tokens.get(i);
            if (!token.isJsonObject() || !expected.equals(string(token.getAsJsonObject(), "piece"))) {
                throw new IOException("FunctionGemma 控制符往返验证失败 " + expected);
            }
            int id = tokenId(token.getAsJsonObject().get("id"));
            if (markers.putIfAbsent(id, expected) != null) {
                throw new IOException("FunctionGemma 控制符令牌 ID 重复");
            }
        }
        markers.values().removeIf(marker -> !START_RESPONSE.equals(marker) && !CALL_MARKERS.matcher(marker).matches());
        return Map.copyOf(markers);
    }

    static String completionContent(JsonObject response, Map<Integer, String> completionMarkers) throws IOException {
        String stopType = string(response, "stop_type");
        JsonElement truncated = response.get("truncated");
        if (!Set.of("eos", "word").contains(stopType) || (truncated != null
                && (!truncated.isJsonPrimitive() || !truncated.getAsJsonPrimitive().isBoolean()
                        || truncated.getAsBoolean()))) {
            throw new IOException("FunctionGemma 回复未完整结束");
        }
        String content = string(response, "content");
        boolean stoppedAtResponse = "word".equals(stopType);
        if (content.contains(START_RESPONSE) || (stoppedAtResponse
                && (!START_RESPONSE.equals(string(response, "stopping_word")) || !content.endsWith(END_CALL)))) {
            throw new IOException("FunctionGemma 在工具调用结束符之外进入工具响应");
        }
        List<String> printedMarkers = CALL_MARKERS.matcher(content).results().map(MatchResult::group).toList();
        if (stoppedAtResponse) {
            // llama-server 保留触发文本停止的原始词元，原厂模板把两个控制符相邻输出。
            printedMarkers = new ArrayList<>(printedMarkers);
            printedMarkers.add(START_RESPONSE);
        }
        List<String> decodedMarkers = new ArrayList<>();
        JsonArray tokens = array(response, "tokens");
        String previousMarker = null;
        for (int i = 0; i < tokens.size(); i++) {
            String marker = completionMarkers.get(tokenId(tokens.get(i)));
            if (START_RESPONSE.equals(marker)
                    && (!stoppedAtResponse || i != tokens.size() - 1 || !END_CALL.equals(previousMarker))) {
                throw new IOException("FunctionGemma 工具响应起始词元位置错误");
            }
            if (marker != null) decodedMarkers.add(marker);
            previousMarker = marker;
        }
        if (!printedMarkers.equals(decodedMarkers)) {
            throw new IOException("FunctionGemma 回复的控制符与原始令牌不一致");
        }
        return content;
    }

    private static JsonArray array(JsonObject response, String name) throws IOException {
        JsonElement element = response.get(name);
        if (element == null || !element.isJsonArray()) {
            throw new IOException("FunctionGemma 响应缺少数组 " + name);
        }
        return element.getAsJsonArray();
    }

    private static String string(JsonObject response, String name) throws IOException {
        JsonElement element = response.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IOException("FunctionGemma 响应缺少文本 " + name);
        }
        return element.getAsString();
    }

    private static int tokenId(JsonElement element) throws IOException {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IOException("FunctionGemma 响应缺少令牌 ID");
        }
        try {
            return Integer.parseInt(element.getAsString());
        } catch (NumberFormatException error) {
            throw new IOException("FunctionGemma 响应包含无效令牌 ID", error);
        }
    }
}
