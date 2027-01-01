package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class FunctionGemmaServerTest {
    @Test
    void commandUsesCpuLoopbackAndKeepsControlTokens() {
        List<String> command = FunctionGemmaServer.command(Path.of("llama-server.exe"), Path.of("model.gguf"),
                31337, "test-key");
        assertEquals("127.0.0.1", command.get(command.indexOf("--host") + 1));
        assertEquals("none", command.get(command.indexOf("--device") + 1));
        assertEquals("0", command.get(command.indexOf("-ngl") + 1));
        assertTrue(command.contains("--special"));
    }

    @Test
    void requestsNativeTokenArrayAndRetainsRawOutput() throws IOException {
        JsonObject tokenize = FunctionGemmaServer.tokenizerInput("<bos>原生模板", false);
        assertEquals("<bos>原生模板", tokenize.get("content").getAsString());
        assertTrue(tokenize.get("parse_special").getAsBoolean());
        assertFalse(tokenize.get("add_special").getAsBoolean());
        JsonObject request = FunctionGemmaServer.completionInput(ids(2, 105));
        assertEquals(ids(2, 105), request.getAsJsonArray("prompt"));
        assertFalse(request.get("stream").getAsBoolean());
        assertTrue(request.get("return_tokens").getAsBoolean());
        assertEquals(1, request.getAsJsonArray("stop").size());
        assertEquals("<start_function_response>", request.getAsJsonArray("stop").get(0).getAsString());

        String content = "<start_function_call>call:query{topic:<escape>world<escape>}<end_function_call>\n";
        JsonObject response = completion(content, "eos", ids(48, 90, 52, 91, 52, 92, 49, 1));
        assertEquals(content, FunctionGemmaServer.completionContent(response, FunctionGemmaServer.validateTokenizer(vocab())));
    }

    @Test
    void responseBoundaryKeepsEndCallAndRejectsPrematureStop() throws IOException {
        Map<Integer, String> markers = FunctionGemmaServer.validateTokenizer(vocab());
        String content = "<start_function_call>call:query{}<end_function_call>";
        JsonObject stopped = completion(content, "word", ids(48, 90, 49, 50));
        stopped.addProperty("stopping_word", "<start_function_response>");
        assertEquals(content, FunctionGemmaServer.completionContent(stopped, markers));

        for (JsonArray tokens : List.of(ids(48, 90, 49), ids(48, 90, 49, 91, 50), ids(48, 90, 49, 50, 91))) {
            stopped.add("tokens", tokens);
            assertThrows(IOException.class, () -> FunctionGemmaServer.completionContent(stopped, markers));
        }
        stopped.add("tokens", ids(48, 90, 49, 50));
        stopped.addProperty("stopping_word", "<end_function_call>");
        assertThrows(IOException.class, () -> FunctionGemmaServer.completionContent(stopped, markers));
        stopped.addProperty("stopping_word", "<start_function_response>");
        stopped.addProperty("content", "<start_function_call>call:query{}");
        stopped.add("tokens", ids(48, 90, 50));
        assertThrows(IOException.class, () -> FunctionGemmaServer.completionContent(stopped, markers));
    }

    @Test
    void rejectsWrongVocabularyAndUnfaithfulOrIncompleteOutputs() throws IOException {
        JsonObject invalidVocabulary = vocab();
        invalidVocabulary.getAsJsonArray("tokens").get(5).getAsJsonObject().addProperty("piece", "ordinary text");
        assertThrows(IOException.class, () -> FunctionGemmaServer.validateTokenizer(invalidVocabulary));

        Map<Integer, String> markers = FunctionGemmaServer.validateTokenizer(vocab());
        JsonObject dropped = completion("call:query{}", "eos", ids(48, 90, 49));
        assertThrows(IOException.class, () -> FunctionGemmaServer.completionContent(dropped, markers));
        JsonObject plainTextMarker = completion("<start_function_call>call:query{}<end_function_call>", "eos", ids(90));
        assertThrows(IOException.class, () -> FunctionGemmaServer.completionContent(plainTextMarker, markers));
        JsonObject cutoff = completion("<start_function_call>", "limit", ids(48));
        assertThrows(IOException.class, () -> FunctionGemmaServer.completionContent(cutoff, markers));
        JsonObject hiddenResponse = completion("<start_function_call>call:query{}<end_function_call>", "eos",
                ids(48, 90, 49, 50, 1));
        assertThrows(IOException.class, () -> FunctionGemmaServer.completionContent(hiddenResponse, markers));
        JsonObject noCall = completion("没有调用<end_of_turn>", "eos", ids(29, 106, 1));
        assertEquals("没有调用<end_of_turn>", FunctionGemmaServer.completionContent(noCall, markers));
        noCall.addProperty("truncated", "false");
        assertThrows(IOException.class, () -> FunctionGemmaServer.completionContent(noCall, markers));
    }

    private static JsonObject vocab() {
        List<String> pieces = List.of("<bos>", "<start_of_turn>", "<end_of_turn>", "<start_function_declaration>",
                "<end_function_declaration>", "<start_function_call>", "<end_function_call>", "<escape>",
                "<start_function_response>");
        int[] ids = {2, 105, 106, 46, 47, 48, 49, 52, 50};
        JsonArray tokens = new JsonArray();
        for (int i = 0; i < pieces.size(); i++) {
            JsonObject token = new JsonObject();
            token.addProperty("id", ids[i]);
            token.addProperty("piece", pieces.get(i));
            tokens.add(token);
        }
        JsonObject response = new JsonObject();
        response.add("tokens", tokens);
        return response;
    }

    private static JsonArray ids(int... ids) {
        JsonArray tokens = new JsonArray();
        for (int id : ids) {
            tokens.add(id);
        }
        return tokens;
    }

    private static JsonObject completion(String content, String stopType, JsonArray tokens) {
        JsonObject response = new JsonObject();
        response.addProperty("content", content);
        response.addProperty("stop_type", stopType);
        response.add("tokens", tokens);
        return response;
    }
}
