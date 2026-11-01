package org.groovydap.mcp;

import org.groovydap.DebugSession;
import org.groovydap.dap.DapChannel;
import org.groovydap.dap.Json;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-process DAP client wired to an unmodified {@link DebugSession}: the session
 * VS Code talks to over stdio, here talked to over two queues. Everything the
 * session does for VS Code -- breakpoint binding, Groovy's doubled lines, closures,
 * the start-up hold -- is the same for an agent.
 *
 * <p>Messages go through Json.write/parse in both directions, so the session sees
 * exactly what it would see on the wire. Besides requests, this keeps what an
 * agent asks about between calls: the current stop, numbered so a stale one can be
 * refused, whether the target is running, and the adapter's last log lines.
 */
final class DapClient implements DapChannel {

    private static final Map<String, Object> EOF = new LinkedHashMap<>();
    private static final int LOG_LINES = 30;

    private final BlockingQueue<Map<String, Object>> toSession = new LinkedBlockingQueue<>();
    private final Map<Integer, CompletableFuture<Map<String, Object>>> pending = new ConcurrentHashMap<>();
    private final AtomicInteger clientSeq = new AtomicInteger(1);
    private final AtomicInteger sessionSeq = new AtomicInteger(1);

    // Guarded by this.
    private boolean initialized;
    private boolean running;
    private boolean terminated;
    private int stopCount;
    private Stop stop;
    private final Deque<String> log = new ArrayDeque<>();

    /** One stop of the target, as the session announced it. */
    static final class Stop {
        final int id;
        final int threadId;
        final String reason;
        final String description;

        Stop(int id, int threadId, String reason, String description) {
            this.id = id;
            this.threadId = threadId;
            this.reason = reason;
            this.description = description;
        }
    }

    DapClient() {
        DebugSession session = new DebugSession(this);
        Thread thread = new Thread(() -> {
            try {
                session.run();
            } catch (Exception e) {
                note("session ended: " + e);
            } finally {
                synchronized (this) {
                    terminated = true;
                    notifyAll();
                }
                for (CompletableFuture<Map<String, Object>> waiting : pending.values()) {
                    waiting.completeExceptionally(new IOException("the debug session ended"));
                }
            }
        }, "mcp-dap-session");
        thread.setDaemon(true);
        thread.start();
    }

    // ------------------------------------------------------- session side

    @Override
    public Map<String, Object> receive() throws IOException {
        try {
            Map<String, Object> next = toSession.take();
            return next == EOF ? null : next;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    @Override
    public void send(Map<String, Object> message) {
        message.put("seq", sessionSeq.getAndIncrement());
        Map<String, Object> copy = Json.parseObject(Json.write(message));
        if ("response".equals(copy.get("type"))) {
            CompletableFuture<Map<String, Object>> waiting = pending.remove(intOf(copy.get("request_seq")));
            if (waiting != null) {
                waiting.complete(copy);
            }
        } else if ("event".equals(copy.get("type"))) {
            onEvent(String.valueOf(copy.get("event")), body(copy));
        }
    }

    // -------------------------------------------------------- client side

    /** One DAP request; the whole response, success or not. */
    Map<String, Object> request(String command, Map<String, Object> arguments, long timeoutMs)
            throws IOException, TimeoutException {
        int seq = clientSeq.getAndIncrement();
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("seq", seq);
        message.put("type", "request");
        message.put("command", command);
        if (arguments != null) {
            message.put("arguments", arguments);
        }
        CompletableFuture<Map<String, Object>> reply = new CompletableFuture<>();
        pending.put(seq, reply);
        synchronized (this) {
            if (terminated && !"disconnect".equals(command)) {
                pending.remove(seq);
                throw new IOException("the debug session has ended");
            }
        }
        toSession.add(Json.parseObject(Json.write(message)));
        try {
            return reply.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException(e.getCause().getMessage(), e.getCause());
        } finally {
            pending.remove(seq);
        }
    }

    /** Hangs up, which makes the session detach: breakpoints cleared, the VM resumed. */
    void close() {
        toSession.add(EOF);
    }

    synchronized boolean awaitInitialized(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!initialized && !terminated) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                return false;
            }
            wait(left);
        }
        return initialized;
    }

    /**
     * The first stop numbered above {@code afterStopId}, waiting up to the timeout;
     * null on timeout or once the target is gone (see {@link #isTerminated()}).
     */
    synchronized Stop awaitStop(int afterStopId, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!terminated && (stop == null || stop.id <= afterStopId)) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                return null;
            }
            wait(left);
        }
        return stop != null && stop.id > afterStopId ? stop : null;
    }

    synchronized Stop currentStop() {
        return stop;
    }

    synchronized boolean isRunning() {
        return running;
    }

    synchronized boolean isTerminated() {
        return terminated;
    }

    synchronized int lastStopId() {
        return stopCount;
    }

    synchronized List<String> log() {
        return new ArrayList<>(log);
    }

    /** The release of a held start: the target runs from here on. */
    synchronized void markRunning() {
        running = true;
        notifyAll();
    }

    // -------------------------------------------------------------- events

    private synchronized void onEvent(String event, Map<String, Object> body) {
        switch (event) {
            case "initialized":
                initialized = true;
                break;
            case "stopped":
                stopCount++;
                stop = new Stop(stopCount, intOf(body.get("threadId")), String.valueOf(body.get("reason")),
                        body.get("description") == null ? null : String.valueOf(body.get("description")));
                running = false;
                break;
            case "continued":
                stop = null;
                running = true;
                break;
            case "terminated":
            case "exited":
                terminated = true;
                stop = null;
                running = false;
                break;
            case "output":
                noteLocked(String.valueOf(body.get("output")).strip());
                break;
            default:
                break;
        }
        notifyAll();
    }

    private synchronized void note(String line) {
        noteLocked(line);
    }

    private void noteLocked(String line) {
        log.addLast(line);
        while (log.size() > LOG_LINES) {
            log.removeFirst();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(Map<String, Object> message) {
        Object body = message.get("body");
        return body instanceof Map ? (Map<String, Object>) body : new LinkedHashMap<>();
    }

    static int intOf(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : -1;
    }
}
