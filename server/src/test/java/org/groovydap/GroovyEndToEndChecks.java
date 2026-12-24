package org.groovydap;

import static org.groovydap.Check.eq;
import static org.groovydap.Check.skip;
import static org.groovydap.Check.test;
import static org.groovydap.Check.that;
import static org.groovydap.EndToEndChecks.body;
import static org.groovydap.EndToEndChecks.intOf;
import static org.groovydap.EndToEndChecks.list;
import static org.groovydap.EndToEndChecks.map;
import static org.groovydap.EndToEndChecks.named;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Evaluation that runs code in the target (phase two of the expression design),
 * against a real Groovy program compiled at test time.
 *
 * <p>No dependency is declared for this: the Groovy jar is taken from the Gradle
 * cache, where any Grails build on this machine has left one (Groovy 4 for Grails
 * 7, Groovy 5 for Grails 8), or from {@code GROOVY_JARS}. Each major version found
 * is run. With none, the checks say they were skipped -- they are not passes.
 */
final class GroovyEndToEndChecks {

    private static final String[] TARGET = {
        "class GTarget {",                                                          // 1
        "    static final Object LOCK = new Object()",                              // 2
        "    int count = 3",                                                        // 3
        "    List<String> names = ['a', 'b']",                                      // 4
        "    static void main(String[] args) {",                                    // 5
        "        println 'groovy ready'; System.in.read()",                         // 6
        "        def t = new GTarget(); t.run(4); t.contend(); println \"helper ${t.helper(1)}\"", // 7
        "    }",                                                                    // 8
        "    int helper(int n) { n * 10 }",                                         // 9
        "    static String locked() { synchronized (LOCK) { 'got the lock' } }",    // 10
        "    void run(int n) {",                                                    // 11
        "        int total = 0",                                                    // 12
        "        (1..n).each { i ->",                                               // 13
        "            total += i",                                                   // 14 CLOSURE
        "        }",                                                                // 15
        "        String label = 'done ' + total",                                   // 16
        "        println \"groovy $label\"",                                        // 17 AFTER
        "    }",                                                                    // 18
        "    void contend() {",                                                     // 19
        "        def held = new java.util.concurrent.CountDownLatch(1)",            // 20 WARM
        "        Thread.start('holder') { synchronized (LOCK) { held.countDown(); 50.times { Thread.sleep(10) } } }", // 21
        "        held.await()",                                                     // 22
        "        println 'contended'",                                              // 23 CONTENDED
        "    }",                                                                    // 24
        "}",
    };
    private static final int HELPER_LINE = 9;
    private static final int CLOSURE_LINE = 14;
    private static final int AFTER_LINE = 17;
    // A second thread holding LOCK exists only from line 21 on. Every check but the
    // lock one stops before it starts: an evaluation can also be held up by a
    // stopped thread that is part-way through loading a class, which no lock owner
    // explains, and that is not what those checks are about.
    private static final int WARM_LINE = 20;
    private static final int CONTENDED_LINE = 23;

    private GroovyEndToEndChecks() {
    }

    static void run() {
        Map<Integer, Path> jars = groovyJars();
        if (jars.isEmpty()) {
            skip("groovy e2e", "no Groovy jar in GROOVY_JARS or the Gradle cache");
            return;
        }
        for (Map.Entry<Integer, Path> jar : jars.entrySet()) {
            String version = jar.getValue().getFileName().toString().replace(".jar", "");
            Path dir;
            try {
                String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
                dir = compile("GTarget.groovy", TARGET, java, "-cp", jar.getValue().toString(),
                        "org.codehaus.groovy.tools.FileSystemCompiler");
            } catch (Exception e) {
                test(version + ": compile the Groovy target", () -> {
                    throw e;
                });
                continue;
            }
            String classpath = dir + File.pathSeparator + jar.getValue();
            try {
                checks(version, dir, classpath);
            } finally {
                delete(dir);
            }
        }
    }

