package com.tidechat.app;

/**
 * Compiles a small math expression once, then evaluates it quickly for many values of x.
 *
 * <p>Supported syntax: numbers ({@code 1.5}, {@code 1e-3}, {@code .5}), the variable {@code x},
 * the operators {@code + - * / ^} ({@code ^} is right associative and binds tighter than a unary
 * minus, so {@code -x^2} means {@code -(x^2)}), parentheses, and implicit multiplication
 * ({@code 2x}, {@code 3sin(x)}, {@code 2(x+1)}, {@code x(x+1)}, {@code 2pi}).</p>
 *
 * <p>Functions: {@code sin cos tan asin acos atan sinh cosh tanh sqrt cbrt abs ln log log10 log2
 * exp floor ceil round sign min max pow atan2 mod}. Constants: {@code pi e tau}. Angles are in
 * radians. {@code log} is the natural logarithm (same as {@code ln}), {@code log10}/{@code log2}
 * are the base 10 / base 2 logarithms.</p>
 *
 * <p>Instances are immutable and safe to use from several sampling loops; {@link #eval(double)}
 * returns {@code NaN} / {@code Infinity} untouched so the caller can decide where a curve breaks.
 * Compilation of an invalid expression returns {@code null} (never throws).</p>
 */
public final class ExprEvaluator {

    private static final int ADD = 1;
    private static final int SUB = 2;
    private static final int MUL = 3;
    private static final int DIV = 4;
    private static final int POW = 5;

    private static final int F_SIN = 1;
    private static final int F_COS = 2;
    private static final int F_TAN = 3;
    private static final int F_ASIN = 4;
    private static final int F_ACOS = 5;
    private static final int F_ATAN = 6;
    private static final int F_SINH = 7;
    private static final int F_COSH = 8;
    private static final int F_TANH = 9;
    private static final int F_SQRT = 10;
    private static final int F_CBRT = 11;
    private static final int F_ABS = 12;
    private static final int F_LN = 13;
    private static final int F_LOG10 = 14;
    private static final int F_LOG2 = 15;
    private static final int F_EXP = 16;
    private static final int F_FLOOR = 17;
    private static final int F_CEIL = 18;
    private static final int F_ROUND = 19;
    private static final int F_SIGN = 20;
    private static final int F_MIN = 21;
    private static final int F_MAX = 22;
    private static final int F_POW = 23;
    private static final int F_ATAN2 = 24;
    private static final int F_MOD = 25;

    private final Node root;
    private final boolean constant;

    private ExprEvaluator(Node root, boolean constant) {
        this.root = root;
        this.constant = constant;
    }

