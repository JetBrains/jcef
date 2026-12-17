package tests.junittests;

import org.cef.browser.CefDevToolsClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks that a method of {@link CefDevToolsClient} completes whichever of its result and its message id comes first.
 * In a browser the result comes first only when the sending thread loses the processor at the wrong moment,
 * so the test calls the two paths of the client directly, in each order. It needs no CEF.
 */
public class DevToolsClientResultOrderTest {
    private static final long TIMEOUT_MS = 10_000;

    private CefDevToolsClient client;
    private Map<Integer, CompletableFuture<String>> queuedCommands;
    private Method onResult;
    private Method takeForId;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void createClient() throws Exception {
        // The constructor needs a native browser, so the client gets only the map of its queued commands.
        Field unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
        client = (CefDevToolsClient) unsafe.allocateInstance(CefDevToolsClient.class);

        queuedCommands = Collections.synchronizedMap(new HashMap<>());
        Field queuedCommandsField = CefDevToolsClient.class.getDeclaredField("queuedCommands_");
        queuedCommandsField.setAccessible(true);
        queuedCommandsField.set(client, queuedCommands);

        onResult = CefDevToolsClient.class.getDeclaredMethod(
                "onQueuedCommandResult", Integer.class, boolean.class, String.class);
        onResult.setAccessible(true);
        takeForId = CefDevToolsClient.class.getDeclaredMethod("takeQueuedCommand", Integer.class);
        takeForId.setAccessible(true);
    }

    @Test
    void theIdFirstCompletesTheMethod() throws Exception {
        CompletableFuture<String> method = id(1);
        result(1, true, "{\"value\":1}");

        assertEquals("{\"value\":1}", method.getNow(null));
        assertTrue(queuedCommands.isEmpty());
    }

    @Test
    void theResultFirstCompletesTheMethod() throws Exception {
        result(1, true, "{\"value\":1}");
        CompletableFuture<String> method = id(1);

        assertEquals("{\"value\":1}", method.getNow(null));
        assertTrue(queuedCommands.isEmpty());
    }

    @Test
    void aFailedResultFirstFailsTheMethod() throws Exception {
        result(1, false, "{\"code\":-32601}");
        CompletableFuture<String> method = id(1);

        assertTrue(method.isCompletedExceptionally());
        assertTrue(queuedCommands.isEmpty());
    }

    /**
     * Checks that each path takes or puts the entry of an id in one atomic step.
     * The two threads meet at a barrier before each id, so the two paths of the same id run at the same time.
     */
    @Test
    void racingResultsAndIdsCompleteEveryMethod() throws Exception {
        int methods = 20_000;
        CyclicBarrier sameId = new CyclicBarrier(2);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> results = threads.submit(() -> {
                for (int i = 1; i <= methods; i++) {
                    sameId.await(TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    result(i, true, String.valueOf(i));
                }
                return null;
            });
            Future<CompletableFuture<?>[]> ids = threads.submit(() -> {
                CompletableFuture<?>[] all = new CompletableFuture<?>[methods];
                for (int i = 1; i <= methods; i++) {
                    sameId.await(TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    all[i - 1] = id(i);
                }
                return all;
            });
            results.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            CompletableFuture<?>[] all = ids.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);

            for (int i = 1; i <= methods; i++) {
                assertEquals(String.valueOf(i), all[i - 1].getNow(null), "method " + i);
            }
            assertTrue(queuedCommands.isEmpty());
        } finally {
            threads.shutdownNow();
        }
    }

    /** The path of the observer: the result of the method with the message id comes. */
    private void result(int messageId, boolean success, String result) throws Exception {
        invoke(onResult, messageId, success, result);
    }

    /** The path of {@link CefDevToolsClient#executeDevToolsMethod}: the browser returns the message id. */
    @SuppressWarnings("unchecked")
    private CompletableFuture<String> id(int messageId) throws Exception {
        return (CompletableFuture<String>) invoke(takeForId, messageId);
    }

    private Object invoke(Method method, Object... args) throws Exception {
        try {
            return method.invoke(client, args);
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }
}
