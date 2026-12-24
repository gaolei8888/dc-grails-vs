package org.groovydap;

import static org.groovydap.Check.eq;
import static org.groovydap.Check.skip;
import static org.groovydap.Check.test;
import static org.groovydap.Check.that;
import static org.groovydap.EndToEndChecks.body;
import static org.groovydap.EndToEndChecks.intOf;
import static org.groovydap.EndToEndChecks.map;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Where a step stops on a line that makes more than one call, on a real JVM.
 *
 * <p>One source, valid as Java and as Groovy, run as both: javac always, and each
 * Groovy major version found (see GroovyEndToEndChecks). The class is in a package
 * because Step Into's method entry requests are filtered by the directories under
 * the source root; without one it falls back to JDI stepping, a different path.
 */
final class StepChecks {

    private static final String[] TARGET = {
        "package demo;",                                                        // 1
        "public class Calls {",                                                 // 2
        "    static final Calls X = new Calls();",                              // 3
        "",                                                                     // 4
        "    public static void main(String[] args) throws Exception {",        // 5
        "        System.out.println(\"calls ready\"); System.in.read();",       // 6
        "        int r = outer(inner(1));",                                     // 7
        "        r = outer(mid(inner(r)));",                                    // 8
        "        r = X.foo(r).bar();",                                          // 9
        "        r = inner(inner(r));",                                         // 10
        "        r = outer(java.util.stream.IntStream.range(1, 4).reduce(0, (s, i) -> {", // 11
        "            return s + inner(i); }));",                                // 12
        "",                                                                     // 13
        "        System.out.println(\"calls done \" + r);",                     // 14
        "    }",                                                                // 15
        "    static int inner(int n) {",                                        // 16
        "        int a = n * 2;",                                               // 17
        "        return a + 1;",                                                // 18
        "    }",                                                                // 19
        "    static int mid(int n) {",                                          // 20
        "        return n + 10;",                                               // 21
        "    }",                                                                // 22
        "    static int outer(int n) {",                                        // 23
        "        return n + 100;",                                              // 24
        "    }",                                                                // 25
        "    Calls foo(int n) {",                                               // 26
        "        return this;",                                                 // 27
        "    }",                                                                // 28
        "    int bar() {",                                                      // 29
        "        return 5;",                                                    // 30
        "    }",                                                                // 31
        "}",
    };
    private static final String DONE = "calls done 115";

    private StepChecks() {
    }