    /**
     * Compiles the expression.
     *
     * @param expr source text, for example {@code "sin(x)/x"}
     * @return a reusable evaluator, or {@code null} when the text cannot be parsed
     */
    public static ExprEvaluator compile(String expr) {
        if (expr == null) return null;
        String src = expr.trim();
        if (src.isEmpty() || src.length() > 4000) return null;
        try {
            Parser parser = new Parser(src);
            Node node = parser.parseExpression();
            parser.skipSpaces();
            if (!parser.atEnd() || node == null) return null;
            return new ExprEvaluator(node, !parser.usedVariable);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Evaluates the expression. NaN and infinities are returned unchanged.
     *
     * @param x value of the variable {@code x}
     */
    public double eval(double x) {
        try {
            return root.eval(x);
        } catch (RuntimeException ex) {
            return Double.NaN;
        }
    }

    /** True when the expression does not reference {@code x}. */
    public boolean isConstant() {
        return constant;
    }

    // ---------------------------------------------------------------- nodes

    private interface Node {
        double eval(double x);
    }

    private static final class Num implements Node {
        private final double v;

        Num(double v) {
            this.v = v;
        }

        @Override
        public double eval(double x) {
            return v;
        }
    }

    private static final class Var implements Node {
        @Override
        public double eval(double x) {
            return x;
        }
    }

    private static final class Neg implements Node {
        private final Node a;

        Neg(Node a) {
            this.a = a;
        }

        @Override
        public double eval(double x) {
            return -a.eval(x);
        }
    }

    private static final class Bin implements Node {
        private final int op;
        private final Node a;
        private final Node b;

        Bin(int op, Node a, Node b) {
            this.op = op;
            this.a = a;
            this.b = b;
        }

        @Override
        public double eval(double x) {
            double u = a.eval(x);
            double v = b.eval(x);
            switch (op) {
                case ADD:
                    return u + v;
                case SUB:
                    return u - v;
                case MUL:
                    return u * v;
                case DIV:
                    return u / v;
                case POW:
                    return Math.pow(u, v);
                default:
                    return Double.NaN;
            }
        }
    }

    private static final class Call implements Node {
        private final int fn;
        private final Node[] args;

        Call(int fn, Node[] args) {
            this.fn = fn;
            this.args = args;
        }

        @Override
        public double eval(double x) {
            int n = args.length;
            double a = n > 0 ? args[0].eval(x) : Double.NaN;
            switch (fn) {
                case F_SIN:
                    return Math.sin(a);
                case F_COS:
                    return Math.cos(a);
                case F_TAN:
                    return Math.tan(a);
                case F_ASIN:
                    return Math.asin(a);
                case F_ACOS:
                    return Math.acos(a);
                case F_ATAN:
                    return Math.atan(a);
                case F_SINH:
                    return Math.sinh(a);
                case F_COSH:
                    return Math.cosh(a);
                case F_TANH:
                    return Math.tanh(a);
                case F_SQRT:
                    return Math.sqrt(a);
                case F_CBRT:
                    return Math.cbrt(a);
                case F_ABS:
                    return Math.abs(a);
                case F_LN:
                    return Math.log(a);
                case F_LOG10:
                    return Math.log10(a);
                case F_LOG2:
                    return Math.log(a) / 0.6931471805599453;
                case F_EXP:
                    return Math.exp(a);
                case F_FLOOR:
                    return Math.floor(a);
                case F_CEIL:
                    return Math.ceil(a);
                case F_ROUND:
                    if (!Double.isFinite(a)) return a;
                    return Math.round(a);
                case F_SIGN:
                    return Math.signum(a);
                case F_MIN: {
                    double m = a;
                    for (int i = 1; i < n; i++) {
                        double v = args[i].eval(x);
                        if (v < m) m = v;
                    }
                    return m;
                }
                case F_MAX: {
                    double m = a;
                    for (int i = 1; i < n; i++) {
                        double v = args[i].eval(x);
                        if (v > m) m = v;
                    }
                    return m;
                }
                case F_POW:
                    return n > 1 ? Math.pow(a, args[1].eval(x)) : a;
                case F_ATAN2:
                    return n > 1 ? Math.atan2(a, args[1].eval(x)) : a;
                case F_MOD: {
                    if (n < 2) return Double.NaN;
                    double b = args[1].eval(x);
                    if (b == 0) return Double.NaN;
                    return a - b * Math.floor(a / b);
                }
                default:
                    return Double.NaN;
            }
        }
    }

    // -------------------------------------------------------------- parser

    private static final class Parser {
        private final String s;
        private int pos;
        private int depth;
        boolean usedVariable;

        Parser(String s) {
            this.s = s;
        }

        boolean atEnd() {
            return pos >= s.length();
        }

        void skipSpaces() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        private char peek() {
            return pos < s.length() ? s.charAt(pos) : '\0';
        }

        Node parseExpression() {
            depth++;
            if (depth > 100) {
                depth--;
                throw new IllegalArgumentException("expression too deep");
            }
            try {
                Node node = parseTerm();
                while (true) {
                    skipSpaces();
                    char c = peek();
                    if (c == '+') {
                        pos++;
                        node = new Bin(ADD, node, parseTerm());
                    } else if (c == '-') {
                        pos++;
                        node = new Bin(SUB, node, parseTerm());
                    } else {
                        return node;
                    }
                }
            } finally {
                depth--;
            }
        }

        private Node parseTerm() {
            Node node = parseUnary();
            while (true) {
                skipSpaces();
                char c = peek();
                if (c == '*') {
                    pos++;
                    node = new Bin(MUL, node, parseUnary());
                } else if (c == '/') {
                    pos++;
                    node = new Bin(DIV, node, parseUnary());
                } else if (startsFactor()) {
                    node = new Bin(MUL, node, parseUnary());
                } else {
                    return node;
                }
            }
        }

        private boolean startsFactor() {
            if (pos >= s.length()) return false;
            char c = s.charAt(pos);
            return c == '(' || c == '.' || Character.isDigit(c) || Character.isLetter(c);
        }

        private Node parseUnary() {
            skipSpaces();
            char c = peek();
            if (c == '-') {
                pos++;
                return new Neg(parseUnary());
            }
            if (c == '+') {
                pos++;
                return parseUnary();
            }
            return parsePower();
        }

        private Node parsePower() {
            Node base = parsePrimary();
            skipSpaces();
            if (peek() == '^') {
                pos++;
                return new Bin(POW, base, parseUnary());
            }
            return base;
        }

        private Node parsePrimary() {
            skipSpaces();
            char c = peek();
            if (c == '(') {
                pos++;
                Node inner = parseExpression();
                skipSpaces();
                if (peek() != ')') throw new IllegalArgumentException("expected )");
                pos++;
                return inner;
            }
            if (Character.isDigit(c) || c == '.') return new Num(parseNumber());
            if (Character.isLetter(c)) return parseIdentifier();
            throw new IllegalArgumentException("unexpected character");
        }

        private Node parseIdentifier() {
            int start = pos;
            while (pos < s.length() && Character.isLetter(s.charAt(pos))) pos++;
            int lettersEnd = pos;
            // Some function names carry digits (log2, log10, atan2); only swallow them when the
            // whole token is a known function, so "x2" still means x * 2.
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            String name = s.substring(start, pos).toLowerCase(java.util.Locale.US);
            int fn = functionId(name);
            if (fn == 0 && pos != lettersEnd) {
                pos = lettersEnd;
                name = s.substring(start, lettersEnd).toLowerCase(java.util.Locale.US);
                fn = functionId(name);
            }
            skipSpaces();
            if (fn != 0) {
                if (peek() != '(') throw new IllegalArgumentException("expected ( after " + name);
                pos++;
                Node[] args = parseArguments(name);
                if (!validArity(fn, args.length)) {
                    throw new IllegalArgumentException("wrong argument count for " + name);
                }
                return new Call(fn, args);
            }
            if (name.equals("x")) {
                usedVariable = true;
                return new Var();
            }
            double cv = constantValue(name);
            if (!Double.isNaN(cv)) return new Num(cv);
            throw new IllegalArgumentException("unknown name " + name);
        }

        private Node[] parseArguments(String fn) {
            java.util.ArrayList<Node> list = new java.util.ArrayList<>();
            skipSpaces();
            if (peek() == ')') throw new IllegalArgumentException("empty argument list");
            while (true) {
                list.add(parseExpression());
                skipSpaces();
                char c = peek();
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == ')') {
                    pos++;
                    break;
                }
                throw new IllegalArgumentException("expected , or )");
            }
            Node[] args = new Node[list.size()];
            for (int i = 0; i < args.length; i++) args[i] = list.get(i);
            return args;
        }

        private double parseNumber() {
            int start = pos;
            boolean dot = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (Character.isDigit(c)) {
                    pos++;
                } else if (c == '.' && !dot) {
                    dot = true;
                    pos++;
                } else {
                    break;
                }
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                int save = pos;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                int digits = pos;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
                if (pos == digits) pos = save;
            }
            if (pos == start) throw new IllegalArgumentException("number expected");
            try {
                return Double.parseDouble(s.substring(start, pos));
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("bad number");
            }
        }
    }

