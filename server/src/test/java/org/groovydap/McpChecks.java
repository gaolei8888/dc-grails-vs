package org.groovydap;

import static org.groovydap.Check.eq;
import static org.groovydap.Check.test;
import static org.groovydap.Check.that;

import org.groovydap.dap.Json;
import org.groovydap.mcp.McpServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * The MCP entry point ({@code --mcp}): JSON-RPC framing, the tool list, and a whole
 * agent session against a real JVM serving HTTP -- attach without releasing it,
 * set a breakpoint, release, send a request, wait for the stop, look, step, go on.
 */
final class McpChecks {

    private static final String[] TARGET = {
        "import com.sun.net.httpserver.HttpServer;",                                    // 1
        "import java.net.InetSocketAddress;",                                           // 2
        "public class HttpTarget { static java.util.Map<Object, String> keys ="
            + " new java.util.HashMap<>(java.util.Map.of(\"k\", \"v\", 7, \"seven\"));",  // 3
        "    static int compute(int n) {",                                              // 4
        "        int doubled = n * 2;",                                                 // 5 BREAKPOINT
        "        return doubled + 1;",                                                  // 6
        "    }",                                                                        // 7
        "    public static void main(String[] args) throws Exception {",                // 8
        "        HttpServer server = HttpServer.create(new InetSocketAddress(\"127.0.0.1\", 0), 0);", // 9
        "        server.createContext(\"/compute\", exchange -> {",                     // 10
        "            int n = Integer.parseInt(exchange.getRequestURI().getQuery().substring(2));", // 11
        "            byte[] body = (\"result=\" + compute(n)).getBytes();",             // 12
        "            exchange.sendResponseHeaders(200, body.length);",                  // 13
        "            exchange.getResponseBody().write(body);",                          // 14
        "            exchange.close();",                                                // 15
        "        });",                                                                  // 16
        "        server.start();",                                                      // 17
        "        System.out.println(\"http port \" + server.getAddress().getPort());",  // 18
        "        Thread ticker = new Thread(HttpTarget::tick);",                        // 19
        "        ticker.setDaemon(true);",                                              // 20
        "        ticker.start();",                                                      // 21
        "    }",                                                                        // 22
        "    static int ticks;",                                                        // 23
        "    static void tick() {",                                                     // 24
        "        while (true) {",                                                       // 25
        "            try { Thread.sleep(50); } catch (InterruptedException e) { return; }", // 26
        "            ticks++;",                                                         // 27 BREAKPOINT, no request on this thread
        "        }",                                                                    // 28
        "    }",                                                                        // 29
        "}",
    };

    private McpChecks() {
    }

    /** One MCP client: lines in, lines out, matched by id. */
    private static final class Client {
        final McpServer server;
        final BlockingQueue<Map<String, Object>> out = new LinkedBlockingQueue<>();
        final AtomicInteger ids = new AtomicInteger(1);

        Client(McpServer server) {
            this.server = server;
        }

        void send(String line) {
            server.handleLine(line, reply -> out.add(Json.parseObject(reply)));
        }

        Map<String, Object> rpc(String method, Map<String, Object> params) throws Exception {
            int id = ids.getAndIncrement();
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("jsonrpc", "2.0");
            message.put("id", id);
            message.put("method", method);
            if (params != null) {
                message.put("params", params);
            }
            send(Json.write(message));
            long deadline = System.currentTimeMillis() + 70_000;
            while (System.currentTimeMillis() < deadline) {
                Map<String, Object> reply = out.poll(100, TimeUnit.MILLISECONDS);
                if (reply != null && Integer.valueOf(id).equals(intOrNull(reply.get("id")))) {
                    return reply;
                }
                if (reply != null) {
                    out.add(reply); // someone else's; keep it
                    Thread.sleep(5);
                }
            }
            throw new AssertionError("no reply to " + method);
        }