    private static void checks(String v, Path dir, String classpath) {
        test(v + ": repl and watch run code in the target; hover never does", () -> {
            try (EndToEndChecks.Target target = new EndToEndChecks.Target(classpath, "GTarget")) {
                EndToEndChecks.Session s = new EndToEndChecks.Session();
                try {
                    int threadId = stopAt(s, target, dir, map(), AFTER_LINE);
                    Map<String, Object> frame = s.topFrame(threadId);

                    eq("\"DONE 10\"", result(s, frame, "label.toUpperCase()", "repl"), "a call");
                    eq("\"DONE 10\"", result(s, frame, "label.toUpperCase()", "watch"), "watch runs code too");
                    eq("\"t=10\"", result(s, frame, "\"t=${total}\"", "repl"),
                            "a GString is shown as its text");
                    eq("20", result(s, frame, "helper(2)", "repl"), "a method of this, by bare name");
                    eq("30", result(s, frame, "this.helper(3)", "repl"), "this means the stopped object");
                    eq("5", result(s, frame, "count + names.size()", "repl"), "fields of this");

                    Map<String, Object> doubled = body(s.evaluate(frame, "(1..4).collect { it * 2 }", "repl"));
                    that(String.valueOf(doubled.get("type")).endsWith("ArrayList"), "type: " + doubled);
                    // The pane shows an ArrayList by its fields, here as anywhere else.
                    List<Map<String, Object>> kids = s.children(doubled);
                    eq("4", named(kids, "size").get("value"), "the result expands: " + kids);

                    String divide = message(s, frame, "1/0", "repl");
                    that(divide.contains("ArithmeticException") || divide.contains("Division by zero"),
                            "an exception in the expression: " + divide);
                    that(message(s, frame, "missing + 1", "repl").contains("missing"),
                            "an unknown name: " + message(s, frame, "missing + 1", "repl"));
                    that(message(s, frame, "label.toUpperCase()", "hover")
                            .startsWith("method calls are not supported"), "hover never runs code");
                    that(message(s, frame, "label = 'x'", "repl").startsWith("assignment is not supported"),
                            "assignment is refused, not run");

                    // The stop survives: a fresh frame, the same line, the same locals.
                    Map<String, Object> after = s.topFrame(threadId);
                    eq(AFTER_LINE, intOf(after.get("line")), "still on the line");
                    eq("\"done 10\"", named(s.locals(after), "label").get("value"), "locals still read");
                    eq(1, s.channel.events("stopped").size(), "no stop was announced while evaluating");

                    body(s.channel.request("continue", map("threadId", threadId)));
                    s.channel.awaitEvent("terminated", 20_000);
                    body(s.channel.request("disconnect", null));
                    s.joinCleanly();
                    that(target.output.contains("groovy done 10") && target.output.contains("helper 10"),
                            "target output: " + target.output);
                } finally {
                    s.channel.closeClient();
                }
            }
        });

        test(v + ": in a closure frame, captured locals are values, and this is the enclosing object", () -> {
            try (EndToEndChecks.Target target = new EndToEndChecks.Target(classpath, "GTarget")) {
                EndToEndChecks.Session s = new EndToEndChecks.Session();
                try {
                    int threadId = stopAt(s, target, dir, map(), CLOSURE_LINE);
                    Map<String, Object> frame = s.topFrame(threadId);
                    eq("1", result(s, frame, "[total, i].sum()", "repl"), "total is 0, i is 1");
                    eq("\"Integer\"", result(s, frame, "total.getClass().simpleName", "repl"),
                            "not a groovy.lang.Reference");
                    eq("20", result(s, frame, "helper(2)", "repl"), "bare method name reaches GTarget");
                    eq("3", result(s, frame, "this.count", "repl"), "this is GTarget, not the closure");
                    body(s.channel.request("disconnect", null));
                    s.joinCleanly();
                } finally {
                    s.channel.closeClient();
                }
            }
        });

        test(v + ": breakpoints do not fire inside an evaluation, and still fire afterwards", () -> {
            try (EndToEndChecks.Target target = new EndToEndChecks.Target(classpath, "GTarget")) {
                EndToEndChecks.Session s = new EndToEndChecks.Session();
                try {
                    s.attachOnly(target, dir, map());
                    s.breakpointsIn(dir, "GTarget.groovy", HELPER_LINE, AFTER_LINE);
                    body(s.channel.request("configurationDone", null));
                    target.release();
                    int threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
                    Map<String, Object> frame = s.topFrame(threadId);
                    eq(AFTER_LINE, intOf(frame.get("line")), "stopped after");
                    eq("20", result(s, frame, "helper(2)", "repl"), "helper ran through its breakpoint");
                    eq(1, s.channel.events("stopped").size(),
                            "the helper breakpoint did not stop the evaluation");

                    body(s.channel.request("continue", map("threadId", threadId)));
                    Map<String, Object> hit = s.awaitStop("breakpoint");
                    eq(HELPER_LINE, intOf(s.topFrame(intOf(hit.get("threadId"))).get("line")),
                            "the helper breakpoint is back on");
                    body(s.channel.request("disconnect", null));
                    s.joinCleanly();
                } finally {
                    s.channel.closeClient();
                }
            }
        });

        test(v + ": an evaluation blocked on a lock is freed by resuming the lock's owner", () -> {
            try (EndToEndChecks.Target target = new EndToEndChecks.Target(classpath, "GTarget")) {
                EndToEndChecks.Session s = new EndToEndChecks.Session();
                try {
                    s.attachOnly(target, dir, map("evaluateTimeoutMs", 1000));
                    s.breakpointsIn(dir, "GTarget.groovy", WARM_LINE, CONTENDED_LINE);
                    body(s.channel.request("configurationDone", null));
                    target.release();
                    int threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
                    // Warm up: the first evaluation loads Groovy's compiler, before the
                    // holder thread exists to be stopped part-way through anything.
                    eq("10", result(s, s.topFrame(threadId), "helper(1)", "repl"), "warm-up");
                    body(s.channel.request("continue", map("threadId", threadId)));
                    threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
                    Map<String, Object> frame = s.topFrame(threadId);
                    eq(CONTENDED_LINE, intOf(frame.get("line")), "stopped with the lock held elsewhere");
                    long started = System.nanoTime();
                    eq("\"got the lock\"", result(s, frame, "GTarget.locked()", "repl"), "freed");
                    long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                    that(ms >= 900, "it did wait for the timeout first: " + ms + " ms");
                    List<String> said = new ArrayList<>();
                    for (Map<String, Object> e : s.channel.events("output")) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> b = (Map<String, Object>) e.get("body");
                        said.add(String.valueOf(b.get("output")));
                    }
                    that(said.stream().anyMatch(o -> o.contains("holder") && o.contains("no longer fully paused")),
                            "the user is told which thread was resumed: " + said);
                    body(s.channel.request("disconnect", null));
                    s.joinCleanly();
                } finally {
                    s.channel.closeClient();
                }
            }
        });

