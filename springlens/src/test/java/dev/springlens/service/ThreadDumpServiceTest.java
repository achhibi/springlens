package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class ThreadDumpServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ActuatorClient actuatorClient;
    private ThreadDumpService service;

    @BeforeEach
    void setUp() {
        actuatorClient = mock(ActuatorClient.class);
        service = new ThreadDumpService(actuatorClient, jsonMapper);
    }

    private ObjectNode buildThreadDump() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode threads = payload.putArray("threads");

        ObjectNode runnable = threads.addObject();
        runnable.put("threadName", "http-nio-8080-exec-1");
        runnable.put("threadId", 10);
        runnable.put("threadState", "RUNNABLE");
        runnable.put("lockOwnerId", -1);
        runnable.putArray("stackTrace").add("com.example.Controller.handle(Controller.java:42)");

        ObjectNode blocked = threads.addObject();
        blocked.put("threadName", "order-worker-1");
        blocked.put("threadId", 11);
        blocked.put("threadState", "BLOCKED");
        blocked.put("lockName", "java.lang.Object@abc");
        blocked.put("lockOwnerId", 12);
        blocked.put("lockOwnerName", "order-worker-2");
        blocked.put("blockedTime", 5000);
        blocked.put("blockedCount", 3);
        ArrayNode blockedStack = blocked.putArray("stackTrace");
        for (int i = 0; i < 4; i++) {
            blockedStack.addObject()
                    .put("className", "com.example.OrderService")
                    .put("methodName", "step" + i)
                    .put("fileName", "OrderService.java")
                    .put("lineNumber", i + 1);
        }

        ObjectNode blocked2 = threads.addObject();
        blocked2.put("threadName", "order-worker-2");
        blocked2.put("threadId", 12);
        blocked2.put("threadState", "BLOCKED");
        blocked2.put("lockOwnerId", 11);
        blocked2.put("lockOwnerName", "order-worker-1");
        blocked2.putArray("stackTrace").add("com.example.Repo.lock(Repo.java:7)");

        ObjectNode waiting = threads.addObject();
        waiting.put("threadName", "scheduler-1");
        waiting.put("threadState", "TIMED_WAITING");
        waiting.put("waitedTime", 100);
        waiting.put("waitedCount", 2);
        waiting.putArray("stackTrace");

        ObjectNode waitingNoId = threads.addObject();
        waitingNoId.put("threadState", "WAITING");
        waitingNoId.put("lockOwnerId", -1);
        waitingNoId.putArray("stackTrace");
        return payload;
    }

    @Test
    void reportsAllStateCountsDeadlockCyclesAndDetailedThreads() {
        when(actuatorClient.getJson("/threaddump")).thenReturn(buildThreadDump());

        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("totalThreads").asInt()).isEqualTo(5);
        assertThat(out.get("maxStackFrames").asInt()).isEqualTo(10);
        assertThat(out.get("onlyBlocked").asBoolean()).isFalse();
        assertThat(out.has("threadFilter")).isFalse();

        JsonNode counts = out.get("counts");
        assertThat(counts.get("runnable").asInt()).isEqualTo(1);
        assertThat(counts.get("blocked").asInt()).isEqualTo(2);
        assertThat(counts.get("waiting").asInt()).isEqualTo(1);
        assertThat(counts.get("timedWaiting").asInt()).isEqualTo(1);
        assertThat(counts.get("new").asInt()).isZero();
        assertThat(counts.get("terminated").asInt()).isZero();
        assertThat(counts.get("other").asInt()).isZero();

        assertThat(out.get("deadlockDetected").asBoolean()).isTrue();
        assertThat(out.get("deadlockCycles").size()).isEqualTo(1);
        assertThat(out.get("deadlockCycles").get(0).size()).isEqualTo(2);
        assertThat(out.get("matchedCount").asInt()).isEqualTo(5);
        assertThat(out.get("count").asInt()).isEqualTo(5);
        assertThat(out.get("truncated").asBoolean()).isFalse();

        JsonNode blocked = out.get("threads").get(1);
        assertThat(blocked.get("threadName").asString()).isEqualTo("order-worker-1");
        assertThat(blocked.get("threadId").asLong()).isEqualTo(11);
        assertThat(blocked.get("state").asString()).isEqualTo("BLOCKED");
        assertThat(blocked.get("lockName").asString()).isEqualTo("java.lang.Object@abc");
        assertThat(blocked.get("lockOwnerName").asString()).isEqualTo("order-worker-2");
        assertThat(blocked.get("lockOwnerId").asLong()).isEqualTo(12);
        assertThat(blocked.get("blockedTimeMs").asLong()).isEqualTo(5000);
        assertThat(blocked.get("blockedCount").asLong()).isEqualTo(3);
        assertThat(blocked.get("stackTrace").size()).isEqualTo(4);
        assertThat(blocked.get("stackTrace").get(0).asString())
                .isEqualTo("com.example.OrderService.step0(OrderService.java:1)");
        assertThat(blocked.get("stackTraceTruncated").asBoolean()).isFalse();

        JsonNode noId = out.get("threads").get(4);
        assertThat(noId.get("threadName").asString()).isEmpty();
        assertThat(noId.has("threadId")).isFalse();
        assertThat(noId.get("state").asString()).isEqualTo("WAITING");
    }

    @Test
    void filtersByNameAndBlockedStateWhileKeepingGlobalCountsAndCycles() {
        when(actuatorClient.getJson("/threaddump")).thenReturn(buildThreadDump());

        ObjectNode out = service.inspect("ORDER", true, 2);

        assertThat(out.get("threadFilter").asString()).isEqualTo("ORDER");
        assertThat(out.get("onlyBlocked").asBoolean()).isTrue();
        assertThat(out.get("maxStackFrames").asInt()).isEqualTo(2);
        assertThat(out.get("totalThreads").asInt()).isEqualTo(5);
        assertThat(out.get("counts").get("blocked").asInt()).isEqualTo(2);
        assertThat(out.get("deadlockDetected").asBoolean()).isTrue();
        assertThat(out.get("deadlockCycles").size()).isEqualTo(1);
        assertThat(out.get("matchedCount").asInt()).isEqualTo(2);
        assertThat(out.get("count").asInt()).isEqualTo(2);
        JsonNode first = out.get("threads").get(0);
        assertThat(first.get("stackTrace").size()).isEqualTo(2);
        assertThat(first.get("stackTraceTruncated").asBoolean()).isTrue();
    }

    @Test
    void zeroMaxStackFramesReturnsEmptyStackArraysWithTruncationFlag() {
        when(actuatorClient.getJson("/threaddump")).thenReturn(buildThreadDump());

        ObjectNode out = service.inspect("order-worker-1", null, 0);

        JsonNode thread = out.get("threads").get(0);
        assertThat(thread.get("stackTrace").size()).isZero();
        assertThat(thread.get("stackTraceTruncated").asBoolean()).isTrue();
    }

    @Test
    void rejectsInvalidArgumentsBeforeCallingActuator() {
        SpringLensException tooLongFilter = catchThrowableOfType(
                () -> service.inspect("x".repeat(ToolArguments.MAX_FILTER_LENGTH + 1), null, null),
                SpringLensException.class);
        assertThat(tooLongFilter.getCode()).isEqualTo("FILTER_TOO_LONG");

        for (Integer invalid : new Integer[] { -1, ThreadDumpService.MAX_STACK_FRAMES + 1 }) {
            SpringLensException ex = catchThrowableOfType(
                    () -> service.inspect(null, null, invalid), SpringLensException.class);
            assertThat(ex.getCode()).isEqualTo("INVALID_ARGUMENT");
        }
        verifyNoInteractions(actuatorClient);
    }

    @Test
    void invalidPayloadReturnsActuatorInvalidResponse() {
        when(actuatorClient.getJson("/threaddump")).thenReturn(jsonMapper.createObjectNode());

        SpringLensException ex = catchThrowableOfType(() -> service.inspect(null, null, null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("ACTUATOR_INVALID_RESPONSE");
    }

    @Test
    void masksSecretsInThreadNamesLocksAndStackFrames() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode threads = payload.putArray("threads");
        ObjectNode thread = threads.addObject();
        thread.put("threadName", "worker token=abc123");
        thread.put("threadId", 1);
        thread.put("threadState", "BLOCKED");
        thread.put("lockOwnerId", -1);
        thread.put("lockName", "lock password=supersecret");
        thread.putArray("stackTrace").add("com.example.Api.call(apiKey=xyz987)");
        when(actuatorClient.getJson("/threaddump")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null, null);

        JsonNode projected = out.get("threads").get(0);
        assertThat(projected.get("threadName").asString()).contains("***MASKED***").doesNotContain("abc123");
        assertThat(projected.get("lockName").asString()).contains("***MASKED***").doesNotContain("supersecret");
        assertThat(projected.get("stackTrace").get(0).asString()).contains("***MASKED***").doesNotContain("xyz987");
    }

    @Test
    void capsDetailedThreadsAtMaximumAndMarksTruncation() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode threads = payload.putArray("threads");
        for (int i = 0; i < ThreadDumpService.MAX_THREADS + 5; i++) {
            ObjectNode thread = threads.addObject();
            thread.put("threadName", "worker-" + i);
            thread.put("threadId", i);
            thread.put("threadState", "RUNNABLE");
            thread.put("lockOwnerId", -1);
            thread.putArray("stackTrace");
        }
        when(actuatorClient.getJson("/threaddump")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("totalThreads").asInt()).isEqualTo(ThreadDumpService.MAX_THREADS + 5);
        assertThat(out.get("count").asInt()).isEqualTo(ThreadDumpService.MAX_THREADS);
        assertThat(out.get("threads").size()).isEqualTo(ThreadDumpService.MAX_THREADS);
        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.get("deadlockDetected").asBoolean()).isFalse();
    }

    @Test
    void capsDeadlockCyclesAndMarksTruncation() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode threads = payload.putArray("threads");
        int pairCount = ThreadDumpService.MAX_CYCLES + 2;
        for (int i = 0; i < pairCount; i++) {
            int a = i * 2 + 1;
            int b = i * 2 + 2;
            ObjectNode first = threads.addObject();
            first.put("threadName", "a-" + a);
            first.put("threadId", a);
            first.put("threadState", "BLOCKED");
            first.put("lockOwnerId", b);
            first.putArray("stackTrace");
            ObjectNode second = threads.addObject();
            second.put("threadName", "b-" + b);
            second.put("threadId", b);
            second.put("threadState", "BLOCKED");
            second.put("lockOwnerId", a);
            second.putArray("stackTrace");
        }
        when(actuatorClient.getJson("/threaddump")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("deadlockCycles").size()).isEqualTo(ThreadDumpService.MAX_CYCLES);
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void skipsNonObjectThreadEntriesAndTreatsUnknownStateAsOther() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode threads = payload.putArray("threads");
        threads.add("not-a-thread");
        ObjectNode thread = threads.addObject();
        thread.put("threadName", "mystery");
        thread.put("threadId", 3);
        thread.put("threadState", "SOMETHING_NEW");
        thread.put("lockOwnerId", -1);
        when(actuatorClient.getJson("/threaddump")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("totalThreads").asInt()).isEqualTo(1);
        assertThat(out.get("counts").get("other").asInt()).isEqualTo(1);
        assertThat(out.get("threads").get(0).get("state").asString()).isEqualTo("SOMETHING_NEW");
    }

    @Test
    void handlesThreadWithoutStackTraceAndWithStringFrames() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode threads = payload.putArray("threads");
        ObjectNode thread = threads.addObject();
        thread.put("threadName", "simple");
        thread.put("threadId", 5);
        thread.put("threadState", "RUNNABLE");
        thread.put("lockOwnerId", -1);
        thread.putArray("stackTrace").add("java.lang.Thread.sleep(Native Method)").add(123);
        when(actuatorClient.getJson("/threaddump")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null, 5);

        assertThat(out.get("threads").get(0).get("stackTrace").size()).isEqualTo(1);
        assertThat(out.get("threads").get(0).get("stackTrace").get(0).asString())
                .isEqualTo("java.lang.Thread.sleep(Native Method)");
    }
}
