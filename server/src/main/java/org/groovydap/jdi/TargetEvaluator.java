package org.groovydap.jdi;

import com.sun.jdi.BooleanValue;
import com.sun.jdi.ByteValue;
import com.sun.jdi.CharValue;
import com.sun.jdi.ClassType;
import com.sun.jdi.DoubleValue;
import com.sun.jdi.Field;
import com.sun.jdi.FloatValue;
import com.sun.jdi.InconsistentDebugInfoException;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.InvocationException;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.LongValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ShortValue;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Evaluates a Groovy expression by running it in the target, with the target's own
 * {@code GroovyShell} -- phase two of docs/2026-10-26-expression-evaluation-design.md.
 *
 * <p>Only for what a user typed into the Debug Console or a watch, and only after
 * {@link Expression} could not answer it by reading. The shape, measured in the E0
 * spike on Grails 8:
 *
 * <ol>
 *   <li>Read everything needed from the frame first: invoking resumes the thread,
 *       and every StackFrame taken before that is dead afterwards.</li>
 *   <li>Turn every breakpoint, exception, step and watchpoint request off. Code the
 *       evaluation runs that reaches one stops there, inside the invoke, and the
 *       invoke never returns.</li>
 *   <li>A {@code Binding} with the frame's locals -- captured ones unwrapped out of
 *       their {@code groovy.lang.Reference}, or {@code total == 6} is false -- and
 *       {@code this} as {@code __dapThis}.</li>
 *   <li>The expression compiled as a closure, {@code { -> expr }}, whose delegate is
 *       the stopped object, so a bare field or method name means the same thing it
 *       does in the source. The shell gets the frame's class loader, so application
 *       classes resolve by name.</li>
 * </ol>
 *
 * <p>Everything runs with {@code INVOKE_SINGLE_THREADED}: every other thread stays
 * where it stopped. Which means an expression that needs a lock another stopped
 * thread holds waits forever. {@code interrupt()} does not free it (measured); so
 * after the timeout the thread holding that lock -- and only that one -- is resumed,
 * and the user is told the application is no longer fully paused.
 */
public final class TargetEvaluator {

    private static final String THIS_NAME = "__dapThis";

    private final VirtualMachine vm;
    private final Consumer<String> log;
    private final long timeoutMs;
    private final Consumer<Boolean> evaluating;

    /** Results handed to the client, kept from the collector until the next resume. */
    private final List<ObjectReference> pinned = new ArrayList<>();

    /**
     * @param evaluating told true before anything runs and false once it has
     *     finished -- which can be after a timeout returned an error -- so that the
     *     event loop does not announce a stop that the evaluation itself caused
     */
    public TargetEvaluator(VirtualMachine vm, Consumer<String> log, long timeoutMs,
                           Consumer<Boolean> evaluating) {
        this.vm = vm;
        this.log = log;
        this.timeoutMs = timeoutMs;
        this.evaluating = evaluating;
    }

    /** Lets the collector have the results again; call when the target resumes. */
    public synchronized void releasePinned() {
        for (ObjectReference object : pinned) {
            try {
                object.enableCollection();
            } catch (Exception ignored) {
                // collected or the VM is gone; nothing to release
            }
        }
        pinned.clear();
    }

    /**
     * Whether the target runs Groovy at all -- judged by a class every Groovy
     * program has loaded, so nothing is run to find out.
     */
    public boolean hasGroovy() {
        // An interface, so not something loaded(), which wants a class, would find.
        return !vm.classesByName("groovy.lang.GroovyObject").isEmpty();
    }

