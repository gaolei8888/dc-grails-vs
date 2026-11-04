package org.groovydap;

import static org.groovydap.Check.eq;
import static org.groovydap.Check.test;
import static org.groovydap.Check.that;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Drives a real DebugSession against a real JVM over a loopback channel. The target
 * is a few lines of plain Java compiled at test time; no Grails, and an ephemeral
 * JDWP port so nothing can collide with a bootRun on 5005.
 */
final class EndToEndChecks {

    private static final String[] TARGET = {
        "import java.util.*;",                                          // 1
        "public class Target {",                                        // 2
        "    public static void main(String[] args) throws Exception {" // 3
            + " System.out.println(\"target ready\"); System.in.read();",
        "        int x = 40;",                                          // 4
        "        String s = \"hi\\nthere\";",                           // 5
        "        int[] big = new int[500];",                            // 6
        "        Map<Integer, Integer> m = new HashMap<>();",           // 7
        "        for (int i = 0; i < 300; i++) { m.put(i, i); }",       // 8
        "        int[] arr = {10, 20, 30};",                            // 9
        "        Map<String, String> names = new HashMap<>();"          // 10
            + " names.put(\"k\", \"v\");",
        "        List<String> list = new ArrayList<>(List.of(\"a\", \"b\"));", // 11
        "        Item item = new Item(\"box\", new Item(\"inner\", null));", // 12
        "        boolean flag = false; double ratio = 1.5; char ch = 'a';" // 13
            + " byte tiny = 1; Integer boxed = 5;",
        "        String label = \"old\"; String gone = \"here\"; int[] nums = {1, 2, 3};" // 14
            + " Holder hold = new Holder();",
        "        int y = x + 2;",                                       // 15 BREAKPOINT
        "        y = y + 1;",                                           // 16 after next
        "        System.out.println(\"target done \" + y);",            // 17
        "        System.out.println(\"after x=\" + x + \" flag=\" + flag + \" ratio=\" + ratio" // 18
            + " + \" ch=\" + ch + \" tiny=\" + tiny + \" boxed=\" + boxed + \" label=\" + label"
            + " + \" gone=\" + gone + \" nums=\" + nums[0] + \",\" + nums[1] + \",\" + nums[2]"
            + " + \" count=\" + hold.count + \" fixed=\" + hold.fixed);",
        "    }",
        "    static class Holder { int count = 3; final int fixed; Holder() { fixed = 9; } }",
        "    static class Item {"
            + " String name; Item next;"
            + " Item(String name, Item next) { this.name = name; this.next = next; } }",
        "}",
    };
    private static final int BREAKPOINT_LINE = 15;

    /**
     * A second target for what Target cannot show: a call to step out of, a caught
     * exception, and a class that is not loaded when the breakpoints are set.
     */
    private static final String[] FLOW = {
        "public class Flow {",                                                  // 1
        "    public static void main(String[] args) throws Exception {",        // 2
        "        System.out.println(\"flow ready\"); System.in.read();",       // 3
        "        int r = inner(5);",                                            // 4
        "        try { thrower(); } catch (IllegalStateException e) { r += 1; }", // 5
        "        Late.touch();",                                                // 6
        "        System.out.println(\"flow done \" + r);",                     // 7
        "    }",                                                                // 8
        "    static int inner(int n) {",                                        // 9
        "        int a = n * 2;",                                               // 10
        "        return a + 1;",                                                // 11
        "    }",                                                                // 12
        "    static void thrower() {",                                          // 13
        "        throw new IllegalStateException(\"boom\");",                   // 14
        "    }",                                                                // 15
        "}",
    };
    private static final String[] LATE = {
        "public class Late {",                                                  // 1
        "    static void touch() {",                                            // 2
        "        int z = 1;",                                                   // 3
        "        z++;",                                                         // 4
        "    }",
        "}",
    };

    /**
     * The values a pricing bug is made of: BigDecimal amounts, an enum, and a map
     * whose keys are a mix of strings, enums, numbers and an object -- the shape of
     * a String-keyed table looked up with an enum (an agent's first real session
     * could not see either the amounts or the key types).
     */
    private static final String[] PRICES = {
        "import java.math.*; import java.util.*;",                              // 1
        "public class Prices {",                                                // 2
        "    enum Tier { STANDARD, GOLD }",                                     // 3
        "    static class Account { String name = \"ann\"; }",                  // 4
        "    public static void main(String[] args) throws Exception {",        // 5
        "        System.out.println(\"prices ready\"); System.in.read();",      // 6
        "        Map<Object, Object> discounts = new HashMap<>();",             // 7
        "        discounts.put(\"GOLD\", new BigDecimal(\"0.20\"));",           // 8
        "        discounts.put(Tier.STANDARD, new BigDecimal(\"0.05\"));",      // 9
        "        discounts.put(7, \"seven\");",                                 // 10
        "        Account acct = new Account(); discounts.put(acct, \"acct\");", // 11
        "        Tier tier = Tier.GOLD; Tier std = Tier.STANDARD;",             // 12
        "        BigDecimal amount = new BigDecimal(\"100\");",                 // 13
        "        BigDecimal huge = new BigDecimal(\"123456789012345678901234567890.5\");", // 14
        "        BigInteger big = new BigInteger(\"-98765432109876543210\");",  // 15
        "        BigDecimal rate = (BigDecimal) discounts.getOrDefault(tier, BigDecimal.ZERO);", // 16
        "        System.out.println(\"price \" + amount.subtract(amount.multiply(rate)));", // 17 BREAKPOINT
        "    }",
        "}",
    };
    private static final int PRICES_LINE = 17;

