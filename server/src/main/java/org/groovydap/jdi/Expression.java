package org.groovydap.jdi;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.ByteValue;
import com.sun.jdi.CharValue;
import com.sun.jdi.ClassType;
import com.sun.jdi.DoubleValue;
import com.sun.jdi.Field;
import com.sun.jdi.FloatValue;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.InterfaceType;
import com.sun.jdi.LongValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ShortValue;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.Value;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A Groovy expression answered by reading the stopped frame, never by running code.
 *
 * <p>What people type into a watch, a condition or a logpoint is mostly arithmetic,
 * comparisons and {@code &&}/{@code ||} over variables -- {@code total + 1},
 * {@code user != null && user.age > 18}, {@code items.size()}. Each of those can be
 * answered from field reads and a little arithmetic on this side. The rest -- a
 * call to anything but {@code size()} / {@code length()} / {@code isEmpty()}, a
 * closure, an assignment -- needs the expression compiled and run inside the
 * application, and is refused by name rather than answered wrongly.
 *
 * <p>Values flow through as either the target's own JDI {@link Value} (so a plain
 * path still shows exactly what the variables pane shows, with its type and its
 * children) or, once an operator has touched them, a Java value: {@link Long},
 * {@link BigDecimal}, {@link Double}, {@link String}, {@link Boolean},
 * {@link Character}. Groovy's number rules are followed where they matter: decimal
 * literals and {@code /} are BigDecimal, so {@code 0.1 + 0.2} is {@code 0.3}.
 *
 * <p>Parsing is separate from evaluating so that a breakpoint condition with a
 * syntax error is reported when it is set, not on the first hit.
 */
public final class Expression {

    private final String source;
    private final Node root;

    private Expression(String source, Node root) {
        this.source = source;
        this.root = root;
    }