    public Value evaluate(ThreadReference thread, int frameIndex, String expression)
            throws PathEvaluator.Unsupported {
        if (!hasGroovy()) {
            throw new PathEvaluator.Unsupported(
                    "the application has no Groovy runtime loaded, so this can only read values");
        }
        Captured frame = Captured.read(thread, frameIndex);
        String source = "{ -> " + rewriteThis(expression, frame.thisValue != null) + "\n}";

        List<EventRequest> disabled = disableRequests();
        evaluating.accept(true);
        CompletableFuture<Value> run = CompletableFuture.supplyAsync(() -> {
            try {
                return runIn(thread, frame, source);
            } catch (PathEvaluator.Unsupported e) {
                throw new java.util.concurrent.CompletionException(e);
            } finally {
                restore(disabled);
                evaluating.accept(false);
            }
        }, runnable -> {
            Thread worker = new Thread(runnable, "groovy-dap-evaluate");
            worker.setDaemon(true);
            worker.start();
        });

        try {
            return await(run, thread);
        } catch (TimeoutException blocked) {
            ThreadReference owner = lockOwner(thread);
            if (owner == null) {
                throw new PathEvaluator.Unsupported("the expression did not finish within " + timeoutMs
                        + " ms and is still running in the application (" + whereIs(thread)
                        + "); Continue lets it finish");
            }
            String name = safeName(owner);
            owner.resume();
            log.accept("evaluation was waiting for a lock held by thread '" + name
                    + "'; resumed that thread to free it -- the application is no longer fully paused");
            try {
                return await(run, thread);
            } catch (TimeoutException stillBlocked) {
                throw new PathEvaluator.Unsupported("the expression is still blocked after resuming thread '"
                        + name + "'; Continue lets it finish");
            }
        }
    }

    private Value await(CompletableFuture<Value> run, ThreadReference thread)
            throws PathEvaluator.Unsupported, TimeoutException {
        try {
            Value result = run.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (result instanceof ObjectReference) {
                synchronized (this) {
                    pinned.add((ObjectReference) result);
                }
            }
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PathEvaluator.Unsupported("interrupted while evaluating");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() instanceof java.util.concurrent.CompletionException
                    ? e.getCause().getCause() : e.getCause();
            if (cause instanceof PathEvaluator.Unsupported) {
                throw (PathEvaluator.Unsupported) cause;
            }
            throw new PathEvaluator.Unsupported("evaluation failed: " + cause);
        }
    }

    // ----------------------------------------------------------- the frame

    /** What the evaluation needs from the frame, read before anything is invoked. */
    private static final class Captured {
        final Map<String, Value> locals = new LinkedHashMap<>();
        ObjectReference delegate;
        ObjectReference thisValue;
        ObjectReference loader;

        static Captured read(ThreadReference thread, int frameIndex) throws PathEvaluator.Unsupported {
            Captured out = new Captured();
            StackFrame frame;
            try {
                frame = thread.frame(frameIndex);
            } catch (Exception e) {
                throw new PathEvaluator.Unsupported("no frame to evaluate against: " + e);
            }
            try {
                for (LocalVariable local : frame.visibleVariables()) {
                    try {
                        out.locals.put(local.name(), Values.unwrapReference(frame.getValue(local)));
                    } catch (InconsistentDebugInfoException notYet) {
                        // listed but not filled in yet; leave it out
                    }
                }
            } catch (Exception noDebugInfo) {
                // no local variable table; fields and this still work
            }
            ReferenceType declaring = frame.location().declaringType();
            out.loader = declaring.classLoader();
            ObjectReference self = frame.thisObject();
            // A static frame: the class object stands in, so bare names reach statics.
            out.delegate = self != null ? self : declaring.classObject();
            // In a closure body, Groovy's `this` is the enclosing object, not the
            // closure; the closure keeps it in Closure.thisObject.
            boolean inClosure = self != null && isA(self.referenceType(), "groovy.lang.Closure");
            out.thisValue = inClosure ? closureThis(self) : self;
            if (inClosure) {
                // What the closure captured lives in its fields, each in a Reference,
                // not in the frame's locals -- and the closure has no property for it.
                for (Field field : self.referenceType().fields()) {
                    Value value = self.getValue(field);
                    if (value instanceof ObjectReference && "groovy.lang.Reference".equals(
                            ((ObjectReference) value).referenceType().name())) {
                        out.locals.putIfAbsent(field.name(), Values.unwrapReference(value));
                    }
                }
            }
            return out;
        }

        private static ObjectReference closureThis(ObjectReference closure) {
            Field field = fieldOf(closure.referenceType(), "thisObject");
            Value value = field == null ? null : closure.getValue(field);
            return value instanceof ObjectReference ? (ObjectReference) value : closure;
        }
    }

    // ------------------------------------------------------------- running

    /** The Groovy runtime classes the evaluation uses, loaded if they are not yet. */
    private static final class Groovy {
        ClassType shell;
        ClassType binding;
    }