        /** tools/call; the structured result, or the error text prefixed "ERROR: ". */
        @SuppressWarnings("unchecked")
        Map<String, Object> call(String tool, Object... kv) throws Exception {
            Map<String, Object> reply = rpc("tools/call",
                    EndToEndChecks.map("name", tool, "arguments", EndToEndChecks.map(kv)));
            that(reply.get("error") == null, tool + ": protocol error " + reply);
            Map<String, Object> result = (Map<String, Object>) reply.get("result");
            if (Boolean.TRUE.equals(result.get("isError"))) {
                List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
                return EndToEndChecks.map("error", String.valueOf(content.get(0).get("text")));
            }
            return (Map<String, Object>) result.get("structuredContent");
        }
    }

    private static Integer intOrNull(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : null;
    }

    @SuppressWarnings("unchecked")
    static void run() {
        System.out.println("mcp checks");

        test("mcp: initialize echoes the protocol version and says what the server is", () -> {
            Client c = new Client(new McpServer(Set.of(5005), false, Path.of(".")));
            Map<String, Object> init = c.rpc("initialize", EndToEndChecks.map(
                    "protocolVersion", "2025-06-18", "capabilities", EndToEndChecks.map(),
                    "clientInfo", EndToEndChecks.map("name", "check", "version", "1")));
            Map<String, Object> result = (Map<String, Object>) init.get("result");
            eq("2025-06-18", result.get("protocolVersion"), "version echoed");
            that(((Map<String, Object>) result.get("capabilities")).containsKey("tools"), "tools capability");
            that(String.valueOf(result.get("instructions")).contains("bootRun --debug-jvm"),
                    "instructions say how to start the app");
            eq("2.0", init.get("jsonrpc"), "jsonrpc");
        });

        test("mcp: tools/list -- the tools, schemas, and read-only hints on the reading ones", () -> {
            Client c = new Client(new McpServer(Set.of(5005), false, Path.of(".")));
            Map<String, Object> list = (Map<String, Object>) c.rpc("tools/list", null).get("result");
            Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
            for (Map<String, Object> tool : (List<Map<String, Object>>) list.get("tools")) {
                byName.put(String.valueOf(tool.get("name")), tool);
                that(tool.get("inputSchema") instanceof Map, tool.get("name") + " has a schema");
                that(String.valueOf(tool.get("description")).length() > 20, tool.get("name") + " is described");
            }
            eq(List.of("attach", "set_breakpoints", "trigger_http", "wait_for_stop", "stack", "variables",
                    "evaluate", "continue", "step", "status", "detach"), List.copyOf(byName.keySet()), "tools");
            for (String reading : List.of("wait_for_stop", "stack", "variables", "evaluate", "status")) {
                Map<String, Object> ann = (Map<String, Object>) byName.get(reading).get("annotations");
                eq(Boolean.TRUE, ann.get("readOnlyHint"), reading + " is read-only");
            }
            String evaluate = String.valueOf(byName.get("evaluate").get("description"));
            that(evaluate.contains("map[key]") && evaluate.contains("null") && evaluate.contains("enum"),
                    "evaluate says how map[key] matches keys: " + evaluate);
            Map<String, Object> ann = (Map<String, Object>) byName.get("continue").get("annotations");
            that(!Boolean.TRUE.equals(ann.get("readOnlyHint")), "continue is not read-only");
        });

        test("mcp: protocol edges -- unknown method, notification, bad JSON, unknown tool", () -> {
            Client c = new Client(new McpServer(Set.of(5005), false, Path.of(".")));
            Map<String, Object> unknown = c.rpc("nope/nothing", null);
            eq(-32601, intOrNull(((Map<String, Object>) unknown.get("error")).get("code")), "method not found");
            c.send("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            c.send("{not json");
            Map<String, Object> bad = c.out.poll(5, TimeUnit.SECONDS);
            that(bad != null && bad.get("error") != null, "a parse error is answered: " + bad);
            eq(-32700, intOrNull(((Map<String, Object>) bad.get("error")).get("code")), "parse error code");
            that(c.out.poll(300, TimeUnit.MILLISECONDS) == null, "the notification got no reply");
            that(String.valueOf(c.call("no_such_tool").get("error")).contains("no_such_tool"), "unknown tool");
            that(c.rpc("ping", null).get("result") != null, "ping answered");
        });

        test("mcp: attach refuses a remote host and a port that is not allowed", () -> {
            Client c = new Client(new McpServer(Set.of(5005), false, Path.of(".")));
            that(String.valueOf(c.call("attach", "host", "example.com", "port", 5005).get("error"))
                    .contains("only this machine"), "remote host refused");
            that(String.valueOf(c.call("attach", "port", 6006).get("error"))
                    .contains("not an allowed port"), "port refused");
            that(String.valueOf(c.call("stack").get("error")).contains("not attached"), "nothing attached yet");
        });

        Path dir;
        try {
            dir = compile();
        } catch (Exception e) {
            test("mcp: compile the HTTP target", () -> {
                throw e;
            });
            return;
        }
        try {
            test("mcp: an agent session -- attach held, break, request, stop, look, step, continue, detach", () -> {
                try (EndToEndChecks.Target target = new EndToEndChecks.Target(dir, "HttpTarget")) {
                    Client c = new Client(new McpServer(Set.of(target.port), false, dir));
                    Map<String, Object> attached = c.call("attach", "port", target.port, "resume", false,
                            "sourcePaths", List.of(dir.toString()));
                    eq(null, attached.get("error"), "attach: " + attached);
                    eq(Boolean.FALSE, attached.get("running"), "held at its start");
                    Thread.sleep(1000);
                    that(target.output.stream().noneMatch(l -> l.startsWith("http port")),
                            "the target has not run: " + target.output);

                    Map<String, Object> bps = c.call("set_breakpoints",
                            "file", dir.resolve("HttpTarget.java").toString(), "lines", List.of(5));
                    eq(5, intOrNull(((List<Map<String, Object>>) bps.get("breakpoints")).get(0).get("line")),
                            "breakpoint line: " + bps);
                    eq(Boolean.TRUE, c.call("continue").get("running"), "released");
                    int http = httpPort(target);

                    String requestId = String.valueOf(c.call("trigger_http", "port", http,
                            "path", "/compute?n=21").get("requestId"));
                    Map<String, Object> stop = c.call("wait_for_stop", "timeoutMs", 20000);
                    eq("stopped", stop.get("status"), "stopped: " + stop);
                    eq("breakpoint", stop.get("reason"), "reason");
                    Map<String, Object> top = (Map<String, Object>) stop.get("top");
                    eq(5, intOrNull(top.get("line")), "top line");
                    eq("HttpTarget.compute", top.get("frame"), "top frame");
                    eq(Boolean.TRUE, stop.get("servingHttp"), "this thread is handling a request: " + stop);
                    eq(List.of(requestId), stop.get("pendingHttp"), "the request that is still open");
                    eq(null, stop.get("note"), "nothing to warn about: " + stop);
                    int stopId = intOrNull(stop.get("stopId"));

                    List<Map<String, Object>> frames = (List<Map<String, Object>>) c.call("stack").get("frames");
                    eq("HttpTarget.compute", frames.get(0).get("name"), "stack");
                    that(String.valueOf(frames.get(0).get("file")).endsWith("HttpTarget.java"), "file");

                    List<Map<String, Object>> vars = (List<Map<String, Object>>) c.call("variables").get("vars");
                    eq("21", EndToEndChecks.named(vars, "n").get("value"), "n");
                    List<Map<String, Object>> exchange = (List<Map<String, Object>>) c.call("variables",
                            "frameIndex", 1, "path", "exchange").get("vars");
                    that(exchange != null && !exchange.isEmpty(), "a path in a caller's frame expands: " + exchange);
                    List<Map<String, Object>> keys = (List<Map<String, Object>>) c.call("variables",
                            "path", "keys").get("vars");
                    eq("java.lang.String", EndToEndChecks.named(keys, "k").get("keyType"), "string key type");
                    eq("java.lang.Integer", EndToEndChecks.named(keys, "7 (Integer)").get("keyType"), "int key type");

                    eq("42", c.call("evaluate", "expression", "n * 2").get("result"), "evaluate");
                    that(String.valueOf(c.call("evaluate", "expression", "Integer.toString(n)").get("error"))
                            .startsWith("method calls are not supported"), "no code is run unless allowed");

                    Map<String, Object> stepped = c.call("step", "kind", "over");
                    eq("stopped", stepped.get("status"), "the step stopped: " + stepped);
                    eq(6, intOrNull(((Map<String, Object>) stepped.get("top")).get("line")), "next line");
                    that(String.valueOf(c.call("continue", "stopId", stopId).get("error")).contains("stale"),
                            "an old stopId is refused");
                    eq(Boolean.TRUE, c.call("continue", "stopId", intOrNull(stepped.get("stopId")))
                            .get("running"), "continued");

                    Map<String, Object> done = null;
                    for (int i = 0; i < 100; i++) {
                        Map<String, Object> status = c.call("status");
                        for (Map<String, Object> h : (List<Map<String, Object>>) status.get("http")) {
                            if (requestId.equals(String.valueOf(h.get("requestId"))) && h.get("status") != null) {
                                done = h;
                            }
                        }
                        if (done != null) {
                            break;
                        }
                        Thread.sleep(100);
                    }
                    that(done != null, "the request finished");
                    eq(200, intOrNull(done.get("status")), "http status");
                    eq("result=43", done.get("body"), "http body");

                    Map<String, Object> idle = c.call("wait_for_stop", "timeoutMs", 300);
                    eq("running_timeout", idle.get("status"), "nothing more to stop at");
                    eq(List.of(), idle.get("pendingHttp"), "no request open");
                    that(String.valueOf(idle.get("note")).contains("not a failure"), "says it is normal: " + idle);
                    that(String.valueOf(idle.get("note")).contains("No trigger_http request"),
                            "says nothing is on its way: " + idle);
                    that(String.valueOf(idle.get("note")).contains(http + " is listening"),
                            "says the app is up: " + idle);
                    Map<String, Object> listening = (Map<String, Object>) c.call("status").get("listening");
                    eq(Boolean.TRUE, listening.get(String.valueOf(http)), "status: the app's port listens: " + listening);

                    try (java.net.ServerSocket silent = new java.net.ServerSocket(0, 5,
                            java.net.InetAddress.getByName("127.0.0.1"))) {
                        String open = String.valueOf(c.call("trigger_http", "port", silent.getLocalPort(),
                                "path", "/never").get("requestId"));
                        Map<String, Object> waiting = c.call("continue", "waitMs", 300);
                        that(String.valueOf(waiting.get("error")).contains("not stopped"),
                                "continue on a running app is refused: " + waiting);
                        Map<String, Object> pending = c.call("wait_for_stop", "timeoutMs", 300);
                        eq(List.of(open), pending.get("pendingHttp"), "the open request");
                        that(String.valueOf(pending.get("note")).contains(open), "names it: " + pending);
                    }
                    eq(Boolean.TRUE, c.call("detach").get("detached"), "detached");
                    eq(Boolean.FALSE, c.call("status").get("attached"), "status after detach");
                }
            });

            test("mcp: a stop on a thread with no request says so, while a request is open", () -> {
                try (EndToEndChecks.Target target = new EndToEndChecks.Target(dir, "HttpTarget")) {
                    Client c = new Client(new McpServer(Set.of(target.port), false, dir));
                    eq(Boolean.FALSE, c.call("attach", "port", target.port, "resume", false,
                            "sourcePaths", List.of(dir.toString())).get("running"), "held");
                    c.call("set_breakpoints", "file", dir.resolve("HttpTarget.java").toString(),
                            "lines", List.of(27));
                    c.call("continue");
                    int http = httpPort(target);

                    Map<String, Object> first = c.call("wait_for_stop", "timeoutMs", 20000);
                    eq("stopped", first.get("status"), "stopped: " + first);
                    eq(Boolean.FALSE, first.get("servingHttp"), "no request on this thread: " + first);
                    eq(List.of(), first.get("pendingHttp"), "nothing sent yet");
                    eq(null, first.get("note"), "nothing to warn about: " + first);

                    Map<String, Object> sent = c.call("trigger_http", "port", http, "path", "/compute?n=1");
                    String requestId = String.valueOf(sent.get("requestId"));
                    that(String.valueOf(sent.get("note")).contains("continue"),
                            "sent while stopped: it says nothing answers until continue: " + sent);

                    // What misled the agent: this returns the old stop, not the request's.
                    Map<String, Object> same = c.call("wait_for_stop", "timeoutMs", 1000);
                    eq(first.get("stopId"), same.get("stopId"), "the same stop");
                    eq(Boolean.FALSE, same.get("servingHttp"), "still no request on this thread");
                    eq(List.of(requestId), same.get("pendingHttp"), "the open request");
                    that(String.valueOf(same.get("note")).contains(requestId),
                            "says this is probably not that request: " + same);
                    c.call("detach");
                }
            });

            test("mcp: attach waits for the port as long as it is told, and for an app that comes up late", () -> {
                int free;
                try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
                    free = socket.getLocalPort();
                }
                Client c = new Client(new McpServer(Set.of(free), false, dir));
                long started = System.currentTimeMillis();
                String error = String.valueOf(c.call("attach", "port", free, "waitMs", 1000).get("error"));
                long took = System.currentTimeMillis() - started;
                that(error.contains("within 1000ms") && error.contains("--debug-jvm"), error);
                that(took >= 1000 && took < 5000, "waited about a second: " + took);

                int late = free;
                String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
                Process[] app = new Process[1];
                Thread starter = new Thread(() -> {
                    try {
                        Thread.sleep(1500);
                        app[0] = new ProcessBuilder(java, "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,"
                                + "address=127.0.0.1:" + late, "-cp", dir.toString(), "HttpTarget")
                                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
                starter.start();
                try {
                    Map<String, Object> attached = c.call("attach", "port", free, "resume", false, "waitMs", 20000,
                            "sourcePaths", List.of(dir.toString()));
                    eq(Boolean.TRUE, attached.get("attached"), "attached to the late app: " + attached);
                    c.call("detach");
                } finally {
                    starter.join();
                    if (app[0] != null) {
                        app[0].destroyForcibly();
                    }
                }
            });

            test("mcp: trigger_http says at once when nothing listens, and sends nothing", () -> {
                int free;
                try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
                    free = socket.getLocalPort();
                }
                Client c = new Client(new McpServer(Set.of(5005), false, dir));
                long started = System.currentTimeMillis();
                String error = String.valueOf(c.call("trigger_http", "port", free, "path", "/x").get("error"));
                that(error.contains("nothing is listening") && error.contains(String.valueOf(free)), error);
                that(System.currentTimeMillis() - started < 3000, "at once");
                eq(List.of(), c.call("status").get("http"), "no request recorded");

                try (EndToEndChecks.Target target = new EndToEndChecks.Target(dir, "HttpTarget")) {
                    Client held = new Client(new McpServer(Set.of(target.port), false, dir));
                    held.call("attach", "port", target.port, "resume", false, "sourcePaths", List.of(dir.toString()));
                    String heldError = String.valueOf(held.call("trigger_http", "port", free, "path", "/x").get("error"));
                    that(heldError.contains("held") && heldError.contains("continue"),
                            "a held app is why nothing listens: " + heldError);
                    held.call("detach");
                }
            });
        } finally {
            delete(dir);
        }
    }

    private static int httpPort(EndToEndChecks.Target target) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            synchronized (target.output) {
                for (String line : target.output) {
                    if (line.startsWith("http port ")) {
                        return Integer.parseInt(line.substring("http port ".length()).trim());
                    }
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the target never started its HTTP server: " + target.output);
    }

    private static Path compile() throws Exception {
        Path dir = Files.createTempDirectory("groovydap-mcp");
        Path src = dir.resolve("HttpTarget.java");
        Files.write(src, String.join("\n", TARGET).getBytes(StandardCharsets.UTF_8));
        String javac = Path.of(System.getProperty("java.home"), "bin", "javac").toString();
        Process p = new ProcessBuilder(javac, "-g", "-d", dir.toString(), src.toString())
                .redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new AssertionError("javac failed: " + out);
        }
        return dir;
    }

    private static void delete(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // temp dir
        }
    }
}