    private static final Pattern LISTENING =
            Pattern.compile("Listening for transport dt_socket at address: (?:[^:\\s]+:)?(\\d+)");

    private EndToEndChecks() {
    }

    /** A spawned target JVM waiting for a debugger, and what it printed. */
    static final class Target implements AutoCloseable {
        final Process process;
        final int port;
        final List<String> output = Collections.synchronizedList(new ArrayList<>());

        Target(Path dir) throws Exception {
            this(dir, "Target");
        }

        Target(Path dir, String mainClass) throws Exception {
            this(dir.toString(), mainClass);
        }

        Target(String classpath, String mainClass) throws Exception {
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            process = new ProcessBuilder(java,
                    "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:0",
                    "-cp", classpath, mainClass)
                    .redirectErrorStream(true).start();
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(
                        process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        output.add(line);
                    }
                } catch (IOException ignored) {
                    // process died; nothing more to read
                }
            }, "target-output");
            reader.setDaemon(true);
            reader.start();

            long deadline = System.currentTimeMillis() + 20_000;
            int found = -1;
            while (found < 0 && System.currentTimeMillis() < deadline) {
                synchronized (output) {
                    for (String line : output) {
                        Matcher m = LISTENING.matcher(line);
                        if (m.find()) {
                            found = Integer.parseInt(m.group(1));
                        }
                    }
                }
                if (found < 0) {
                    Thread.sleep(50);
                }
            }
            if (found <= 0) {
                process.destroyForcibly();
                throw new AssertionError("target never announced a JDWP port: " + output);
            }
            port = found;
        }

        void awaitOutput(String line) throws Exception {
            long deadline = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < deadline) {
                if (output.contains(line)) {
                    return;
                }
                Thread.sleep(50);
            }
            throw new AssertionError("target never printed '" + line + "': " + output);
        }

        /** Lets the parked main() carry on. */
        void release() throws IOException {
            process.getOutputStream().write('\n');
            process.getOutputStream().flush();
        }

        @Override
        public void close() {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static Path compileTarget() throws Exception {
        Path dir = Files.createTempDirectory("groovydap-e2e");
        Path src = dir.resolve("Target.java");
        Files.write(src, String.join("\n", TARGET).getBytes(StandardCharsets.UTF_8));
        Path flow = dir.resolve("Flow.java");
        Files.write(flow, String.join("\n", FLOW).getBytes(StandardCharsets.UTF_8));
        Path late = dir.resolve("Late.java");
        Files.write(late, String.join("\n", LATE).getBytes(StandardCharsets.UTF_8));
        Path prices = dir.resolve("Prices.java");
        Files.write(prices, String.join("\n", PRICES).getBytes(StandardCharsets.UTF_8));
        String javac = Path.of(System.getProperty("java.home"), "bin", "javac").toString();
        Process p = new ProcessBuilder(javac, "-g", "-d", dir.toString(),
                src.toString(), flow.toString(), late.toString(), prices.toString())
                .redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new AssertionError("javac failed: " + out);
        }
        return dir;
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> body(Map<String, Object> response) {
        that(Boolean.TRUE.equals(response.get("success")), "request failed: " + response);
        return (Map<String, Object>) response.get("body");
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> body, String key) {
        return (List<Map<String, Object>>) body.get(key);
    }

    static Map<String, Object> named(List<Map<String, Object>> vars, String name) {
        for (Map<String, Object> v : vars) {
            if (name.equals(v.get("name"))) {
                return v;
            }
        }
        throw new AssertionError("no variable " + name + " in " + vars);
    }

    static int intOf(Object o) {
        return ((Number) o).intValue();
    }

    /** One session on its own thread, plus the client end of the loopback. */
    static final class Session {
        final LoopbackChannel channel = new LoopbackChannel();
        final DebugSession session = new DebugSession(channel);
        volatile Throwable runFailure;
        final Thread thread = new Thread(() -> {
            try {
                session.run();
            } catch (Throwable t) {
                runFailure = t;
            }
        }, "dap-session");

        Session() {
            thread.setDaemon(true);
            thread.start();
        }

        /** Handshake up to the first breakpoint hit. Returns the stopped thread id. */
        int attachAndHitBreakpoint(Target target, Path dir) throws Exception {
            return attachAndHit(target, dir, List.of(map("line", BREAKPOINT_LINE)), BREAKPOINT_LINE, true);
        }

        /**
         * The same handshake with chosen breakpoints. Returns the thread of the first stop,
         * or -1 when {@code expectStop} is false (the target is just released).
         */
        int attachAndHit(Target target, Path dir, List<Map<String, Object>> wanted, int line,
                boolean expectStop) throws Exception {
            body(channel.request("initialize", map("adapterID", "groovy")));
            // The adapter resumes the VM's start-up suspension as soon as it attaches,
            // so main() runs on its own. The target announces itself and then waits on
            // stdin, which is what makes "Target is loaded, main is parked" certain.
            body(channel.request("attach", map("hostName", "127.0.0.1", "port", target.port,
                    "sourcePaths", List.of(dir.toString()), "timeout", 15000)));
            channel.awaitEvent("initialized", 15_000);
            Map<String, Object> bps = body(channel.request("setBreakpoints", map(
                    "source", map("path", dir.resolve("Target.java").toString()),
                    "breakpoints", wanted)));
            // Not verified yet: the target is held at its start, before Target is
            // loaded, so the breakpoint binds when the class is prepared.
            Map<String, Object> bp = list(bps, "breakpoints").get(0);
            eq(line, intOf(bp.get("line")), "line");
            body(channel.request("configurationDone", null));
            // Held at its start until configurationDone; only now does main() run.
            target.awaitOutput("target ready");
            target.release();
            if (!expectStop) {
                return -1;
            }
            Map<String, Object> stopped = channel.awaitEvent("stopped", 20_000);
            @SuppressWarnings("unchecked")
            Map<String, Object> sb = (Map<String, Object>) stopped.get("body");
            eq("breakpoint", sb.get("reason"), "stop reason");
            return intOf(sb.get("threadId"));
        }

        /** initialize + attach, up to the point where breakpoints may be set. */
        void attachOnly(Target target, Path dir) throws Exception {
            attachOnly(target, dir, map());
        }

        /** The same, with extra attach arguments (evaluateTimeoutMs, evaluateWatchRunsCode, ...). */
        void attachOnly(Target target, Path dir, Map<String, Object> extra) throws Exception {
            body(channel.request("initialize", map("adapterID", "groovy")));
            Map<String, Object> attach = map("hostName", "127.0.0.1", "port", target.port,
                    "sourcePaths", List.of(dir.toString()), "timeout", 15000);
            attach.putAll(extra);
            body(channel.request("attach", attach));
            channel.awaitEvent("initialized", 15_000);
        }

        /** setBreakpoints for one file; returns the per-breakpoint results. */
        List<Map<String, Object>> breakpointsIn(Path dir, String file, int... lines) throws Exception {
            List<Map<String, Object>> wanted = new ArrayList<>();
            for (int line : lines) {
                wanted.add(map("line", line));
            }
            return list(body(channel.request("setBreakpoints", map(
                    "source", map("path", dir.resolve(file).toString()),
                    "breakpoints", wanted))), "breakpoints");
        }

        /** The next stop: its reason, and the thread it stopped. */
        Map<String, Object> awaitStop(String reason) throws Exception {
            @SuppressWarnings("unchecked")
            Map<String, Object> sb = (Map<String, Object>) channel.awaitEvent("stopped", 20_000).get("body");
            eq(reason, sb.get("reason"), "stop reason");
            return sb;
        }

        Map<String, Object> topFrame(int threadId) throws Exception {
            Map<String, Object> st = body(channel.request("stackTrace", map("threadId", threadId)));
            that(!list(st, "stackFrames").isEmpty(), "stackTrace of thread " + threadId
                    + " is empty (a stop was announced, but the thread has no frames): " + st);
            return list(st, "stackFrames").get(0);
        }

        List<Map<String, Object>> locals(Map<String, Object> frame) throws Exception {
            Map<String, Object> scopes = body(channel.request("scopes",
                    map("frameId", frame.get("id"))));
            Map<String, Object> localsScope = list(scopes, "scopes").get(0);
            eq("Locals", localsScope.get("name"), "first scope");
            return list(body(channel.request("variables",
                    map("variablesReference", localsScope.get("variablesReference")))), "variables");
        }

        List<Map<String, Object>> children(Map<String, Object> variable) throws Exception {
            return list(body(channel.request("variables",
                    map("variablesReference", variable.get("variablesReference")))), "variables");
        }

        /** The raw evaluate response for an expression in this frame. */
        Map<String, Object> evaluate(Map<String, Object> frame, String expression, String context)
                throws Exception {
            return channel.request("evaluate", map("expression", expression,
                    "frameId", frame.get("id"), "context", context));
        }

        /** The raw setVariable response. */
        Map<String, Object> setVariable(Object variablesReference, String name, String value)
                throws Exception {
            return channel.request("setVariable", map("variablesReference", variablesReference,
                    "name", name, "value", value));
        }

        /** The Locals scope handle of a frame, for setVariable. */
        Object localsRef(Map<String, Object> frame) throws Exception {
            Map<String, Object> scopes = body(channel.request("scopes", map("frameId", frame.get("id"))));
            return list(scopes, "scopes").get(0).get("variablesReference");
        }

        void joinCleanly() throws Exception {
            thread.join(20_000);
            that(!thread.isAlive(), "session thread did not end after disconnect");
            that(runFailure == null, "run() threw: " + runFailure);
        }
    }

    private static void assertAllThreadsContinued(Session s, int threadId) {
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) s.channel.lastEvent("continued").get("body");
        eq(Boolean.TRUE, b.get("allThreadsContinued"), "allThreadsContinued");
        eq(threadId, intOf(b.get("threadId")), "continued threadId");
    }

    /** Evaluate at the breakpoint: shapes, paths, and the read-only refusals. */
    private static void checkEvaluate(Session s, Map<String, Object> frame) throws Exception {
        Map<String, Object> x = body(s.evaluate(frame, "x", "watch"));
        eq("40", x.get("result"), "x");
        eq("int", x.get("type"), "x type");
        eq(0, intOf(x.get("variablesReference")), "x is a leaf");

        eq("\"hi\nthere\"", body(s.evaluate(frame, "s", "repl")).get("result"), "string local");
        eq("20", body(s.evaluate(frame, "arr[1]", "watch")).get("result"), "array element");
        eq("\"v\"", body(s.evaluate(frame, "names['k']", "watch")).get("result"), "map key");
        eq("\"v\"", body(s.evaluate(frame, "names.k", "hover")).get("result"), "map .key");
        // An int literal looks up an Integer key, as Groovy's m[7] does.
        eq("7", body(s.evaluate(frame, "m[7]", "watch")).get("result"), "int-keyed map");
        eq("\"b\"", body(s.evaluate(frame, "list[1]", "watch")).get("result"), "list element");
        eq("\"box\"", body(s.evaluate(frame, "item.name", "watch")).get("result"), "field");
        eq("\"inner\"", body(s.evaluate(frame, "item.next.name", "watch")).get("result"),
                "field path");
        eq("null", body(s.evaluate(frame, "item.next.next", "watch")).get("result"), "null field");

        Map<String, Object> item = body(s.evaluate(frame, "item", "watch"));
        eq("Target$Item", item.get("type"), "object type");
        List<Map<String, Object>> kids = s.children(item);
        eq("name", kids.get(0).get("name"), "the result expands like the pane's variable");

        // Expressions answered by reading: arithmetic, the size-like calls, logic.
        eq("42", body(s.evaluate(frame, "x + 2", "watch")).get("result"), "x + 2");
        eq("8", body(s.evaluate(frame, "s.length()", "repl")).get("result"), "s.length()");
        eq("2", body(s.evaluate(frame, "list.size()", "watch")).get("result"), "list.size()");
        eq("3", body(s.evaluate(frame, "arr.length", "watch")).get("result"), "arr.length");
        eq("true", body(s.evaluate(frame, "x > 3 && item.next != null", "watch")).get("result"), "&&");
        eq("null", body(s.evaluate(frame, "item.next.next?.name", "hover")).get("result"), "?.");
        eq("\"inner\"", body(s.evaluate(frame, "item.next.next?.name ?: item.next.name", "watch"))
                .get("result"), "Elvis");

        String[][] refused = {
            {"y + 1", "no local, field or request attribute named y"},
            {"x = 3", "assignment is not supported"},
            {"arr.length()", "method calls are not supported"},
            {"item.toString()", "method calls are not supported"},
            {"list.find { it }", "closures are not supported"},
            {"item == item.next", "cannot compare"},
        };
        for (String[] bad : refused) {
            Map<String, Object> r = s.evaluate(frame, bad[0], "watch");
            eq(Boolean.FALSE, r.get("success"), bad[0] + " must fail");
            that(String.valueOf(r.get("message")).startsWith(bad[1]), bad[0] + ": " + r.get("message"));
        }
        Map<String, Object> missing = s.evaluate(frame, "nope", "watch");
        eq(Boolean.FALSE, missing.get("success"), "undefined name fails");
        eq("no local, field or request attribute named nope", missing.get("message"), "undefined message");
        eq("this is not available in a static frame",
                s.evaluate(frame, "this", "watch").get("message"), "static main has no this");
        // y is declared on the breakpoint line itself, so it is not in scope yet.
        eq("no local, field or request attribute named y",
                s.evaluate(frame, "y", "watch").get("message"), "y is not in scope before its line runs");

        Map<String, Object> stale = s.channel.request("evaluate", map("expression", "x",
                "frameId", 999 << 16));
        eq(Boolean.FALSE, stale.get("success"), "unknown frame fails, does not throw");
    }

    static void run() {
        Path[] dirHolder = new Path[1];
        try {
            dirHolder[0] = compileTarget();
        } catch (Exception e) {
            test("compile the e2e target", () -> {
                throw e;
            });
            return;
        }
        Path dir = dirHolder[0];
        try {
            test("e2e: breakpoint, stack, variables, next, continue, disconnect, target exits 0", () -> {
                try (Target target = new Target(dir)) {
                    that(target.port != 5005, "must not use 5005");
                    Session s = new Session();
                    try {
                        int threadId = s.attachAndHitBreakpoint(target, dir);

                        Map<String, Object> frame = s.topFrame(threadId);
                        eq("Target.main", frame.get("name"), "frame name");
                        eq(BREAKPOINT_LINE, intOf(frame.get("line")), "frame line");
                        @SuppressWarnings("unchecked")
                        Map<String, Object> source = (Map<String, Object>) frame.get("source");
                        that(String.valueOf(source.get("path")).endsWith("Target.java"),
                                "source path: " + source);

                        List<Map<String, Object>> locals = s.locals(frame);
                        eq("40", named(locals, "x").get("value"), "x");
                        eq("\"hi\nthere\"", named(locals, "s").get("value"), "s keeps its newline");
                        that(locals.stream().noneMatch(v -> "<error>".equals(v.get("name"))),
                                "an <error> variable appeared: " + locals);

                        Map<String, Object> big = named(locals, "big");
                        eq("int[][500]", big.get("value"), "array summary");
                        List<Map<String, Object>> bigKids = s.children(big);
                        eq(201, bigKids.size(), "array capped at 200 + marker");
                        eq("300 more elements", bigKids.get(200).get("value"), "array remainder");

                        Map<String, Object> m = named(locals, "m");
                        that(String.valueOf(m.get("value")).endsWith("(300 entries)"),
                                "map summary: " + m.get("value"));
                        List<Map<String, Object>> mapKids = s.children(m);
                        eq(201, mapKids.size(), "map capped at 200 + marker");
                        eq("...", mapKids.get(200).get("name"), "map remainder marker");

                        checkEvaluate(s, frame);

                        body(s.channel.request("next", map("threadId", threadId)));
                        Map<String, Object> stepped = s.channel.awaitEvent("stopped", 20_000);
                        @SuppressWarnings("unchecked")
                        Map<String, Object> sb = (Map<String, Object>) stepped.get("body");
                        eq("step", sb.get("reason"), "step stop reason");
                        Map<String, Object> frame2 = s.topFrame(threadId);
                        eq(BREAKPOINT_LINE + 1, intOf(frame2.get("line")), "line after next");
                        eq("42", named(s.locals(frame2), "y").get("value"), "y after the step");
                        eq("42", body(s.evaluate(frame2, "y", "watch")).get("result"),
                                "evaluate y after the step");
                        // the same stack frame object asked again later, once more, is still fine
                        eq("42", body(s.evaluate(frame2, "y", "hover")).get("result"), "hover");

                        body(s.channel.request("continue", map("threadId", threadId)));
                        Map<String, Object> afterResume = s.evaluate(frame2, "y", "watch");
                        eq(Boolean.FALSE, afterResume.get("success"),
                                "a frame from before the resume must not evaluate: " + afterResume);
                        s.channel.awaitEvent("terminated", 20_000);

                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                        that(target.process.waitFor(20, TimeUnit.SECONDS), "target did not exit");
                        eq(0, target.process.exitValue(), "target exit code");
                        that(target.output.stream().anyMatch(l -> l.equals("target done 43")),
                                "target output: " + target.output);
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: next, stepIn and continue each send one continued{allThreadsContinued} before the next stop", () -> {
                try (Target target = new Target(dir)) {
                    Session s = new Session();
                    try {
                        int threadId = s.attachAndHitBreakpoint(target, dir);

                        int mark = s.channel.mark();
                        body(s.channel.request("next", map("threadId", threadId)));
                        s.channel.awaitEvent("stopped", 20_000);
                        eq(java.util.Arrays.asList("response:next", "event:continued", "event:stopped"),
                                s.channel.since(mark), "message order around next");
                        assertAllThreadsContinued(s, threadId);

                        // stepIn goes through the assist (breakpoint-armed) path, not JDI stepping
                        mark = s.channel.mark();
                        body(s.channel.request("stepIn", map("threadId", threadId)));
                        s.channel.awaitEvent("stopped", 20_000);
                        eq(java.util.Arrays.asList("response:stepIn", "event:continued", "event:stopped"),
                                s.channel.since(mark), "message order around stepIn");

                        mark = s.channel.mark();
                        body(s.channel.request("continue", map("threadId", threadId)));
                        s.channel.awaitEvent("terminated", 20_000);
                        java.util.List<String> seen = s.channel.since(mark);
                        eq(1, java.util.Collections.frequency(seen, "event:continued"), "continued count: " + seen);
                        that(seen.indexOf("response:continue") < seen.indexOf("event:continued")
                                && seen.indexOf("event:continued") < seen.indexOf("event:terminated"),
                                "continue order: " + seen);
                        assertAllThreadsContinued(s, threadId);

                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: setVariable changes the target's variables; refusals change nothing", () -> {
                try (Target target = new Target(dir)) {
                    Session s = new Session();
                    try {
                        Map<String, Object> init = body(s.channel.request("initialize", map()));
                        eq(Boolean.TRUE, init.get("supportsSetVariable"), "supportsSetVariable");
                        // Watch editing (setExpression) is deferred: it must stay unadvertised.
                        that(!Boolean.TRUE.equals(init.get("supportsSetExpression")),
                                "supportsSetExpression is deferred: " + init.get("supportsSetExpression"));
                        eq(Boolean.TRUE, init.get("supportsConditionalBreakpoints"), "conditional");
                        eq(Boolean.TRUE, init.get("supportsHitConditionalBreakpoints"), "hit counts");
                        eq(Boolean.TRUE, init.get("supportsLogPoints"), "logpoints");
                        int threadId = s.attachAndHitBreakpoint(target, dir);
                        Map<String, Object> frame = s.topFrame(threadId);
                        Object locals = s.localsRef(frame);
                        List<Map<String, Object>> before = s.locals(frame);
                        Object nums = named(before, "nums").get("variablesReference");
                        Object hold = named(before, "hold").get("variablesReference");

                        String[][] refused = {
                            {"x", "y + 1", "y + 1 is not a whole number"},
                            {"tiny", "300", "300 does not fit"},
                            {"x", "3.5", "3.5 is not a whole number"},
                            {"x", "null", "null is not a whole number"},
                            {"this", "null", "this cannot be reassigned"},
                            {"y", "1", "no local named y here"},
                        };
                        for (String[] r : refused) {
                            Map<String, Object> resp = s.setVariable(locals, r[0], r[1]);
                            eq(Boolean.FALSE, resp.get("success"), r[0] + " <- " + r[1] + " must fail");
                            eq(r[2], resp.get("message"), r[0] + " <- " + r[1]);
                        }
                        eq("could not set fixed: java.lang.IllegalArgumentException: "
                                + "Cannot set value of final field",
                                s.setVariable(hold, "fixed", "1").get("message"), "final field");
                        that(String.valueOf(s.setVariable(nums, "[7]", "1").get("message"))
                                .startsWith("could not set [7]"), "past the end");
                        eq("that variable belongs to an earlier stop and is gone",
                                s.setVariable(424242, "x", "1").get("message"), "unknown handle");
                        List<Map<String, Object>> unchanged = s.locals(frame);
                        eq("40", named(unchanged, "x").get("value"), "x unchanged by refusals");
                        eq("\"old\"", named(unchanged, "label").get("value"), "label unchanged");
                        eq("1", named(unchanged, "tiny").get("value"), "tiny unchanged");

                        // the writes: setVariable on the locals / an array / an object ...
                        eq("100", body(s.setVariable(locals, "x", "100")).get("value"), "x");
                        eq("true", body(s.setVariable(locals, "flag", "true")).get("value"), "flag");
                        Map<String, Object> ratio = body(s.setVariable(locals, "ratio", "2"));
                        eq("2.0", ratio.get("value"), "ratio re-read");
                        eq("double", ratio.get("type"), "ratio type");
                        eq("z", body(s.setVariable(locals, "ch", "'z'")).get("value"), "ch");
                        eq("\"new label\"", body(s.setVariable(locals, "label",
                                "\"new label\"")).get("value"), "label");
                        // A box-typed local: making the Integer is the one thing run in the target.
                        Map<String, Object> boxedSet = body(s.setVariable(locals, "boxed", "7"));
                        eq("7", boxedSet.get("value"), "boxed");
                        eq("java.lang.Integer", boxedSet.get("type"), "boxed keeps its declared type");
                        Map<String, Object> gone = body(s.setVariable(locals, "gone", "null"));
                        eq("null", gone.get("value"), "gone");
                        eq("java.lang.String", gone.get("type"), "a null keeps its declared type");
                        eq("99", body(s.setVariable(nums, "[1]", "99")).get("value"), "nums[1]");
                        eq("42", body(s.setVariable(hold, "count", "42")).get("value"), "hold.count");
                        eq("77", body(s.setVariable(nums, "[2]", "77")).get("value"), "nums[2]");
                        eq("5", body(s.setVariable(locals, "tiny", "5")).get("value"), "tiny");

                        // later reads see the new values: the pane (no cache) and evaluate
                        List<Map<String, Object>> after = s.locals(frame);
                        eq("100", named(after, "x").get("value"), "pane x");
                        eq("\"new label\"", named(after, "label").get("value"), "pane label");
                        eq("7", named(after, "boxed").get("value"), "pane boxed");
                        eq("null", named(after, "gone").get("value"), "pane gone");
                        eq("99", named(s.children(named(after, "nums")), "[1]").get("value"), "pane nums[1]");
                        eq("100", body(s.evaluate(frame, "x", "watch")).get("result"), "evaluate x");
                        eq("77", body(s.evaluate(frame, "nums[2]", "watch")).get("result"), "evaluate nums[2]");
                        eq("42", body(s.evaluate(frame, "hold.count", "hover")).get("result"), "evaluate hold.count");

                        body(s.channel.request("continue", map("threadId", threadId)));
                        // a handle from before the resume must not write
                        Map<String, Object> late = s.setVariable(locals, "x", "1");
                        eq(Boolean.FALSE, late.get("success"), "a stale handle must not write: " + late);
                        eq("that variable belongs to an earlier stop and is gone", late.get("message"),
                                "stale message");

                        s.channel.awaitEvent("terminated", 20_000);
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                        that(target.process.waitFor(20, TimeUnit.SECONDS), "target did not exit");
                        eq(0, target.process.exitValue(), "target exit code");
                        that(target.output.contains("target done 103"),
                                "y is computed from the new x: " + target.output);
                        String printed = "after x=100 flag=true ratio=2.0 ch=z tiny=5 boxed=7 "
                                + "label=new label gone=null nums=1,99,77 count=42 fixed=9";
                        that(target.output.contains(printed),
                                "the target must print the new values, got: " + target.output);
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: conditions, logpoints and hit counts decide whether a line stops (origin/dev features)", () -> {
                // A true condition stops; line 15 runs once with x == 40.
                for (String condition : new String[] {"x == 40", "x + 2 == 42 && !flag && list.size() == 2"}) {
                    try (Target target = new Target(dir)) {
                        Session s = new Session();
                        try {
                            int threadId = s.attachAndHit(target, dir,
                                    List.of(map("line", BREAKPOINT_LINE, "condition", condition)),
                                    BREAKPOINT_LINE, true);
                            eq(BREAKPOINT_LINE, intOf(s.topFrame(threadId).get("line")),
                                    "true condition stops: " + condition);
                            body(s.channel.request("disconnect", null));
                            s.joinCleanly();
                        } finally {
                            s.channel.closeClient();
                        }
                    }
                }
                // A false condition, and a hit count of 2 on a line that runs once: no stop, the target runs to the end.
                for (String[] never : new String[][] {{"condition", "x == 41"},
                        {"condition", "x > 3 && list.isEmpty()"}, {"hitCondition", "2"}}) {
                    try (Target target = new Target(dir)) {
                        Session s = new Session();
                        try {
                            s.attachAndHit(target, dir,
                                    List.of(map("line", BREAKPOINT_LINE, never[0], never[1])),
                                    BREAKPOINT_LINE, false);
                            s.channel.awaitEvent("terminated", 20_000);
                            eq(null, s.channel.lastEvent("stopped"), never[0] + " " + never[1] + " must not stop");
                            body(s.channel.request("disconnect", null));
                            s.joinCleanly();
                            that(target.process.waitFor(20, TimeUnit.SECONDS), "target did not exit");
                            eq(0, target.process.exitValue(), "target exit code");
                        } finally {
                            s.channel.closeClient();
                        }
                    }
                }
                // A condition that cannot be used is reported when it is set, with the reason.
                try (Target target = new Target(dir)) {
                    Session s = new Session();
                    try {
                        s.attachOnly(target, dir);
                        Map<String, Object> bp = list(body(s.channel.request("setBreakpoints", map(
                                "source", map("path", dir.resolve("Target.java").toString()),
                                "breakpoints", List.of(map("line", BREAKPOINT_LINE, "condition", "x = 3"))))),
                                "breakpoints").get(0);
                        that(String.valueOf(bp.get("message")).contains(
                                "condition \"x = 3\" cannot be used: assignment is not supported"),
                                "message: " + bp.get("message"));
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                    } finally {
                        s.channel.closeClient();
                    }
                }
                // A logpoint prints and does not stop: the first stop is the plain breakpoint on the next line.
                try (Target target = new Target(dir)) {
                    Session s = new Session();
                    try {
                        int threadId = s.attachAndHit(target, dir, List.of(
                                map("line", BREAKPOINT_LINE, "logMessage", "x={x} next={x + 1} s={s.length()}"),
                                map("line", BREAKPOINT_LINE + 1)), BREAKPOINT_LINE, true);
                        eq(BREAKPOINT_LINE + 1, intOf(s.topFrame(threadId).get("line")),
                                "the logpoint line did not stop");
                        List<String> printed = new ArrayList<>();
                        for (Map<String, Object> e : s.channel.events("output")) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> b = (Map<String, Object>) e.get("body");
                            printed.add(String.valueOf(b.get("output")));
                        }
                        that(printed.contains("x=40 next=41 s=8\n"), "logpoint output: " + printed);
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: stepOut leaves the called method and stops in its caller", () -> {
                try (Target target = new Target(dir, "Flow")) {
                    Session s = new Session();
                    try {
                        s.attachOnly(target, dir);
                        s.breakpointsIn(dir, "Flow.java", 10);
                        body(s.channel.request("configurationDone", null));
                        target.release();
                        int threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
                        Map<String, Object> inner;
                        try { inner = s.topFrame(threadId); } catch (AssertionError e) { throw new AssertionError("AT BREAKPOINT: " + e.getMessage()); }
                        eq("Flow.inner", inner.get("name"), "stopped in inner");
                        eq(10, intOf(inner.get("line")), "inner line");

                        int mark = s.channel.mark();
                        body(s.channel.request("stepOut", map("threadId", threadId)));
                        s.awaitStop("step");
                        eq(java.util.Arrays.asList("response:stepOut", "event:continued", "event:stopped"),
                                s.channel.since(mark), "message order around stepOut");
                        assertAllThreadsContinued(s, threadId);
                        Map<String, Object> caller;
                        try { caller = s.topFrame(threadId); } catch (AssertionError e) { throw new AssertionError("AFTER STEPOUT, msgs=" + s.channel.since(mark) + ": " + e.getMessage()); }
                        eq("Flow.main", caller.get("name"), "stepOut lands in the caller");
                        that(intOf(caller.get("line")) >= 4 && intOf(caller.get("line")) <= 5,
                                "caller line after stepOut: " + caller.get("line"));

                        body(s.channel.request("continue", map("threadId", threadId)));
                        s.channel.awaitEvent("terminated", 20_000);
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                        that(target.output.contains("flow done 12"), "target output: " + target.output);
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: a caught-exception breakpoint stops at the throw site and exceptionInfo says what", () -> {
                try (Target target = new Target(dir, "Flow")) {
                    Session s = new Session();
                    try {
                        s.attachOnly(target, dir);
                        body(s.channel.request("setExceptionBreakpoints", map("filters", List.of("caught"))));
                        body(s.channel.request("configurationDone", null));
                        target.release();
                        Map<String, Object> stop = s.awaitStop("exception");
                        int threadId = intOf(stop.get("threadId"));
                        eq("java.lang.IllegalStateException", stop.get("description"), "exception type");
                        Map<String, Object> top = s.topFrame(threadId);
                        eq("Flow.thrower", top.get("name"), "stopped at the throw site");
                        eq(14, intOf(top.get("line")), "throw line");

                        Map<String, Object> info = body(s.channel.request("exceptionInfo",
                                map("threadId", threadId)));
                        eq("java.lang.IllegalStateException", info.get("exceptionId"), "exceptionId");
                        eq("boom", info.get("description"), "message, read as a field");
                        eq("always", info.get("breakMode"), "caught by the target, so not unhandled");

                        body(s.channel.request("continue", map("threadId", threadId)));
                        s.channel.awaitEvent("terminated", 20_000);
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                        that(target.output.contains("flow done 12"), "target output: " + target.output);
                    } finally {
                        s.channel.closeClient();
                    }
                }
                // Only "uncaught" is on, and the target catches it: no stop.
                try (Target target = new Target(dir, "Flow")) {
                    Session s = new Session();
                    try {
                        s.attachOnly(target, dir);
                        body(s.channel.request("setExceptionBreakpoints", map("filters", List.of("uncaught"))));
                        body(s.channel.request("configurationDone", null));
                        target.release();
                        s.channel.awaitEvent("terminated", 20_000);
                        eq(null, s.channel.lastEvent("stopped"), "a caught exception must not stop");
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: a breakpoint in a class loaded after it was set binds on class prepare", () -> {
                try (Target target = new Target(dir, "Flow")) {
                    Session s = new Session();
                    try {
                        s.attachOnly(target, dir);
                        // Late is not loaded yet: nothing can have bound this one.
                        s.breakpointsIn(dir, "Late.java", 4);
                        body(s.channel.request("configurationDone", null));
                        target.release();
                        int threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
                        Map<String, Object> top = s.topFrame(threadId);
                        eq("Late.touch", top.get("name"), "stopped in the late class");
                        eq(4, intOf(top.get("line")), "late line");
                        eq("1", named(s.locals(top), "z").get("value"), "z, read in the late frame");

                        body(s.channel.request("continue", map("threadId", threadId)));
                        s.channel.awaitEvent("terminated", 20_000);
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                        that(target.output.contains("flow done 12"), "target output: " + target.output);
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: a suspend=y target is held until configurationDone, even for a slow client", () -> {
                // A client that takes its time between attach and setBreakpoints -- an
                // agent deciding where to stop, unlike VS Code's few milliseconds. Line 3
                // is main's first statement, before anything is printed; released at
                // attach, the target would be past it, parked in System.in.read().
                try (Target target = new Target(dir)) {
                    Session s = new Session();
                    try {
                        s.attachOnly(target, dir);
                        // Long enough for a released JVM to have started and printed.
                        Thread.sleep(1500);
                        that(!target.output.contains("target ready"),
                                "the target ran before configurationDone: " + target.output);
                        s.breakpointsIn(dir, "Target.java", 3);
                        body(s.channel.request("configurationDone", null));
                        int threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
                        Map<String, Object> top = s.topFrame(threadId);
                        eq("Target.main", top.get("name"), "stopped in main");
                        eq(3, intOf(top.get("line")), "on its first line");
                        that(!target.output.contains("target ready"), "nothing printed yet: " + target.output);

                        body(s.channel.request("continue", map("threadId", threadId)));
                        target.awaitOutput("target ready");
                        target.release();
                        s.channel.awaitEvent("terminated", 20_000);
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                        that(target.output.contains("target done 43"), "target output: " + target.output);
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: BigDecimal, BigInteger and enum values, map key types, lookups by enum and number", () -> {
                try (Target target = new Target(dir, "Prices")) {
                    Session s = new Session();
                    try {
                        s.attachOnly(target, dir);
                        s.breakpointsIn(dir, "Prices.java", PRICES_LINE);
                        body(s.channel.request("configurationDone", null));
                        target.release();
                        int threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
                        Map<String, Object> frame = s.topFrame(threadId);
                        List<Map<String, Object>> locals = s.locals(frame);

                        // 1. Values, not object ids. Read from fields; a BigDecimal is a leaf like a box.
                        eq("100", named(locals, "amount").get("value"), "small BigDecimal");
                        eq(0, intOf(named(locals, "amount").get("variablesReference")), "BigDecimal is a leaf");
                        eq("123456789012345678901234567890.5", named(locals, "huge").get("value"),
                                "BigDecimal beyond a long");
                        eq("-98765432109876543210", named(locals, "big").get("value"), "BigInteger");
                        eq("0", named(locals, "rate").get("value"), "rate");
                        eq("GOLD", named(locals, "tier").get("value"), "enum shows its name");
                        eq("Prices$Tier", named(locals, "tier").get("type"), "enum type");
                        eq("0.20", body(s.evaluate(frame, "discounts.GOLD", "watch")).get("result"),
                                "evaluate shows the decimal too");
                        eq("123456789012345678901234567891.5",
                                body(s.evaluate(frame, "huge + 1", "watch")).get("result"),
                                "arithmetic on a BigDecimal beyond a long");

                        // 2. Map entries say what type their key is.
                        List<Map<String, Object>> entries = s.children(named(locals, "discounts"));
                        Map<String, Object> gold = named(entries, "GOLD");
                        eq("java.lang.String", gold.get("keyType"), "string key type");
                        eq("0.20", gold.get("value"), "string-keyed entry");
                        Map<String, Object> standard = named(entries, "STANDARD (Prices.Tier)");
                        eq("Prices$Tier", standard.get("keyType"), "enum key type");
                        eq("java.lang.Integer", named(entries, "7 (Integer)").get("keyType"), "int key type");

                        // 3. Lookups by a key that is not a string literal.
                        eq("null", body(s.evaluate(frame, "discounts[tier]", "watch")).get("result"),
                                "enum key that is not there: null, as Groovy answers");
                        eq("0.05", body(s.evaluate(frame, "discounts[std]", "watch")).get("result"),
                                "enum key that is there");
                        eq("\"seven\"", body(s.evaluate(frame, "discounts[7]", "watch")).get("result"),
                                "Integer key from an int literal");
                        eq("0.20", body(s.evaluate(frame, "discounts['GOLD']", "watch")).get("result"),
                                "string key");
                        eq("true", body(s.evaluate(frame, "discounts[tier] == null", "watch")).get("result"),
                                "usable in a condition");
                        Map<String, Object> byObject = s.evaluate(frame, "discounts[acct]", "hover");
                        eq(Boolean.FALSE, byObject.get("success"), "object key is refused");
                        that(String.valueOf(byObject.get("message")).contains("equals()"),
                                "says why: " + byObject.get("message"));

                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: disconnect while stopped detaches, resumes the target, which exits 0", () -> {
                try (Target target = new Target(dir)) {
                    Session s = new Session();
                    try {
                        s.attachAndHitBreakpoint(target, dir);
                        body(s.channel.request("disconnect", null));
                        s.joinCleanly();
                        that(target.process.waitFor(20, TimeUnit.SECONDS),
                                "target stayed suspended after detach");
                        eq(0, target.process.exitValue(), "target exit code");
                        that(target.output.stream().anyMatch(l -> l.equals("target done 43")),
                                "target must run to completion: " + target.output);
                    } finally {
                        s.channel.closeClient();
                    }
                }
            });

            test("e2e: client hang-up (EOF) while stopped also detaches cleanly", () -> {
                try (Target target = new Target(dir)) {
                    Session s = new Session();
                    s.attachAndHitBreakpoint(target, dir);
                    s.channel.closeClient();
                    s.joinCleanly();
                    that(target.process.waitFor(20, TimeUnit.SECONDS),
                            "target stayed suspended after EOF");
                    eq(0, target.process.exitValue(), "target exit code");
                }
            });

            test("e2e: shutdown() from another thread detaches like a shutdown hook would", () -> {
                try (Target target = new Target(dir)) {
                    Session s = new Session();
                    try {
                        s.attachAndHitBreakpoint(target, dir);
                        s.session.shutdown();
                        that(target.process.waitFor(20, TimeUnit.SECONDS),
                                "target stayed suspended after shutdown()");
                        eq(0, target.process.exitValue(), "target exit code");
                        s.session.shutdown(); // idempotent
                    } finally {
                        s.channel.closeClient();
                        s.thread.join(10_000);
                    }
                }
            });
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            } catch (IOException ignored) {
                // temp dir; the OS will get it
            }
        }
    }
}