    /**
     * A class as the target has it, loaded through the frame's class loader if it
     * is not loaded yet. A Grails application has GroovyShell loaded long before
     * any breakpoint; a plain Groovy program has not (measured).
     */
    private ClassType load(ThreadReference thread, String name, ObjectReference loader,
                           List<ObjectReference> temporary) throws Exception {
        ClassType type = loaded(vm, name);
        if (type != null) {
            return type;
        }
        ClassType classClass = loaded(vm, "java.lang.Class");
        Method forName = method(classClass, "forName",
                "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;");
        Value found = classClass.invokeMethod(thread, forName,
                Arrays.asList(keep(vm.mirrorOf(name), temporary), vm.mirrorOf(true), loader),
                ObjectReference.INVOKE_SINGLE_THREADED);
        if (found instanceof com.sun.jdi.ClassObjectReference
                && ((com.sun.jdi.ClassObjectReference) found).reflectedType() instanceof ClassType) {
            return (ClassType) ((com.sun.jdi.ClassObjectReference) found).reflectedType();
        }
        throw new PathEvaluator.Unsupported(name + " could not be loaded in the application");
    }

    private Value runIn(ThreadReference thread, Captured frame, String source)
            throws PathEvaluator.Unsupported {
        List<ObjectReference> temporary = new ArrayList<>();
        try {
            Groovy groovy = new Groovy();
            groovy.binding = load(thread, "groovy.lang.Binding", frame.loader, temporary);
            groovy.shell = load(thread, "groovy.lang.GroovyShell", frame.loader, temporary);
            ObjectReference binding = keep(groovy.binding.newInstance(thread,
                    constructor(groovy.binding, "()V"), Collections.emptyList(),
                    ObjectReference.INVOKE_SINGLE_THREADED), temporary);
            Method setVariable = method(groovy.binding, "setVariable",
                    "(Ljava/lang/String;Ljava/lang/Object;)V");
            Map<String, Value> variables = new LinkedHashMap<>(frame.locals);
            if (frame.thisValue != null) {
                variables.put(THIS_NAME, frame.thisValue);
            }
            for (Map.Entry<String, Value> variable : variables.entrySet()) {
                StringReference name = keep(vm.mirrorOf(variable.getKey()), temporary);
                Value value = variable.getValue() instanceof PrimitiveValue
                        ? keep((ObjectReference) box(thread, (PrimitiveValue) variable.getValue()), temporary)
                        : variable.getValue();
                binding.invokeMethod(thread, setVariable, Arrays.asList(name, value),
                        ObjectReference.INVOKE_SINGLE_THREADED);
            }

            ObjectReference shell;
            if (frame.loader != null) {
                shell = keep(groovy.shell.newInstance(thread,
                        constructor(groovy.shell, "(Ljava/lang/ClassLoader;Lgroovy/lang/Binding;)V"),
                        List.of(frame.loader, binding), ObjectReference.INVOKE_SINGLE_THREADED), temporary);
            } else {
                shell = keep(groovy.shell.newInstance(thread,
                        constructor(groovy.shell, "(Lgroovy/lang/Binding;)V"),
                        List.of(binding), ObjectReference.INVOKE_SINGLE_THREADED), temporary);
            }

            StringReference text = keep(vm.mirrorOf(source), temporary);
            Value closure = shell.invokeMethod(thread,
                    method(groovy.shell, "evaluate", "(Ljava/lang/String;)Ljava/lang/Object;"),
                    List.of(text), ObjectReference.INVOKE_SINGLE_THREADED);
            if (!(closure instanceof ObjectReference)) {
                throw new PathEvaluator.Unsupported("the expression did not compile to a closure");
            }
            ObjectReference body = keep((ObjectReference) closure, temporary);
            ClassType closureType = (ClassType) body.referenceType();
            body.invokeMethod(thread, method(closureType, "setDelegate", "(Ljava/lang/Object;)V"),
                    Arrays.asList(frame.delegate), ObjectReference.INVOKE_SINGLE_THREADED);
            Value result = body.invokeMethod(thread, method(closureType, "call", "()Ljava/lang/Object;"),
                    Collections.emptyList(), ObjectReference.INVOKE_SINGLE_THREADED);

            // A GString is shown as the text it makes, which is what anyone typing
            // "t=${total}" wants to see.
            if (result instanceof ObjectReference && isA(((ObjectReference) result).referenceType(),
                    "groovy.lang.GString")) {
                ObjectReference gstring = (ObjectReference) result;
                result = gstring.invokeMethod(thread,
                        method((ClassType) gstring.referenceType(), "toString", "()Ljava/lang/String;"),
                        Collections.emptyList(), ObjectReference.INVOKE_SINGLE_THREADED);
            }
            if (result instanceof ObjectReference) {
                ((ObjectReference) result).disableCollection();
            }
            return result;
        } catch (InvocationException thrown) {
            throw new PathEvaluator.Unsupported(describe(thread, thrown.exception()));
        } catch (PathEvaluator.Unsupported e) {
            throw e;
        } catch (Exception e) {
            throw new PathEvaluator.Unsupported("could not evaluate in the application: " + e);
        } finally {
            for (ObjectReference object : temporary) {
                try {
                    object.enableCollection();
                } catch (Exception ignored) {
                    // collected or gone
                }
            }
        }
    }

