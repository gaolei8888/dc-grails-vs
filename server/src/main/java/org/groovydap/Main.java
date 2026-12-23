package org.groovydap;

import org.groovydap.mcp.McpServer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Entry point. VSCode starts this jar per debug session and speaks DAP over its
 * stdio:
 *
 * <pre>
 * java --add-modules jdk.jdi -jar dist/groovy-dap.jar
 * </pre>
 *
 * <p>{@code jdk.jdi} is not in the default root module set, so it has to be
 * requested explicitly or {@code com.sun.jdi} will not resolve at run time.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        // stdout is the protocol channel. A stray println anywhere in this process
        // -- ours or a library's -- lands between two DAP messages and desyncs the
        // client, so give the rest of the program stderr and keep the real stdout
        // to ourselves.
        OutputStream protocol = new java.io.FileOutputStream(java.io.FileDescriptor.out);
        System.setOut(new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err),
                true));

        if (Arrays.asList(args).contains("--mcp")) {
            runMcp(args, protocol);
            return;
        }
        new DebugSession(System.in, protocol).run();
    }

    /**
     * {@code --mcp [--allow-port N]... [--allow-run-code] [--workspace DIR]}: the
     * debugger as an MCP server for coding agents (see McpServer). Port 5005 is
     * allowed when no --allow-port is given; the workspace defaults to the current
     * directory.
     */
    private static void runMcp(String[] args, OutputStream protocol) throws Exception {
        Set<Integer> ports = new LinkedHashSet<>();
        boolean runCode = false;
        Path workspace = Path.of("").toAbsolutePath();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--allow-port":
                    ports.add(Integer.parseInt(args[++i]));
                    break;
                case "--allow-run-code":
                    runCode = true;
                    break;
                case "--workspace":
                    workspace = Path.of(args[++i]).toAbsolutePath();
                    break;
                default:
                    break;
            }
        }
        if (ports.isEmpty()) {
            ports.add(5005);
        }
        McpServer server = new McpServer(ports, runCode, workspace);
        Object lock = new Object();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            server.handleLine(line, reply -> {
                byte[] bytes = (reply + "\n").getBytes(StandardCharsets.UTF_8);
                synchronized (lock) {
                    try {
                        protocol.write(bytes);
                        protocol.flush();
                    } catch (IOException e) {
                        System.err.println("[groovy-dap mcp] could not write: " + e);
                    }
                }
            });
        }
        // stdin closed: the client is gone. Detach, which leaves the app running.
        server.close();
    }
}
