package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FunctionGemmaClientTest {
    @TempDir
    Path home;

    @Test
    void absentDedicatedModelDoesNotCreateFilesOrUseChatModel() throws IOException {
        Path qwen = home.resolve("models/qwen.gguf");
        Files.createDirectories(qwen.getParent());
        Files.createFile(qwen);
        AtomicInteger starts = new AtomicInteger();
        FunctionGemmaClient client = new FunctionGemmaClient(() -> home, Duration.ofSeconds(5), (exe, model) -> {
            starts.incrementAndGet();
            return new FakeServer(false);
        });

        assertEquals(FunctionGemmaClient.State.MISSING_MODEL, client.snapshot().state());
        assertInstanceOf(IOException.class, assertThrows(CompletionException.class,
                () -> client.submit("template").join()).getCause());
        assertEquals(0, starts.get());
        try (var files = Files.list(home)) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void firstRequestStartsOnceAndReturnsUnmodifiedText() throws Exception {
        installFiles();
        AtomicInteger starts = new AtomicInteger();
        FakeServer server = new FakeServer(false);
        FunctionGemmaClient client = new FunctionGemmaClient(() -> home, Duration.ofSeconds(5), (exe, model) -> {
            assertEquals(EnginePaths.resolveExe(home), exe);
            assertEquals(home.resolve("models/functiongemma-270m-it.gguf"), model);
            starts.incrementAndGet();
            return server;
        });
        try {
            assertEquals(FunctionGemmaClient.State.STOPPED, client.snapshot().state());
            assertEquals(0, starts.get());
            assertEquals(FakeServer.CONTENT, client.submit("prompt 1").get(5, TimeUnit.SECONDS));
            assertTrue(client.snapshot().ready());
            assertEquals(FakeServer.CONTENT, client.submit("prompt 2").get(5, TimeUnit.SECONDS));
            assertEquals(1, starts.get());
            assertEquals(1, server.readinessChecks.get());
        } finally {
            client.stop();
        }
        assertFalse(server.isAlive());
        assertEquals(FunctionGemmaClient.State.STOPPED, client.snapshot().state());
    }

    @Test
    void cancellationRecyclesProcessAndAllowsRetry() throws Exception {
        installFiles();
        AtomicInteger starts = new AtomicInteger();
        FakeServer first = new FakeServer(true);
        FakeServer second = new FakeServer(false);
        FunctionGemmaClient client = new FunctionGemmaClient(() -> home, Duration.ofSeconds(5),
                (exe, model) -> starts.getAndIncrement() == 0 ? first : second);
        try {
            CompletableFuture<String> request = client.submit("old prompt");
            assertTrue(first.generating.await(5, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class,
                    () -> client.submit("concurrent prompt").join()).getCause());
            assertTrue(request.cancel(true));
            assertTrue(request.isCancelled());
            assertFalse(first.isAlive());
            assertEquals(FakeServer.CONTENT, client.submit("new prompt").get(5, TimeUnit.SECONDS));
            assertEquals(2, starts.get());
        } finally {
            client.stop();
        }
    }

    @Test
    void timeoutRecyclesProcessAndDiscardsLateOutput() throws Exception {
        installFiles();
        FakeServer server = new FakeServer(true);
        FunctionGemmaClient client = new FunctionGemmaClient(() -> home, Duration.ofSeconds(1), (exe, model) -> server);
        try {
            CompletableFuture<String> request = client.submit("template");
            assertTrue(server.generating.await(5, TimeUnit.SECONDS));
            assertInstanceOf(TimeoutException.class, assertThrows(ExecutionException.class,
                    () -> request.get(5, TimeUnit.SECONDS)).getCause());
            assertFalse(server.isAlive());
            assertEquals(FunctionGemmaClient.State.FAILED, client.snapshot().state());
        } finally {
            client.stop();
        }
    }

    private void installFiles() throws IOException {
        Path exe = EnginePaths.resolveExe(home);
        Files.createDirectories(exe.getParent());
        Files.createFile(exe);
        Path models = Files.createDirectories(EnginePaths.resolveModelsDir(home));
        Files.createFile(models.resolve(EnginePaths.FUNCTION_GEMMA_MODEL));
    }

    private static final class FakeServer implements FunctionGemmaClient.Server {
        private static final String CONTENT = "<start_function_call>call:query{}<end_function_call>\n";

        private final CountDownLatch generating = new CountDownLatch(1);
        private final CountDownLatch stopped = new CountDownLatch(1);
        private final AtomicInteger readinessChecks = new AtomicInteger();
        private final boolean waitForStop;

        private FakeServer(boolean waitForStop) {
            this.waitForStop = waitForStop;
        }

        @Override
        public boolean isAlive() {
            return stopped.getCount() != 0;
        }

        @Override
        public void awaitReady() {
            readinessChecks.incrementAndGet();
        }

        @Override
        public String complete(String prompt) throws InterruptedException {
            generating.countDown();
            if (waitForStop) {
                try {
                    stopped.await();
                } catch (InterruptedException ignored) {
                    // 模拟底层在取消后仍交回一个已经生成的回复。
                }
            }
            return CONTENT;
        }

        @Override
        public void stop() {
            stopped.countDown();
        }
    }
}