    /** What the expression threw: its class and message, the message asked for if need be. */
    private String describe(ThreadReference thread, ObjectReference thrown) {
        String type = thrown.referenceType().name();
        String message = null;
        try {
            Field detail = fieldOf(thrown.referenceType(), "detailMessage");
            Value value = detail == null ? null : thrown.getValue(detail);
            if (value instanceof StringReference) {
                message = ((StringReference) value).value();
            }
            if (message == null) {
                // MissingPropertyException and friends build their message in getMessage().
                Value asked = thrown.invokeMethod(thread,
                        method((ClassType) thrown.referenceType(), "getMessage", "()Ljava/lang/String;"),
                        Collections.emptyList(), ObjectReference.INVOKE_SINGLE_THREADED);
                if (asked instanceof StringReference) {
                    message = ((StringReference) asked).value();
                }
            }
        } catch (Exception ignored) {
            // the type alone will do
        }
        if (message == null) {
            return type;
        }
        // A compile error runs to many lines of context; the first says what.
        String first = message.strip().split("\\R", 2)[0];
        return type.substring(type.lastIndexOf('.') + 1) + ": " + first;
    }

    private Value box(ThreadReference thread, PrimitiveValue value) throws Exception {
        String type;
        String signature;
        if (value instanceof IntegerValue) {
            type = "java.lang.Integer"; signature = "(I)Ljava/lang/Integer;";
        } else if (value instanceof LongValue) {
            type = "java.lang.Long"; signature = "(J)Ljava/lang/Long;";
        } else if (value instanceof BooleanValue) {
            type = "java.lang.Boolean"; signature = "(Z)Ljava/lang/Boolean;";
        } else if (value instanceof DoubleValue) {
            type = "java.lang.Double"; signature = "(D)Ljava/lang/Double;";
        } else if (value instanceof CharValue) {
            type = "java.lang.Character"; signature = "(C)Ljava/lang/Character;";
        } else if (value instanceof FloatValue) {
            type = "java.lang.Float"; signature = "(F)Ljava/lang/Float;";
        } else if (value instanceof ShortValue) {
            type = "java.lang.Short"; signature = "(S)Ljava/lang/Short;";
        } else if (value instanceof ByteValue) {
            type = "java.lang.Byte"; signature = "(B)Ljava/lang/Byte;";
        } else {
            throw new PathEvaluator.Unsupported("cannot box " + value.type().name());
        }
        ClassType box = loaded(vm, type);
        if (box == null) {
            throw new PathEvaluator.Unsupported(type + " is not loaded in the target");
        }
        return box.invokeMethod(thread, method(box, "valueOf", signature), List.of(value),
                ObjectReference.INVOKE_SINGLE_THREADED);
    }

    // ------------------------------------------------------ requests, locks

    /** Every request that could stop code the evaluation runs, turned off; the ones that were on. */
    private List<EventRequest> disableRequests() {
        EventRequestManager erm = vm.eventRequestManager();
        List<EventRequest> all = new ArrayList<>();
        all.addAll(erm.breakpointRequests());
        all.addAll(erm.exceptionRequests());
        all.addAll(erm.stepRequests());
        all.addAll(erm.methodEntryRequests());
        all.addAll(erm.methodExitRequests());
        all.addAll(erm.accessWatchpointRequests());
        all.addAll(erm.modificationWatchpointRequests());
        List<EventRequest> disabled = new ArrayList<>();
        for (EventRequest request : all) {
            if (request.isEnabled()) {
                request.disable();
                disabled.add(request);
            }
        }
        return disabled;
    }

