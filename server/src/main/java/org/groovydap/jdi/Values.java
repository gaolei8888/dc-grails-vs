package org.groovydap.jdi;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.LongValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.Value;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The unwrappings every reader of a Groovy value needs: Reference, the boxes, and
 * the value types that would otherwise show as an object id (BigDecimal,
 * BigInteger, enum constants) -- all read from fields, never by calling.
 *
 * <p>Kept in one place because the variables pane, a hover, a log message and a
 * breakpoint condition all have to do them, and a box list that disagreed between
 * two of those would show a value one way and compare it another.
 */
public final class Values {

    /** The box Groovy puts around a local that a closure captures. */
    private static final String REFERENCE_CLASS = "groovy.lang.Reference";

    /**
     * Boxed primitives. Groovy boxes far more than Java does -- every value that
     * crosses a metaclass call site arrives as an Integer -- so leaving these
     * wrapped hides most of what anyone is looking at.
     */
    private static final Set<String> BOXES = new HashSet<>(Arrays.asList(
            "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
            "java.lang.Double", "java.lang.Float", "java.lang.Boolean",
            "java.lang.Character"));

    private Values() {
    }

    /** One level out of {@code groovy.lang.Reference}, or the value unchanged. */
    public static Value unwrapReference(Value value) {
        if (!(value instanceof ObjectReference)) {
            return value;
        }
        ObjectReference object = (ObjectReference) value;
        if (!REFERENCE_CLASS.equals(object.referenceType().name())) {
            return value;
        }
        Field field = object.referenceType().fieldByName("value");
        return field == null ? value : object.getValue(field);
    }

    public static boolean isBox(String typeName) {
        return BOXES.contains(typeName);
    }

    /**
     * What a boxed primitive holds, read as a field.
     *
     * <p>A field read, not an {@code intValue()} call: invoking a method in the
     * target VM means resuming its threads to run it, and a debugger that runs
     * application code to describe a value can deadlock or change what it is
     * describing.
     *
     * @return null if this is not a box, or holds something that is not a primitive
     */
    public static Value boxedValue(ObjectReference object) {
        if (!BOXES.contains(object.referenceType().name())) {
            return null;
        }
        Field field = object.referenceType().fieldByName("value");
        if (field == null) {
            return null;
        }
        Value inner = object.getValue(field);
        // BigInteger keeps an int[]; nothing here can say anything useful about it.
        return inner instanceof ArrayReference ? null : inner;
    }

    /**
     * A {@code java.math.BigDecimal}, rebuilt from its fields: the digits in
     * {@code intCompact} when they fit in a long (nearly every amount of money),
     * otherwise in the BigInteger {@code intVal}; and the {@code scale}.
     *
     * @return null if this is not a BigDecimal, or its fields are not the expected ones
     */
    public static BigDecimal bigDecimal(ObjectReference object) {
        try {
            ReferenceType type = object.referenceType();
            if (!"java.math.BigDecimal".equals(type.name())) {
                return null;
            }
            int scale = ((IntegerValue) object.getValue(type.fieldByName("scale"))).value();
            long compact = ((LongValue) object.getValue(type.fieldByName("intCompact"))).value();
            if (compact != Long.MIN_VALUE) {
                return BigDecimal.valueOf(compact, scale);
            }
            Value digits = object.getValue(type.fieldByName("intVal"));
            BigInteger unscaled = digits instanceof ObjectReference
                    ? bigInteger((ObjectReference) digits) : null;
            return unscaled == null ? null : new BigDecimal(unscaled, scale);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * A {@code java.math.BigInteger}, rebuilt from {@code signum} and the
     * big-endian magnitude {@code mag}.
     *
     * @return null if this is not a BigInteger, or its fields are not the expected ones
     */
    public static BigInteger bigInteger(ObjectReference object) {
        try {
            ReferenceType type = object.referenceType();
            if (!"java.math.BigInteger".equals(type.name())) {
                return null;
            }
            int signum = ((IntegerValue) object.getValue(type.fieldByName("signum"))).value();
            List<Value> words = ((ArrayReference) object.getValue(type.fieldByName("mag"))).getValues();
            byte[] magnitude = new byte[words.size() * 4];
            for (int i = 0; i < words.size(); i++) {
                int word = ((IntegerValue) words.get(i)).value();
                magnitude[i * 4] = (byte) (word >>> 24);
                magnitude[i * 4 + 1] = (byte) (word >>> 16);
                magnitude[i * 4 + 2] = (byte) (word >>> 8);
                magnitude[i * 4 + 3] = (byte) word;
            }
            return new BigInteger(signum, magnitude);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The constant's name, read from {@code java.lang.Enum.name}; null if this is
     * not an enum constant. Walks up the superclasses because a constant with a
     * body is an instance of an anonymous subclass ({@code Tier$1}).
     */
    public static String enumName(ObjectReference object) {
        try {
            if (!(object.referenceType() instanceof ClassType)) {
                return null;
            }
            for (ClassType type = (ClassType) object.referenceType(); type != null; type = type.superclass()) {
                if ("java.lang.Enum".equals(type.name())) {
                    Value name = object.getValue(type.fieldByName("name"));
                    return name instanceof StringReference ? ((StringReference) name).value() : null;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /** The class an enum constant belongs to: Tier for both Tier.GOLD and the anonymous Tier$1. */
    public static ReferenceType enumType(ObjectReference object) {
        ClassType type = (ClassType) object.referenceType();
        while (type.superclass() != null && !"java.lang.Enum".equals(type.superclass().name())) {
            type = type.superclass();
        }
        return type;
    }
}
