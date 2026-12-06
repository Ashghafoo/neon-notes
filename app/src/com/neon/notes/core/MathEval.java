package com.neon.notes.core;

import java.util.Locale;

/**
 * Always-on math engine used for typed text and recognised handwriting.
 * Supports + - * / x ÷ ^ ( ) % ! sqrt √ cbrt, constants (pi, e), common functions and implicit multiplication.
 */
public final class MathEval {
    public static final class MathException extends RuntimeException { MathException(String m) { super(m); } }

    private final String src;
    private final boolean degrees;
    private int pos;

    private MathEval(String s, boolean degrees) { this.src = normalize(s); this.degrees = degrees; }

    /** Returns the numeric value or throws MathException. */
    public static double evaluate(String expr, boolean degrees) {
        MathEval m = new MathEval(expr, degrees);
        if (m.src.isEmpty()) throw new MathException("empty");
        double v = m.parseExpr();
        m.skip();
        if (m.pos != m.src.length()) throw new MathException("unexpected '" + m.src.charAt(m.pos) + "'");
        if (Double.isNaN(v) || Double.isInfinite(v)) throw new MathException("undefined");
        return v;
    }

    /** True when the text is an evaluable expression that actually contains an operation (not just a number). */
    public static boolean isCalculation(String expr) {
        String s = normalize(expr);
        if (s.isEmpty()) return false;
        boolean op = false;
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            if ("+*/^%!(".indexOf(c) >= 0 || (c == '-' && k > 0) || Character.isLetter(c)) { op = true; break; }
        }
        if (!op) return false;
        try { evaluate(expr, false); return true; } catch (RuntimeException e) { return false; }
    }

    /** Formats a result with up to {@code digits} significant digits, no trailing zeros. */
    public static String format(double v, int digits) {
        if (v == 0) return "0";
        if (Math.abs(v - Math.rint(v)) < 1e-9 * Math.max(1, Math.abs(v)) && Math.abs(v) < 1e15) return Long.toString(Math.round(v));
        double a = Math.abs(v);
        if (a >= 1e15 || a < 1e-6) {
            String t = String.format(Locale.US, "%." + (digits - 1) + "e", v);
            int e = t.indexOf('e');
            String mant = trim(t.substring(0, e));
            int ex = Integer.parseInt(t.substring(e + 1));
            return mant + "e" + ex;
        }
        int intDigits = a >= 1 ? (int) Math.floor(Math.log10(a)) + 1 : 0;
        int dec = Math.max(0, Math.min(12, digits - intDigits));
        if (a < 1) dec = Math.min(12, digits + (int) Math.ceil(-Math.log10(a)) - 1);
        return trim(String.format(Locale.US, "%." + dec + "f", v));
    }

    private static String trim(String t) {
        if (t.indexOf('.') < 0) return t;
        int e = t.length();
        while (e > 0 && t.charAt(e - 1) == '0') e--;
        if (e > 0 && t.charAt(e - 1) == '.') e--;
        return t.substring(0, e);
    }

    public static String normalize(String s) {
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '×': case '✕': case '·': case '⋅': case '∙': b.append('*'); break;
                case '÷': case '∕': case '⁄': b.append('/'); break;
                case '−': case '–': case '—': b.append('-'); break;
                case 'π': b.append("pi"); break;
                case '√': b.append("sqrt"); break;
                case '∛': b.append("cbrt"); break;
                case '²': b.append("^2"); break;
                case '³': b.append("^3"); break;
                case '⁴': b.append("^4"); break;
                case '°': b.append("deg"); break;
                case '[': case '{': b.append('('); break;
                case ']': case '}': b.append(')'); break;
                case ',': b.append(c); break;
                case '=': break;
                default: if (!Character.isWhitespace(c)) b.append(Character.toLowerCase(c));
            }
        }
        String r = b.toString();
        return r.replace("**", "^");
    }

    private void skip() { }

    private double parseExpr() {
        double v = parseTerm();
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '+') { pos++; v += parseTerm(); }
            else if (c == '-') { pos++; v -= parseTerm(); }
            else break;
        }
        return v;
    }

    private double parseTerm() {
        double v = parseUnary();
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '*') { pos++; v *= parseUnary(); }
            else if (c == '/') {
                pos++;
                double d = parseUnary();
                if (d == 0) throw new MathException("division by zero");
                v /= d;
            } else if (startsOperand(c)) { v *= parsePower(); } // implicit multiplication: 2(3+4), 2pi, 3sqrt(4)
            else break;
        }
        return v;
    }

    private boolean startsOperand(char c) { return c == '(' || Character.isLetter(c) || Character.isDigit(c) || c == '.'; }

    private double parseUnary() {
        if (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '-') { pos++; return -parseUnary(); }
            if (c == '+') { pos++; return parseUnary(); }
        }
        return parsePower();
    }

    private double parsePower() {
        double base = parsePostfix();
        if (pos < src.length() && src.charAt(pos) == '^') {
            pos++;
            double ex = parseUnaryPower();
            return Math.pow(base, ex);
        }
        return base;
    }

    private double parseUnaryPower() {
        if (pos < src.length() && src.charAt(pos) == '-') { pos++; return -parseUnaryPower(); }
        if (pos < src.length() && src.charAt(pos) == '+') { pos++; return parseUnaryPower(); }
        return parsePower();
    }

    private double parsePostfix() {
        double v = parseAtom();
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '%') { pos++; v /= 100.0; }
            else if (c == '!') {
                pos++;
                if (v < 0 || v != Math.rint(v) || v > 170) throw new MathException("factorial");
                double f = 1;
                for (int k = 2; k <= (int) v; k++) f *= k;
                v = f;
            } else if (src.startsWith("deg", pos)) { pos += 3; v = Math.toRadians(v); }
            else break;
        }
        return v;
    }

    private double parseAtom() {
        if (pos >= src.length()) throw new MathException("incomplete");
        char c = src.charAt(pos);
        if (c == '(') {
            pos++;
            double v = parseExpr();
            if (pos < src.length() && src.charAt(pos) == ')') pos++; // tolerate a missing close paren
            return v;
        }
        if (Character.isDigit(c) || c == '.') {
            int st = pos;
            while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '.')) pos++;
            if (pos < src.length() && src.charAt(pos) == 'e' && pos + 1 < src.length()
                    && (Character.isDigit(src.charAt(pos + 1)) || ((src.charAt(pos + 1) == '-' || src.charAt(pos + 1) == '+') && pos + 2 < src.length() && Character.isDigit(src.charAt(pos + 2))))) {
                pos += 2;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            }
            try { return Double.parseDouble(src.substring(st, pos)); } catch (NumberFormatException e) { throw new MathException("number"); }
        }
        if (Character.isLetter(c)) {
            int st = pos;
            while (pos < src.length() && Character.isLetter(src.charAt(pos))) pos++;
            String name = src.substring(st, pos);
            // "degrees" suffix glued to letters (e.g. 30deg) is handled in parsePostfix
            if (name.endsWith("deg") && name.length() > 3) { pos -= 3; name = name.substring(0, name.length() - 3); }
            switch (name) {
                case "pi": return Math.PI;
                case "e": return Math.E;
                case "tau": return 2 * Math.PI;
                default: break;
            }
            double arg;
            if (pos < src.length() && src.charAt(pos) == '(') arg = parseAtom();
            else arg = parsePowerNoImplicit();
            return fn(name, arg);
        }
        throw new MathException("unexpected '" + c + "'");
    }

    private double parsePowerNoImplicit() {
        if (pos < src.length() && src.charAt(pos) == '-') { pos++; return -parsePowerNoImplicit(); }
        return parsePower();
    }

    private double trig(double x) { return degrees ? Math.toRadians(x) : x; }

    private double fn(String n, double x) {
        switch (n) {
            case "sqrt": if (x < 0) throw new MathException("sqrt"); return Math.sqrt(x);
            case "cbrt": return Math.cbrt(x);
            case "sin": return clean(Math.sin(trig(x)));
            case "cos": return clean(Math.cos(trig(x)));
            case "tan": return clean(Math.tan(trig(x)));
            case "asin": return degrees ? Math.toDegrees(Math.asin(x)) : Math.asin(x);
            case "acos": return degrees ? Math.toDegrees(Math.acos(x)) : Math.acos(x);
            case "atan": return degrees ? Math.toDegrees(Math.atan(x)) : Math.atan(x);
            case "ln": return Math.log(x);
            case "log": return Math.log10(x);
            case "lg": return Math.log10(x);
            case "exp": return Math.exp(x);
            case "abs": return Math.abs(x);
            case "floor": return Math.floor(x);
            case "ceil": return Math.ceil(x);
            case "round": return Math.rint(x);
            default: throw new MathException("unknown function " + n);
        }
    }

    private static double clean(double v) { return Math.abs(v) < 1e-12 ? 0 : v; }
}