    private static void restore(List<EventRequest> disabled) {
        for (EventRequest request : disabled) {
            try {
                request.enable();
            } catch (Exception ignored) {
                // deleted meanwhile (the user cleared the breakpoint) or the VM is gone
            }
        }
    }

    /**
     * The thread holding the lock the evaluating thread is waiting for, or null.
     * The thread has to be suspended to be asked; it is resumed again straight away.
     */
    private static ThreadReference lockOwner(ThreadReference thread) {
        try {
            if (thread.status() != ThreadReference.THREAD_STATUS_MONITOR) {
                return null;
            }
            thread.suspend();
            try {
                ObjectReference monitor = thread.currentContendedMonitor();
                return monitor == null ? null : monitor.owningThread();
            } finally {
                thread.resume();
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** The thread's state and its top frames, for saying where an evaluation is stuck. */
    private static String whereIs(ThreadReference thread) {
        String[] states = {"zombie", "running", "sleeping", "waiting for a lock", "waiting",
            "not started", "starting"};
        int status;
        try {
            status = thread.status();
        } catch (Exception e) {
            return "state unknown";
        }
        String state = status >= 0 && status < states.length ? states[status] : "state " + status;
        StringBuilder out = new StringBuilder(state);
        try {
            thread.suspend();
            try {
                int count = Math.min(3, thread.frameCount());
                for (int i = 0; i < count; i++) {
                    com.sun.jdi.Location at = thread.frame(i).location();
                    out.append(i == 0 ? " in " : " < ").append(at.declaringType().name())
                            .append('.').append(at.method().name());
                }
            } finally {
                thread.resume();
            }
        } catch (Exception ignored) {
            // the state alone will do
        }
        return out.toString();
    }

    // --------------------------------------------------------------- helpers

    /**
     * {@code this} as written by the user, renamed to the binding variable that
     * holds the stopped object; inside the evaluation's own closure {@code this}
     * would mean the script. Words inside string literals are left alone.
     */
    static String rewriteThis(String expression, boolean hasThis) {
        if (!hasThis) {
            return expression;
        }
        StringBuilder out = new StringBuilder(expression.length() + 16);
        char quote = 0;
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (quote != 0) {
                out.append(c);
                if (c == '\\' && i + 1 < expression.length()) {
                    out.append(expression.charAt(++i));
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                out.append(c);
                continue;
            }
            boolean wordStart = i == 0 || !Character.isJavaIdentifierPart(expression.charAt(i - 1));
            int end = i + 4;
            boolean wordEnd = end >= expression.length()
                    || !Character.isJavaIdentifierPart(expression.charAt(end));
            boolean afterDot = i > 0 && expression.charAt(i - 1) == '.';
            if (wordStart && wordEnd && !afterDot && expression.startsWith("this", i)) {
                out.append(THIS_NAME);
                i = end - 1;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static <T extends ObjectReference> T keep(T object, List<ObjectReference> temporary) {
        if (object != null) {
            object.disableCollection();
            temporary.add(object);
        }
        return object;
    }

    private static ClassType loaded(VirtualMachine vm, String name) {
        for (ReferenceType type : vm.classesByName(name)) {
            if (type instanceof ClassType) {
                return (ClassType) type;
            }
        }
        return null;
    }

    private static Method constructor(ClassType type, String signature) throws PathEvaluator.Unsupported {
        return method(type, "<init>", signature);
    }

    private static Method method(ClassType type, String name, String signature)
            throws PathEvaluator.Unsupported {
        Method found = type.concreteMethodByName(name, signature);
        if (found == null) {
            throw new PathEvaluator.Unsupported("no " + type.name() + "." + name + signature
                    + " in the application's Groovy runtime");
        }
        return found;
    }

    private static Field fieldOf(ReferenceType type, String name) {
        ReferenceType current = type;
        while (current != null) {
            Field field = current.fieldByName(name);
            if (field != null) {
                return field;
            }
            current = current instanceof ClassType ? ((ClassType) current).superclass() : null;
        }
        return null;
    }

    private static boolean isA(ReferenceType type, String className) {
        ReferenceType current = type;
        while (current instanceof ClassType) {
            if (current.name().equals(className)) {
                return true;
            }
            current = ((ClassType) current).superclass();
        }
        return false;
    }

    private static String safeName(ThreadReference thread) {
        try {
            return thread.name();
        } catch (Exception e) {
            return "?";
        }
    }
}
