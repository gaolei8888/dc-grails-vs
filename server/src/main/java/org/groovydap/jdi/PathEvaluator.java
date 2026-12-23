package org.groovydap.jdi;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.Field;
import com.sun.jdi.InconsistentDebugInfoException;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StackFrame;
import com.sun.jdi.Value;

/**
 * The reading half of {@link Expression}: a name resolved against a stopped frame,
 * and one {@code .field} / {@code [key]} step from a value, by reading only.
 *
 * <p>Nothing here invokes anything in the target VM: a method call means resuming
 * threads to run it, which can deadlock and can change what is being inspected.
 */
public final class PathEvaluator {

    /** What the caller asked for and this cannot give, with the reason. */
    public static final class Unsupported extends Exception {
        private static final long serialVersionUID = 1L;

        /**
         * Whether running the expression in the application could answer it. False
         * for what must never be run from a debugger's evaluate -- an assignment,
         * which would change only a copy and look as if it had changed the variable.
         */
        public final boolean runnable;

        Unsupported(String message) {
            this(message, true);
        }

        Unsupported(String message, boolean runnable) {
            super(message);
            this.runnable = runnable;
        }
    }

    private PathEvaluator() {
    }

    /**
     * The first name: a local, then a field of this, then a static of the frame
     * class, then the request. The order a reader of the source would try.
     */
    static Value resolveRoot(String name, StackFrame frame, ObjectReference webRequest)
            throws Unsupported {
        if (name.equals("this")) {
            ObjectReference self = frame.thisObject();
            if (self == null) {
                throw new Unsupported("this is not available in a static frame");
            }
            return self;
        }
        try {
            LocalVariable local = frame.visibleVariableByName(name);
            if (local != null) {
                return frame.getValue(local);
            }
        } catch (InconsistentDebugInfoException e) {
            // Listed, but the slot is not filled yet; see Variables.FrameLocals.
            // Falling through would report "no local named" about a name that exists.
            throw new Unsupported("'" + name + "' is not readable at this point "
                    + "(it is initialised later in this method)");
        } catch (Exception ignored) {
            // no local variable information here; keep looking
        }

        ObjectReference self = frame.thisObject();
        if (self != null) {
            Field field = self.referenceType().fieldByName(name);
            if (field != null) {
                return self.getValue(field);
            }
        }

        ReferenceType declaring = frame.location().declaringType();
        Field staticField = declaring.fieldByName(name);
        if (staticField != null && staticField.isStatic()) {
            return declaring.getValue(staticField);
        }

        if (webRequest != null) {
            Field requestField = webRequest.referenceType().fieldByName(name);
            if (requestField != null) {
                return webRequest.getValue(requestField);
            }
        }
        throw new Unsupported("no local, field or request attribute named " + name);
    }

    static Value step(Value raw, String accessor, String previous) throws Unsupported {
        Value current = Values.unwrapReference(raw);
        if (current == null) {
            throw new Unsupported(previous + " is null");
        }
        if (accessor.charAt(0) == '[') {
            return index(current, accessor.substring(1, accessor.length() - 1), previous);
        }
        if (!(current instanceof ObjectReference)) {
            throw new Unsupported(previous + " is a " + current.type().name()
                    + ", which has no field " + accessor);
        }
        ObjectReference object = (ObjectReference) current;

        // A map reads by key before it reads by field: params.id means the
        // parameter, not a field of GrailsParameterMap.
        MapReader.Lookup byKey = MapReader.get(object, accessor);
        if (byKey.found) {
            return byKey.value;
        }
        Field field = object.referenceType().fieldByName(accessor);
        if (field == null) {
            // A map that was searched and came back empty-handed is a different
            // answer from an object without such a field, and the one the reader
            // of "params.id" wants to hear.
            throw new Unsupported(object.referenceType().name()
                    + (MapReader.tableOf(object) != null
                        ? " has no entry " + accessor
                        : " has no field " + accessor));
        }
        return object.getValue(field);
    }

    private static Value index(Value current, String key, String previous) throws Unsupported {
        String unquoted = unquote(key);
        if (current instanceof ArrayReference) {
            return ((ArrayReference) current).getValue(asInt(unquoted, previous));
        }
        if (!(current instanceof ObjectReference)) {
            throw new Unsupported(previous + " cannot be indexed");
        }
        ObjectReference object = (ObjectReference) current;
        MapReader.Lookup byKey = MapReader.get(object, unquoted);
        if (byKey.found) {
            return byKey.value;
        }
        MapReader.Lookup byIndex = MapReader.element(object, asInt(unquoted, previous));
        if (byIndex.found) {
            return byIndex.value;
        }
        throw new Unsupported(previous + " is a " + object.referenceType().name()
                + ", with no such key and no element there");
    }

    private static int asInt(String text, String previous) throws Unsupported {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new Unsupported(previous + " has no key " + text + ", and that is not an index");
        }
    }

    private static String unquote(String key) {
        if (key.length() >= 2) {
            char first = key.charAt(0);
            if ((first == '\'' || first == '"') && key.charAt(key.length() - 1) == first) {
                return key.substring(1, key.length() - 1);
            }
        }
        return key;
    }
}