        test(v + ": with evaluateWatchRunsCode off, watch only reads; repl still runs code", () -> {
            try (EndToEndChecks.Target target = new EndToEndChecks.Target(classpath, "GTarget")) {
                EndToEndChecks.Session s = new EndToEndChecks.Session();
                try {
                    int threadId = stopAt(s, target, dir, map("evaluateWatchRunsCode", false), AFTER_LINE);
                    Map<String, Object> frame = s.topFrame(threadId);
                    that(message(s, frame, "label.toUpperCase()", "watch")
                            .startsWith("method calls are not supported"), "watch reads only");
                    eq("\"done 10\"", result(s, frame, "label", "watch"), "a path still works in watch");
                    eq("\"DONE 10\"", result(s, frame, "label.toUpperCase()", "repl"), "repl runs code");
                    body(s.channel.request("disconnect", null));
                    s.joinCleanly();
                } finally {
                    s.channel.closeClient();
                }
            }
        });
    }

    private static int stopAt(EndToEndChecks.Session s, EndToEndChecks.Target target, Path dir,
                              Map<String, Object> attachExtra, int line) throws Exception {
        s.attachOnly(target, dir, attachExtra);
        s.breakpointsIn(dir, "GTarget.groovy", line);
        body(s.channel.request("configurationDone", null));
        target.release();
        int threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
        eq(line, intOf(s.topFrame(threadId).get("line")), "stopped on line " + line);
        return threadId;
    }

    private static String result(EndToEndChecks.Session s, Map<String, Object> frame, String expression,
                                 String context) throws Exception {
        Map<String, Object> response = s.evaluate(frame, expression, context);
        that(Boolean.TRUE.equals(response.get("success")), expression + " failed: " + response.get("message"));
        return String.valueOf(body(response).get("result"));
    }

    private static String message(EndToEndChecks.Session s, Map<String, Object> frame, String expression,
                                  String context) throws Exception {
        Map<String, Object> response = s.evaluate(frame, expression, context);
        eq(Boolean.FALSE, response.get("success"), expression + " must fail in " + context);
        return String.valueOf(response.get("message"));
    }

    // ------------------------------------------------------------- the target

    /** The newest jar of each Groovy major version available, keyed by major version. */
    static Map<Integer, Path> groovyJars() {
        List<Path> candidates = new ArrayList<>();
        String configured = System.getenv("GROOVY_JARS");
        if (configured != null && !configured.isBlank()) {
            for (String p : configured.split(File.pathSeparator)) {
                candidates.add(Path.of(p));
            }
        } else {
            Path cache = Path.of(System.getProperty("user.home"),
                    ".gradle", "caches", "modules-2", "files-2.1", "org.apache.groovy", "groovy");
            if (Files.isDirectory(cache)) {
                try (Stream<Path> walk = Files.walk(cache, 3)) {
                    walk.filter(p -> p.getFileName().toString().matches("groovy-\\d+\\.\\d+\\.\\d+\\.jar"))
                            .forEach(candidates::add);
                } catch (IOException ignored) {
                    // no cache to read; nothing found
                }
            }
        }
        Map<Integer, Path> newest = new TreeMap<>();
        for (Path jar : candidates) {
            int[] version = version(jar);
            if (version == null) {
                continue;
            }
            Path current = newest.get(version[0]);
            if (current == null || compare(version, version(current)) > 0) {
                newest.put(version[0], jar);
            }
        }
        return newest;
    }

    private static int[] version(Path jar) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("groovy-(\\d+)\\.(\\d+)\\.(\\d+)\\.jar")
                .matcher(jar.getFileName().toString());
        if (!m.matches()) {
            return null;
        }
        return new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
            Integer.parseInt(m.group(3))};
    }

    private static int compare(int[] a, int[] b) {
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) {
                return Integer.compare(a[i], b[i]);
            }
        }
        return 0;
    }

    /** Writes one source file into a new directory and compiles it there. */
    static Path compile(String file, String[] lines, String... compiler) throws Exception {
        Path dir = Files.createTempDirectory("groovydap-groovy-e2e");
        Path src = dir.resolve(file);
        Files.createDirectories(src.getParent());
        Files.write(src, String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        List<String> command = new ArrayList<>(List.of(compiler));
        command.addAll(List.of("-d", dir.toString(), src.toString()));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(120, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new AssertionError("compiling " + file + " failed: " + out);
        }
        return dir;
    }

    static void delete(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // temp dir; the OS will get it
        }
    }
}
