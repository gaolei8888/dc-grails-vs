package org.groovydap;

/**
 * Entry point of the dependency-free test run: {@code ./gradlew verifyProtocol}.
 * Exits non-zero if any check failed, which is what fails the build.
 */
public final class VerifyProtocol {

    private VerifyProtocol() {
    }

    public static void main(String[] args) {
        System.out.println("unit checks");
        UnitChecks.run();
        EvaluateChecks.run();
        WriteChecks.run();
        System.out.println("end-to-end checks (loopback channel, no Grails)");
        EndToEndChecks.run();
        System.out.println("end-to-end checks against a Groovy target (code run in the target)");
        GroovyEndToEndChecks.run();
        System.out.println("stepping on lines with several calls (Java and Groovy targets)");
        StepChecks.run();
        McpChecks.run();

        int failed = Check.failures().size();
        System.out.println();
        System.out.println("verifyProtocol: " + Check.passed() + " passed, " + failed + " failed"
                + (Check.skipped() > 0 ? ", " + Check.skipped() + " skipped" : ""));
        for (String f : Check.failures()) {
            System.out.println("  FAILED " + f);
        }
        System.exit(failed == 0 ? 0 : 1);
    }
}