    static void run() {
        String javac = Path.of(System.getProperty("java.home"), "bin", "javac").toString();
        run("java", "Calls.java", "", javac, "-g");
        Map<Integer, Path> jars = GroovyEndToEndChecks.groovyJars();
        if (jars.isEmpty()) {
            skip("groovy stepping", "no Groovy jar in GROOVY_JARS or the Gradle cache");
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        for (Path jar : jars.values()) {
            run(jar.getFileName().toString().replace(".jar", ""), "Calls.groovy",
                    File.pathSeparator + jar, java, "-cp", jar.toString(),
                    "org.codehaus.groovy.tools.FileSystemCompiler");
        }
    }

    private static void run(String v, String file, String libraries, String... compiler) {
        Path[] dir = new Path[1];
        test(v + ": compile the stepping target", () ->
                dir[0] = GroovyEndToEndChecks.compile("demo/" + file, TARGET, compiler));
        if (dir[0] == null) {
            return;
        }
        try {
            checks(v, new Steps(dir[0], file, dir[0] + libraries));
        } finally {
            GroovyEndToEndChecks.delete(dir[0]);
        }
    }

    private static void checks(String v, Steps on) {
        // Step Into: every remaining call on the line, then the next line.
        test(v + ": stepIn on outer(inner(x)) enters inner, then outer, then the next line", () ->
                eq(List.of(17, 18, 24, 8), on.line(7, repeat("stepIn", 4)), "lines"));
        test(v + ": stepIn on outer(mid(inner(x))) enters all three", () ->
                eq(List.of(17, 18, 21, 24, 9), on.line(8, repeat("stepIn", 5)), "lines"));
        test(v + ": stepIn on x.foo().bar() enters both", () ->
                eq(List.of(27, 30, 10), on.line(9, repeat("stepIn", 3)), "lines"));
        test(v + ": stepIn on inner(inner(x)) enters the same method twice", () ->
                eq(List.of(17, 18, 17, 18, 11), on.line(10, repeat("stepIn", 5)), "lines"));
        // Accepted behaviour: the loop call has not returned, so the next pass is not a new call.
        test(v + ": stepIn enters a loop's closure for the first iteration only, then the call around the loop", () ->
                eq(List.of(12, 17, 18, 24, 14), on.line(11, repeat("stepIn", 5)), "lines"));
        test(v + ": stepIn after stepOut of inner still enters outer", () ->
                eq(List.of(17, 7, 24, 8), on.line(7, "stepIn", "stepOut", "stepIn", "stepIn"), "lines"));

        // Step Over and Step Out never enter a call.
        test(v + ": next on outer(inner(x)) enters nothing", () ->
                eq(List.of(8, 9, 10, 11, 14), on.line(7, repeat("next", 5)), "lines"));
        test(v + ": next out of inner does not enter outer", () ->
                eq(List.of(17, 18, 8), on.line(7, "stepIn", "next", "next"), "lines"));
        test(v + ": next after two stepIns does not enter outer", () ->
                eq(List.of(17, 18, 8), on.line(7, "stepIn", "stepIn", "next"), "lines"));
        test(v + ": stepOut of inner stops on the calling line, and next leaves it", () ->
                eq(List.of(17, 7, 8), on.line(7, "stepIn", "stepOut", "next"), "lines"));
        // The breakpoint interrupts a stepIn that is waiting for the loop to return.
        test(v + ": stepOut after an interrupted stepIn does not enter outer", () ->
                eq(List.of(12, 17, 18, 12, 12, 11, 14), on.lines(new int[] {11, 12, 14}, "stepIn", "stepIn",
                        "stepIn", "stepIn", "stepOut", "stepOut", "stepOut"), "lines"));
        test(v + ": a breakpoint in outer still stops a next out of inner", () ->
                eq(List.of(17, 18, 24), on.lines(new int[] {7, 24}, "stepIn", "next", "next"), "lines"));
    }

    private static String[] repeat(String command, int times) {
        return Collections.nCopies(times, command).toArray(new String[0]);
    }

    /** Runs the target from a breakpoint through a list of commands. */
    private static final class Steps {
        private final Path dir;
        private final String file;
        private final String classpath;

        Steps(Path dir, String file, String classpath) {
            this.dir = dir;
            this.file = file;
            this.classpath = classpath;
        }

        List<Integer> line(int breakpoint, String... commands) throws Exception {
            return lines(new int[] {breakpoint}, commands);
        }

        /** The line stopped on after each command, from a stop on the first breakpoint. */
        List<Integer> lines(int[] breakpoints, String... commands) throws Exception {
            try (EndToEndChecks.Target target = new EndToEndChecks.Target(classpath, "demo.Calls")) {
                EndToEndChecks.Session s = new EndToEndChecks.Session();
                try {
                    s.attachOnly(target, dir);
                    s.breakpointsIn(dir, "demo/" + file, breakpoints);
                    body(s.channel.request("configurationDone", null));
                    target.release();
                    int threadId = intOf(s.awaitStop("breakpoint").get("threadId"));
                    eq(breakpoints[0], intOf(s.topFrame(threadId).get("line")), "first stop");
                    List<Integer> seen = new ArrayList<>();
                    for (String command : commands) {
                        int mark = s.channel.mark();
                        body(s.channel.request(command, map("threadId", threadId)));
                        s.channel.awaitEvent("stopped", 20_000);
                        List<String> order = s.channel.since(mark);
                        order.removeIf(m -> m.equals("event:output") || m.equals("event:breakpoint")); // late binding
                        eq(Arrays.asList("response:" + command, "event:continued", "event:stopped"),
                                order, "one continued, before the stop");
                        seen.add(intOf(s.topFrame(threadId).get("line")));
                    }
                    s.breakpointsIn(dir, "demo/" + file);
                    body(s.channel.request("continue", map("threadId", threadId)));
                    s.channel.awaitEvent("terminated", 20_000);
                    body(s.channel.request("disconnect", null));
                    s.joinCleanly();
                    that(target.output.contains(DONE), "target output: " + target.output);
                    return seen;
                } finally {
                    s.channel.closeClient();
                }
            }
        }
    }
}