    private static boolean validArity(int fn, int n) {
        if (fn == F_MIN || fn == F_MAX) return n >= 1;
        if (fn == F_POW || fn == F_ATAN2 || fn == F_MOD) return n == 2;
        return n == 1;
    }

    private static int functionId(String name) {
        switch (name) {
            case "sin":
                return F_SIN;
            case "cos":
                return F_COS;
            case "tan":
                return F_TAN;
            case "asin":
                return F_ASIN;
            case "acos":
                return F_ACOS;
            case "atan":
                return F_ATAN;
            case "sinh":
                return F_SINH;
            case "cosh":
                return F_COSH;
            case "tanh":
                return F_TANH;
            case "sqrt":
                return F_SQRT;
            case "cbrt":
                return F_CBRT;
            case "abs":
                return F_ABS;
            case "ln":
                return F_LN;
            case "log":
                return F_LN;
            case "log10":
                return F_LOG10;
            case "log2":
                return F_LOG2;
            case "exp":
                return F_EXP;
            case "floor":
                return F_FLOOR;
            case "ceil":
                return F_CEIL;
            case "round":
                return F_ROUND;
            case "sign":
                return F_SIGN;
            case "min":
                return F_MIN;
            case "max":
                return F_MAX;
            case "pow":
                return F_POW;
            case "atan2":
                return F_ATAN2;
            case "mod":
                return F_MOD;
            default:
                return 0;
        }
    }

    private static double constantValue(String name) {
        switch (name) {
            case "pi":
                return Math.PI;
            case "e":
                return Math.E;
            case "tau":
                return Math.PI * 2.0;
            default:
                return Double.NaN;
        }
    }
}