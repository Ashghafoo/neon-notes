package com.neon.notes.core;

/** Always-on math for typed text: finds "expression =" at the end of a line and proposes the result. */
public final class TypedMath {
    private TypedMath() { }

    public static final class Action {
        public int start, end;      // range in the line to replace (relative to the line)
        public String insert;       // replacement text (may be empty = delete)
        public int markStart, markEnd; // range of the result text after replacement (relative to line), -1 if none
        public String expr;
    }

    private static final String[] WORDS = {"asin", "acos", "atan", "sqrt", "cbrt", "floor", "ceil", "round", "sin", "cos", "tan", "log", "exp", "abs", "tau", "deg", "ln", "lg", "pi"};

    /** Extracts the calculable expression that ends right before index {@code end} of {@code s}. */
    public static String extract(String s, int end) {
        int i = end;
        while (i > 0) {
            char c = s.charAt(i - 1);
            if (Character.isDigit(c) || ".+-*/^()%!×÷−–·π√²³°".indexOf(c) >= 0 || c == ' ' || c == ' ' || c == ',') { i--; continue; }
            if (c == 'x' || c == 'X') {
                int j = i - 1;
                int b = j - 1;
                while (b >= 0 && s.charAt(b) == ' ') b--;
                boolean left = b >= 0 && (Character.isDigit(s.charAt(b)) || s.charAt(b) == ')');
                int a = j + 1;
                while (a < s.length() && s.charAt(a) == ' ') a++;
                boolean right = a < end && (Character.isDigit(s.charAt(a)) || s.charAt(a) == '(' || s.charAt(a) == '.');
                if (left && right) { i--; continue; }
                break;
            }
            if (c == 'e' && i > 1 && Character.isDigit(s.charAt(i - 2)) && false) { i--; continue; }
            if (Character.isLetter(c)) {
                String low = s.substring(Math.max(0, i - 6), i).toLowerCase();
                boolean matched = false;
                for (String w : WORDS) if (low.endsWith(w)) {
                    int st = i - w.length();
                    boolean wordStart = st == 0 || !Character.isLetter(s.charAt(st - 1));
                    if (wordStart || true) { i = st; matched = true; break; }
                }
                if (!matched && c == 'e' && (i == 1 || !Character.isLetter(s.charAt(i - 2))) && (i == end || !Character.isLetter(s.charAt(i)))) { i--; continue; }
                if (!matched) break;
                continue;
            }
            break;
        }
        String e = s.substring(i, end).replace(' ', ' ').trim();
        e = e.replaceAll("(?<=[0-9)])\\s*[xX]\\s*(?=[0-9(.])", "*");
        // drop leading junk operators that cannot start an expression
        while (!e.isEmpty() && "+*/^%!)".indexOf(e.charAt(0)) >= 0) e = e.substring(1).trim();
        // balance: drop unmatched closing parens on the left
        int depth = 0;
        StringBuilder out = new StringBuilder();
        for (int k = 0; k < e.length(); k++) {
            char c = e.charAt(k);
            if (c == '(') depth++;
            if (c == ')') { if (depth == 0) { out.setLength(0); continue; } depth--; }
            out.append(c);
        }
        return out.toString().trim();
    }

    public static String result(String expr, boolean degrees, int digits) {
        if (!MathEval.isCalculation(expr)) return null;
        try { return MathEval.format(MathEval.evaluate(expr, degrees), digits); } catch (RuntimeException e) { return null; }
    }

    /**
     * @param line       the line text without the newline
     * @param markStart  start of the existing result mark inside the line, or -1
     * @param markEnd    end of the existing result mark
     * @param dismissed  expression the user already dismissed (deleted the result of), or null
     */
    public static Action forLine(String line, int markStart, int markEnd, String dismissed, boolean degrees, int digits) {
        if (markStart >= 0) {
            int eq = lastNonSpace(line, markStart);
            if (eq < 0 || line.charAt(eq) != '=') return remove(line, markStart, markEnd);
            String expr = extract(line, eq);
            String res = expr.isEmpty() ? null : result(expr, degrees, digits);
            if (res == null) return remove(line, markStart, markEnd);
            if (res.equals(line.substring(markStart, markEnd))) return null;
            Action a = new Action();
            a.start = markStart; a.end = markEnd; a.insert = res; a.markStart = markStart; a.markEnd = markStart + res.length(); a.expr = expr;
            return a;
        }
        int eq = lastNonSpace(line, line.length());
        if (eq < 0 || line.charAt(eq) != '=') return null;
        String expr = extract(line, eq);
        if (expr.isEmpty() || expr.equals(dismissed)) return null;
        String res = result(expr, degrees, digits);
        if (res == null) return null;
        Action a = new Action();
        boolean space = eq + 1 >= line.length() || line.charAt(eq + 1) != ' ';
        String lead = space ? " " : "";
        a.start = eq + 1; a.end = line.length();
        a.insert = lead + res;
        a.markStart = eq + 1 + lead.length(); a.markEnd = a.markStart + res.length();
        a.expr = expr;
        return a;
    }

    private static Action remove(String line, int ms, int me) {
        Action a = new Action();
        a.start = ms; a.end = me; a.insert = ""; a.markStart = -1; a.markEnd = -1;
        return a;
    }

    private static int lastNonSpace(String s, int end) {
        int i = end - 1;
        while (i >= 0 && (s.charAt(i) == ' ' || s.charAt(i) == ' ')) i--;
        return i;
    }
}