    /** @throws PathEvaluator.Unsupported for a syntax error or something only running code could do */
    public static Expression parse(String text) throws PathEvaluator.Unsupported {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            throw new PathEvaluator.Unsupported("empty expression", false);
        }
        Parser parser = new Parser(trimmed, Lexer.tokens(trimmed));
        Node root = parser.expression();
        parser.expectEnd();
        return new Expression(trimmed, root);
    }

    /** The value: a JDI {@link Value} (or null), or a Java value made by an operator. */
    public Object evaluate(StackFrame frame, ObjectReference webRequest)
            throws PathEvaluator.Unsupported {
        return root.eval(new Scope(frame, webRequest));
    }

    /** Groovy truth of the value, which is what a breakpoint condition asks. */
    public boolean test(StackFrame frame, ObjectReference webRequest)
            throws PathEvaluator.Unsupported {
        return truth(plain(evaluate(frame, webRequest)));
    }

    @Override
    public String toString() {
        return source;
    }

    // ------------------------------------------------------------- rendering

    /** A Java value as the variables pane would show it: strings quoted. */
    static String render(Object value) {
        return value instanceof String ? "\"" + value + "\"" : text(value);
    }

    /** A Java value as a log line would show it: strings bare. */
    static String text(Object value) {
        if (value instanceof BigDecimal) {
            return ((BigDecimal) value).toPlainString();
        }
        return String.valueOf(value);
    }

    static String typeName(Object value) {
        if (value instanceof Long) {
            long n = (Long) value;
            return n == (int) n ? "java.lang.Integer" : "java.lang.Long";
        }
        return value == null ? "null" : value.getClass().getName();
    }

    // ---------------------------------------------------------------- lexing

    private enum Kind { NUMBER, STRING, IDENT, OP, END }

    private static final class Token {
        final Kind kind;
        final String text;
        final Object value; // a number or string literal's value
        final int start;
        final int end;

        Token(Kind kind, String text, Object value, int start, int end) {
            this.kind = kind;
            this.text = text;
            this.value = value;
            this.start = start;
            this.end = end;
        }

        boolean is(String op) {
            return kind == Kind.OP && text.equals(op);
        }
    }

    private static final class Lexer {
        /** Longest first, so that "?." is not read as "?" then ".". */
        private static final String[] OPERATORS = {
            "<=>", "===", "!==", "==~", "**=", "<<=", ">>=",
            "?.", "?:", "*.", ".&", "..", "=~", "==", "!=", "<=", ">=", "&&", "||", "<<", ">>",
            "++", "--", "+=", "-=", "*=", "/=", "%=", "**", "->", "::",
            "+", "-", "*", "/", "%", "<", ">", "!", "?", ":", "(", ")", "[", "]", ".", ",",
            "{", "}", "=", "&", "|", "^", "~", "@", ";",
        };

        static List<Token> tokens(String text) throws PathEvaluator.Unsupported {
            List<Token> out = new ArrayList<>();
            int i = 0;
            while (i < text.length()) {
                char c = text.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                } else if (Character.isDigit(c)) {
                    i = number(text, i, out);
                } else if (c == '\'' || c == '"') {
                    i = string(text, i, out);
                } else if (Character.isJavaIdentifierStart(c)) {
                    int start = i;
                    while (i < text.length() && Character.isJavaIdentifierPart(text.charAt(i))) {
                        i++;
                    }
                    out.add(new Token(Kind.IDENT, text.substring(start, i), null, start, i));
                } else {
                    i = operator(text, i, out);
                }
            }
            out.add(new Token(Kind.END, "end of expression", null, text.length(), text.length()));
            return out;
        }

        private static int number(String text, int start, List<Token> out)
                throws PathEvaluator.Unsupported {
            int i = start;
            while (i < text.length() && Character.isDigit(text.charAt(i))) {
                i++;
            }
            boolean decimal = false;
            // "1..3" is a range, not the decimal "1." followed by ".3".
            if (i + 1 < text.length() && text.charAt(i) == '.' && Character.isDigit(text.charAt(i + 1))) {
                decimal = true;
                i++;
                while (i < text.length() && Character.isDigit(text.charAt(i))) {
                    i++;
                }
            }
            if (i < text.length() && Character.isJavaIdentifierPart(text.charAt(i))) {
                throw new PathEvaluator.Unsupported("unexpected " + text.substring(start, i + 1)
                        + ": number suffixes and hex/binary literals are not supported here");
            }
            String digits = text.substring(start, i);
            Object value = decimal ? (Object) new BigDecimal(digits) : (Object) parseWhole(digits);
            out.add(new Token(Kind.NUMBER, digits, value, start, i));
            return i;
        }

        private static Object parseWhole(String digits) throws PathEvaluator.Unsupported {
            try {
                return Long.valueOf(digits);
            } catch (NumberFormatException e) {
                throw new PathEvaluator.Unsupported(digits + " is too large");
            }
        }

        private static int string(String text, int start, List<Token> out)
                throws PathEvaluator.Unsupported {
            char quote = text.charAt(start);
            StringBuilder value = new StringBuilder();
            int i = start + 1;
            while (i < text.length()) {
                char c = text.charAt(i);
                if (c == quote) {
                    out.add(new Token(Kind.STRING, text.substring(start, i + 1), value.toString(),
                            start, i + 1));
                    return i + 1;
                }
                if (c == '\\' && i + 1 < text.length()) {
                    char e = text.charAt(i + 1);
                    switch (e) {
                        case 'n': value.append('\n'); break;
                        case 't': value.append('\t'); break;
                        case 'r': value.append('\r'); break;
                        case 'b': value.append('\b'); break;
                        case 'f': value.append('\f'); break;
                        case '\\': case '\'': case '"': case '$': value.append(e); break;
                        default:
                            throw new PathEvaluator.Unsupported("escape \\" + e + " is not supported here");
                    }
                    i += 2;
                    continue;
                }
                // A double-quoted string with ${...} or $name in it is a GString: its
                // value is made by running toString() on whatever is interpolated.
                if (c == '$' && quote == '"' && i + 1 < text.length()
                        && (text.charAt(i + 1) == '{' || Character.isJavaIdentifierStart(text.charAt(i + 1)))) {
                    throw new PathEvaluator.Unsupported(
                            "string interpolation is not supported here: it would run code in the application");
                }
                value.append(c);
                i++;
            }
            throw new PathEvaluator.Unsupported("unterminated string starting at " + text.substring(start));
        }

        private static int operator(String text, int start, List<Token> out)
                throws PathEvaluator.Unsupported {
            for (String op : OPERATORS) {
                if (text.startsWith(op, start)) {
                    out.add(new Token(Kind.OP, op, null, start, start + op.length()));
                    return start + op.length();
                }
            }
            throw new PathEvaluator.Unsupported("unexpected " + text.charAt(start));
        }
    }

    // --------------------------------------------------------------- parsing

    private static final Set<String> ASSIGNMENTS = Set.of(
            "=", "+=", "-=", "*=", "/=", "%=", "**=", "<<=", ">>=", "++", "--");
    private static final Set<String> WORD_OPERATORS = Set.of("in", "as", "instanceof");
    private static final Set<String> READABLE_CALLS = Set.of("size", "length", "isEmpty");

    /**
     * Recursive descent over Groovy's precedence, lowest first:
     * ternary/Elvis, ||, &&, == !=, &lt; &lt;= &gt; &gt;=, + -, * / %, unary, postfix.
     */
    private static final class Parser {
        private final String source;
        private final List<Token> tokens;
        private int at;

        Parser(String source, List<Token> tokens) {
            this.source = source;
            this.tokens = tokens;
        }

        private Token peek() {
            return tokens.get(at);
        }

        private Token next() {
            return tokens.get(at++);
        }

        private boolean accept(String op) {
            if (peek().is(op)) {
                at++;
                return true;
            }
            return false;
        }

        private String textFrom(int startToken) {
            int from = tokens.get(startToken).start;
            int to = tokens.get(at - 1).end;
            return source.substring(from, to).trim();
        }

        void expectEnd() throws PathEvaluator.Unsupported {
            Token t = peek();
            if (t.kind != Kind.END) {
                throw unexpected(t);
            }
        }

        /** Why a token cannot be here, said in terms of what it would have needed. */
        private PathEvaluator.Unsupported unexpected(Token t) {
            if (t.kind == Kind.END) {
                return new PathEvaluator.Unsupported("unexpected end of expression");
            }
            if (t.kind == Kind.OP) {
                if (ASSIGNMENTS.contains(t.text)) {
                    return new PathEvaluator.Unsupported("assignment is not supported here: "
                            + "change a value from the Variables pane", false);
                }
                if (t.is("{") || t.is("}") || t.is("->")) {
                    return closures();
                }
                if (t.is("(")) {
                    return calls("a call");
                }
                if (!t.is(")") && !t.is("]") && !t.is(",") && !t.is(":")) {
                    return new PathEvaluator.Unsupported("operators are not supported here: '"
                            + t.text + "'");
                }
            }
            if (t.kind == Kind.IDENT && WORD_OPERATORS.contains(t.text)) {
                return new PathEvaluator.Unsupported("operators are not supported here: '"
                        + t.text + "'");
            }
            return new PathEvaluator.Unsupported("unexpected " + t.text);
        }

        Node expression() throws PathEvaluator.Unsupported {
            int start = at;
            Node condition = or();
            if (accept("?:")) {
                Node fallback = expression();
                return new Elvis(textFrom(start), condition, fallback);
            }
            if (accept("?")) {
                Node yes = expression();
                if (!accept(":")) {
                    throw new PathEvaluator.Unsupported("expected : in " + textFrom(start));
                }
                Node no = expression();
                return new Ternary(textFrom(start), condition, yes, no);
            }
            return condition;
        }

        private Node or() throws PathEvaluator.Unsupported {
            int start = at;
            Node left = and();
            while (accept("||")) {
                left = new Logic(textFrom(start), false, left, and());
            }
            return left;
        }

        private Node and() throws PathEvaluator.Unsupported {
            int start = at;
            Node left = equality();
            while (accept("&&")) {
                left = new Logic(textFrom(start), true, left, equality());
            }
            return left;
        }

        private Node equality() throws PathEvaluator.Unsupported {
            int start = at;
            Node left = relational();
            while (peek().is("==") || peek().is("!=")) {
                String op = next().text;
                left = new Compare(textFrom(start), op, left, relational());
            }
            return left;
        }

        private Node relational() throws PathEvaluator.Unsupported {
            int start = at;
            Node left = additive();
            while (peek().is("<") || peek().is("<=") || peek().is(">") || peek().is(">=")) {
                String op = next().text;
                left = new Compare(textFrom(start), op, left, additive());
            }
            return left;
        }

        private Node additive() throws PathEvaluator.Unsupported {
            int start = at;
            Node left = multiplicative();
            while (peek().is("+") || peek().is("-")) {
                String op = next().text;
                left = new Arithmetic(textFrom(start), op, left, multiplicative());
            }
            return left;
        }

        private Node multiplicative() throws PathEvaluator.Unsupported {
            int start = at;
            Node left = unary();
            while (peek().is("*") || peek().is("/") || peek().is("%")) {
                String op = next().text;
                left = new Arithmetic(textFrom(start), op, left, unary());
            }
            return left;
        }

        private Node unary() throws PathEvaluator.Unsupported {
            int start = at;
            if (accept("!")) {
                return new Not(textFrom(start), unary());
            }
            if (peek().is("-") || peek().is("+")) {
                String op = next().text;
                return new Sign(textFrom(start), op, unary());
            }
            return postfix();
        }

        private Node postfix() throws PathEvaluator.Unsupported {
            int start = at;
            Node node = primary();
            while (true) {
                Token t = peek();
                if (t.is(".") || t.is("?.")) {
                    next();
                    boolean safe = t.is("?.");
                    Token name = next();
                    if (name.kind != Kind.IDENT) {
                        throw unexpected(name);
                    }
                    if (peek().is("(")) {
                        node = call(start, node, name.text, safe);
                    } else if (peek().is("{")) {
                        throw closures();
                    } else {
                        node = new Property(textFrom(start), node, name.text, safe);
                    }
                } else if (t.is("[")) {
                    next();
                    Node key = expression();
                    if (!accept("]")) {
                        throw new PathEvaluator.Unsupported("missing ] in " + textFrom(start));
                    }
                    node = new Index(textFrom(start), node, key);
                } else if (t.is("(")) {
                    throw calls(textFrom(start) + "(...)");
                } else if (t.is("{")) {
                    throw closures();
                } else {
                    return node;
                }
            }
        }

        /** {@code target.name(...)}: only the three that can be answered by reading. */
        private Node call(int start, Node target, String name, boolean safe)
                throws PathEvaluator.Unsupported {
            next(); // (
            if (!accept(")")) {
                throw calls(name + "(...)");
            }
            if (peek().is("{")) {
                throw closures();
            }
            if (!READABLE_CALLS.contains(name)) {
                throw calls(name + "()");
            }
            return new ReadCall(textFrom(start), target, name, safe);
        }

        private Node primary() throws PathEvaluator.Unsupported {
            int start = at;
            Token t = next();
            switch (t.kind) {
                case NUMBER:
                case STRING:
                    return new Literal(t.text, t.value);
                case IDENT:
                    switch (t.text) {
                        case "true": return new Literal(t.text, Boolean.TRUE);
                        case "false": return new Literal(t.text, Boolean.FALSE);
                        case "null": return new Literal(t.text, null);
                        case "new": throw calls("new");
                        default:
                            if (WORD_OPERATORS.contains(t.text)) {
                                throw unexpected(t);
                            }
                            if (peek().is("(")) {
                                throw calls(t.text + "(...)");
                            }
                            if (peek().is("{")) {
                                throw closures();
                            }
                            return new Name(t.text);
                    }
                case OP:
                    if (t.is("(")) {
                        Node inner = expression();
                        if (!accept(")")) {
                            throw new PathEvaluator.Unsupported("missing ) in " + textFrom(start));
                        }
                        return new Group(textFrom(start), inner);
                    }
                    if (t.is("[")) {
                        throw new PathEvaluator.Unsupported(
                                "list and map literals are not supported here");
                    }
                    throw unexpected(t);
                default:
                    throw unexpected(t);
            }
        }
    }

    private static PathEvaluator.Unsupported calls(String what) {
        return new PathEvaluator.Unsupported("method calls are not supported here: "
                + what + " would run code in the application");
    }

    private static PathEvaluator.Unsupported closures() {
        return new PathEvaluator.Unsupported(
                "closures are not supported here: they would run code in the application");
    }

    // ------------------------------------------------------------ evaluation

    private static final class Scope {
        final StackFrame frame;
        final ObjectReference webRequest;

        Scope(StackFrame frame, ObjectReference webRequest) {
            this.frame = frame;
            this.webRequest = webRequest;
        }
    }

    private interface Node {
        Object eval(Scope scope) throws PathEvaluator.Unsupported;
    }

    private static final class Literal implements Node {
        private final String text;
        private final Object value;

        Literal(String text, Object value) {
            this.text = text;
            this.value = value;
        }

        @Override
        public Object eval(Scope scope) {
            return value;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Name implements Node {
        private final String name;

        Name(String name) {
            this.name = name;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            return PathEvaluator.resolveRoot(name, scope.frame, scope.webRequest);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    private static final class Group implements Node {
        private final String text;
        private final Node inner;

        Group(String text, Node inner) {
            this.text = text;
            this.inner = inner;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            return inner.eval(scope);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Property implements Node {
        private final String text;
        private final Node target;
        private final String name;
        private final boolean safe;

        Property(String text, Node target, String name, boolean safe) {
            this.text = text;
            this.target = target;
            this.name = name;
            this.safe = safe;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            Object value = target.eval(scope);
            if (value instanceof Value) {
                value = Values.unwrapReference((Value) value);
            }
            if (value == null && safe) {
                return null;
            }
            if (value instanceof ArrayReference && name.equals("length")) {
                return (long) ((ArrayReference) value).length();
            }
            if (value != null && !(value instanceof Value)) {
                throw new PathEvaluator.Unsupported(
                        "cannot read " + name + " of " + typeName(value) + " " + render(value));
            }
            return PathEvaluator.step((Value) value, name, target.toString());
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Index implements Node {
        private final String text;
        private final Node target;
        private final Node key;

        Index(String text, Node target, Node key) {
            this.text = text;
            this.target = target;
            this.key = key;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            Object value = target.eval(scope);
            if (value instanceof Value) {
                value = Values.unwrapReference((Value) value);
            }
            if (value == null) {
                throw new PathEvaluator.Unsupported(target + " is null");
            }
            if (!(value instanceof Value)) {
                throw new PathEvaluator.Unsupported(target + " cannot be indexed here");
            }
            Object rawKey = key.eval(scope);
            if (rawKey instanceof Value) {
                rawKey = Values.unwrapReference((Value) rawKey);
            }
            Object k = plain(rawKey);
            if (isMap(value) && k != null && !(k instanceof String || k instanceof Character)) {
                return lookUp((ObjectReference) value, rawKey instanceof ObjectReference ? rawKey : k);
            }
            String accessor;
            if (k instanceof Long) {
                long index = (Long) k;
                if (index < 0) {
                    index += size(value, target.toString());
                }
                accessor = "[" + index + "]";
            } else if (k instanceof String || k instanceof Character) {
                String s = String.valueOf(k);
                char quote = s.indexOf('\'') >= 0 ? '"' : '\'';
                accessor = "[" + quote + s + quote + "]";
            } else {
                throw new PathEvaluator.Unsupported("cannot index " + target + " with " + key);
            }
            return PathEvaluator.step((Value) value, accessor, target.toString());
        }

        private static boolean isMap(Object value) {
            return value instanceof ObjectReference && !(value instanceof ArrayReference)
                    && MapReader.tableOf((ObjectReference) value) != null;
        }

        /**
         * {@code map[key]} for a key that is not a string: what {@code get} returns,
         * so a key that is not there is null, as in Groovy. Only for keys whose
         * equals is known without running it (enum, box, string, int literal).
         */
        private Object lookUp(ObjectReference map, Object lookupKey) throws PathEvaluator.Unsupported {
            if (!MapReader.comparableKey(lookupKey)) {
                String type = lookupKey instanceof Value
                        ? ((Value) lookupKey).type().name() : typeName(lookupKey);
                throw new PathEvaluator.Unsupported("looking up " + target + " by a " + type
                        + " key needs that key's equals() and hashCode(), which would run code"
                        + " in the application", true);
            }
            MapReader.Lookup found = MapReader.getByKey(map, lookupKey);
            return found.found ? found.value : null;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class ReadCall implements Node {
        private final String text;
        private final Node target;
        private final String name;
        private final boolean safe;

        ReadCall(String text, Node target, String name, boolean safe) {
            this.text = text;
            this.target = target;
            this.name = name;
            this.safe = safe;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            Object raw = target.eval(scope);
            Object value = plain(raw);
            if (value == null) {
                if (safe) {
                    return null;
                }
                throw new PathEvaluator.Unsupported(target + " is null");
            }
            boolean string = value instanceof String;
            if (name.equals("length") && !string) {
                // length() is String's; arrays have a length field, not a method.
                throw calls(text);
            }
            if (name.equals("isEmpty") && value instanceof ArrayReference) {
                throw calls(text);
            }
            if (!string && !(value instanceof ArrayReference) && !isCollection(value)) {
                throw calls(text);
            }
            long size = size(value, target.toString());
            return name.equals("isEmpty") ? (Object) (size == 0) : (Object) size;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Not implements Node {
        private final String text;
        private final Node operand;

        Not(String text, Node operand) {
            this.text = text;
            this.operand = operand;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            return !truth(plain(operand.eval(scope)));
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Sign implements Node {
        private final String text;
        private final String op;
        private final Node operand;

        Sign(String text, String op, Node operand) {
            this.text = text;
            this.op = op;
            this.operand = operand;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            Object value = plain(operand.eval(scope));
            if (!isNumber(value)) {
                throw new PathEvaluator.Unsupported("cannot apply " + op + " to " + operand);
            }
            if (op.equals("+")) {
                return value;
            }
            if (value instanceof Long) {
                return -(Long) value;
            }
            if (value instanceof BigDecimal) {
                return ((BigDecimal) value).negate();
            }
            return -(Double) value;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Logic implements Node {
        private final String text;
        private final boolean and;
        private final Node left;
        private final Node right;

        Logic(String text, boolean and, Node left, Node right) {
            this.text = text;
            this.and = and;
            this.left = left;
            this.right = right;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            boolean first = truth(plain(left.eval(scope)));
            // Short-circuit, as Groovy does: "a != null && a.b > 0" must not read a.b.
            if (and ? !first : first) {
                return first;
            }
            return truth(plain(right.eval(scope)));
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Ternary implements Node {
        private final String text;
        private final Node condition;
        private final Node yes;
        private final Node no;

        Ternary(String text, Node condition, Node yes, Node no) {
            this.text = text;
            this.condition = condition;
            this.yes = yes;
            this.no = no;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            return truth(plain(condition.eval(scope))) ? yes.eval(scope) : no.eval(scope);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Elvis implements Node {
        private final String text;
        private final Node value;
        private final Node fallback;

        Elvis(String text, Node value, Node fallback) {
            this.text = text;
            this.value = value;
            this.fallback = fallback;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            Object v = value.eval(scope);
            return truth(plain(v)) ? v : fallback.eval(scope);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Compare implements Node {
        private final String text;
        private final String op;
        private final Node left;
        private final Node right;

        Compare(String text, String op, Node left, Node right) {
            this.text = text;
            this.op = op;
            this.left = left;
            this.right = right;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            Object a = plain(left.eval(scope));
            Object b = plain(right.eval(scope));
            if (op.equals("==") || op.equals("!=")) {
                boolean equal = equal(a, b);
                return op.equals("==") == equal;
            }
            int order = order(a, b);
            switch (op) {
                case "<": return order < 0;
                case "<=": return order <= 0;
                case ">": return order > 0;
                default: return order >= 0;
            }
        }

        private boolean equal(Object a, Object b) throws PathEvaluator.Unsupported {
            if (a == null || b == null) {
                return a == b;
            }
            if (isNumber(a) && isNumber(b)) {
                return compareNumbers(a, b) == 0;
            }
            if (a instanceof Character || b instanceof Character) {
                return String.valueOf(a).equals(String.valueOf(b))
                        && (isText(a) && isText(b));
            }
            if (a instanceof Value || b instanceof Value) {
                // The same object is equal to itself whatever its equals() does.
                // Anything else is equals() in the application, which is code.
                if (a.equals(b)) {
                    return true;
                }
                throw new PathEvaluator.Unsupported("cannot compare " + left + " with " + right
                        + " here: it would run equals() in the application");
            }
            return a.equals(b);
        }

        private int order(Object a, Object b) throws PathEvaluator.Unsupported {
            if (a == null || b == null) {
                // Groovy orders null before everything.
                return a == b ? 0 : (a == null ? -1 : 1);
            }
            if (isNumber(a) && isNumber(b)) {
                return compareNumbers(a, b);
            }
            if (isText(a) && isText(b)) {
                return String.valueOf(a).compareTo(String.valueOf(b));
            }
            throw new PathEvaluator.Unsupported("cannot compare " + left + " with " + right
                    + " here: it would run compareTo() in the application");
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class Arithmetic implements Node {
        private final String text;
        private final String op;
        private final Node left;
        private final Node right;

        Arithmetic(String text, String op, Node left, Node right) {
            this.text = text;
            this.op = op;
            this.left = left;
            this.right = right;
        }

        @Override
        public Object eval(Scope scope) throws PathEvaluator.Unsupported {
            Object a = plain(left.eval(scope));
            Object b = plain(right.eval(scope));
            if (op.equals("+") && (a instanceof String || b instanceof String)) {
                return asText(a, left) + asText(b, right);
            }
            if (!isNumber(a) || !isNumber(b)) {
                throw new PathEvaluator.Unsupported("cannot " + verb() + " " + left + " and " + right
                        + " here: " + (a instanceof Value || b instanceof Value
                                ? "it would run code in the application"
                                : "they are not both numbers"));
            }
            if (a instanceof Double || b instanceof Double) {
                double x = ((Number) a).doubleValue();
                double y = ((Number) b).doubleValue();
                switch (op) {
                    case "+": return x + y;
                    case "-": return x - y;
                    case "*": return x * y;
                    case "/": return x / y;
                    default: return x % y;
                }
            }
            if (a instanceof Long && b instanceof Long && !op.equals("/")) {
                long x = (Long) a;
                long y = (Long) b;
                switch (op) {
                    case "+": return x + y;
                    case "-": return x - y;
                    case "*": return x * y;
                    default:
                        if (y == 0) {
                            throw new PathEvaluator.Unsupported("division by zero in " + text);
                        }
                        return x % y;
                }
            }
            BigDecimal x = decimal(a);
            BigDecimal y = decimal(b);
            switch (op) {
                case "+": return x.add(y);
                case "-": return x.subtract(y);
                case "*": return x.multiply(y);
                case "/": return divide(x, y);
                default:
                    throw new PathEvaluator.Unsupported("% needs whole numbers: " + text);
            }
        }

        /** Groovy's integer and decimal division: exact if it can be, else 10 places. */
        private BigDecimal divide(BigDecimal x, BigDecimal y) throws PathEvaluator.Unsupported {
            if (y.signum() == 0) {
                throw new PathEvaluator.Unsupported("division by zero in " + text);
            }
            BigDecimal q;
            try {
                q = x.divide(y);
            } catch (ArithmeticException nonTerminating) {
                q = x.divide(y, 10, RoundingMode.HALF_UP);
            }
            q = q.stripTrailingZeros();
            return q.scale() < 0 ? q.setScale(0) : q;
        }

        private String verb() {
            switch (op) {
                case "+": return "add";
                case "-": return "subtract";
                case "*": return "multiply";
                case "/": return "divide";
                default: return "take the remainder of";
            }
        }

        @Override
        public String toString() {
            return text;
        }
    }

    // --------------------------------------------------------------- values

    /**
     * A JDI value as a Java value where one exists: boxes and primitives become
     * numbers, booleans and characters, a String its text. Objects stay JDI
     * references. Boxes are read through their {@code value} field, never by
     * calling {@code intValue()}.
     */
    static Object plain(Object raw) {
        if (!(raw instanceof Value)) {
            return raw;
        }
        Value value = Values.unwrapReference((Value) raw);
        if (value == null) {
            return null;
        }
        if (value instanceof StringReference) {
            return ((StringReference) value).value();
        }
        if (value instanceof BooleanValue) {
            return ((BooleanValue) value).value();
        }
        if (value instanceof CharValue) {
            return ((CharValue) value).value();
        }
        if (value instanceof IntegerValue) {
            return (long) ((IntegerValue) value).value();
        }
        if (value instanceof LongValue) {
            return ((LongValue) value).value();
        }
        if (value instanceof ShortValue) {
            return (long) ((ShortValue) value).value();
        }
        if (value instanceof ByteValue) {
            return (long) ((ByteValue) value).value();
        }
        if (value instanceof DoubleValue) {
            return ((DoubleValue) value).value();
        }
        if (value instanceof FloatValue) {
            return (double) ((FloatValue) value).value();
        }
        if (value instanceof ObjectReference && !(value instanceof ArrayReference)) {
            ObjectReference object = (ObjectReference) value;
            Value boxed = Values.boxedValue(object);
            if (boxed != null) {
                return plain(boxed);
            }
            BigDecimal decimal = Values.bigDecimal(object);
            if (decimal != null) {
                return decimal;
            }
            java.math.BigInteger whole = Values.bigInteger(object);
            if (whole != null) {
                return new BigDecimal(whole);
            }
        }
        return value;
    }

    private static boolean isNumber(Object value) {
        return value instanceof Long || value instanceof BigDecimal || value instanceof Double;
    }

    private static boolean isText(Object value) {
        return value instanceof String || value instanceof Character;
    }

    private static BigDecimal decimal(Object number) {
        if (number instanceof BigDecimal) {
            return (BigDecimal) number;
        }
        return BigDecimal.valueOf((Long) number);
    }

    private static int compareNumbers(Object a, Object b) {
        if (a instanceof Double || b instanceof Double) {
            return Double.compare(((Number) a).doubleValue(), ((Number) b).doubleValue());
        }
        return decimal(a).compareTo(decimal(b));
    }

    private static String asText(Object value, Node from) throws PathEvaluator.Unsupported {
        if (value instanceof Value) {
            throw new PathEvaluator.Unsupported("cannot add " + from
                    + " to a string here: it would run toString() in the application");
        }
        return text(value);
    }

    /** Groovy truth, for values this side can judge without calling asBoolean(). */
    static boolean truth(Object value) throws PathEvaluator.Unsupported {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Long) {
            return (Long) value != 0;
        }
        if (value instanceof BigDecimal) {
            return ((BigDecimal) value).signum() != 0;
        }
        if (value instanceof Double) {
            return (Double) value != 0;
        }
        if (value instanceof String) {
            return !((String) value).isEmpty();
        }
        if (value instanceof Character) {
            return (Character) value != 0;
        }
        if (value instanceof ArrayReference) {
            return ((ArrayReference) value).length() > 0;
        }
        if (isCollection(value)) {
            return size(value, "it") > 0;
        }
        // An ordinary object is true unless its class overrides asBoolean(), which
        // application classes almost never do and which cannot be seen without
        // running it.
        return true;
    }

    /** A java.util collection or map, or anything implementing Collection or Map. */
    private static boolean isCollection(Object value) {
        if (!(value instanceof ObjectReference) || value instanceof ArrayReference
                || value instanceof StringReference) {
            return false;
        }
        ReferenceType type = ((ObjectReference) value).referenceType();
        String name = type.name();
        if (name.startsWith("java.util.") && (type.fieldByName("size") != null
                || type.fieldByName("map") != null || type.fieldByName("table") != null)) {
            return true;
        }
        if (type instanceof ClassType) {
            for (InterfaceType implemented : ((ClassType) type).allInterfaces()) {
                String n = implemented.name();
                if (n.equals("java.util.Collection") || n.equals("java.util.Map")) {
                    return true;
                }
            }
        }
        return MapReader.tableOf((ObjectReference) value) != null;
    }

    /** The number of elements, read from fields: a size field, a backing map, or a hash table. */
    static long size(Object value, String what) throws PathEvaluator.Unsupported {
        if (value instanceof String) {
            return ((String) value).length();
        }
        if (value instanceof ArrayReference) {
            return ((ArrayReference) value).length();
        }
        if (value instanceof ObjectReference) {
            ObjectReference object = (ObjectReference) value;
            try {
                Field size = object.referenceType().fieldByName("size");
                if (size != null) {
                    Value n = object.getValue(size);
                    if (n instanceof IntegerValue) {
                        return ((IntegerValue) n).value();
                    }
                }
                // HashSet and LinkedHashSet keep their elements as a HashMap's keys.
                Field map = object.referenceType().fieldByName("map");
                if (map != null && object.getValue(map) instanceof ObjectReference) {
                    return size(object.getValue(map), what);
                }
                ArrayReference table = MapReader.tableOf(object);
                if (table != null) {
                    return countNodes(table);
                }
            } catch (PathEvaluator.Unsupported e) {
                throw e;
            } catch (Exception e) {
                // fall through to the refusal
            }
        }
        throw new PathEvaluator.Unsupported("cannot tell the size of " + what
                + " here: it would run size() in the application");
    }

    private static long countNodes(ArrayReference table) {
        long count = 0;
        for (Value slot : table.getValues()) {
            ObjectReference node = slot instanceof ObjectReference ? (ObjectReference) slot : null;
            int guard = 0;
            while (node != null && guard++ < 1_000_000) {
                count++;
                Field next = node.referenceType().fieldByName("next");
                Value following = next == null ? null : node.getValue(next);
                node = following instanceof ObjectReference ? (ObjectReference) following : null;
            }
        }
        return count;
    }
}
