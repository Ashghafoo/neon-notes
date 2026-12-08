import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regression guard for the Phase 4B crash
 *   IllegalStateException: The specified child already has a parent
 *   at VaultScreen.showSetup (body.addView(fieldLabel(...)))
 *
 * Cause: helpers such as fieldLabel()/secondary()/securityAction() attached their View to a container
 * AND returned it, and callers attached the returned View a second time.
 *
 * This is a STATIC source check (VaultScreen is Android UI code and cannot be instantiated on a plain JVM).
 * It enforces two rules on VaultScreen.java:
 *   R1. A method that attaches a View to a container (body/securityPanel/rows/shell .addView) must return void,
 *       so its result can never be attached again.
 *   R2. No addView(...) call may take, as its argument, a call to such an attaching method.
 * The detector is itself tested on synthetic good/bad snippets, so a silently broken detector fails the run.
 *
 * Run from the project root:  java -cp <classes> VaultScreenViewReuseTest [path/to/VaultScreen.java]
 */
public class VaultScreenViewReuseTest {

    static int passed = 0, failed = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) { passed++; System.out.println("PASS  " + name); }
        else { failed++; System.out.println("FAIL  " + name + (detail.isEmpty() ? "" : "\n      -> " + detail.replace("\n", "\n         "))); }
    }

    static final Pattern METHOD = Pattern.compile(
        "(?m)^\\s*(?:(?:private|public|protected|static|final|synchronized)\\s+)*([\\w.<>\\[\\]]+)\\s+(\\w+)\\s*\\([^)]*\\)\\s*(?:throws [\\w., ]+)?\\s*\\{");
    static final Pattern ATTACH = Pattern.compile("\\b(?:body|securityPanel|rows|shell)\\s*\\.\\s*addView\\s*\\(");
    static final Pattern NOT_METHODS = Pattern.compile("^(if|for|while|switch|catch|synchronized|return|new|else)$");

    /** Removes // and block comments and the contents of string/char literals, preserving structure and length. */
    static String strip(String s) {
        StringBuilder o = new StringBuilder(s.length());
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') { while (i < n && s.charAt(i) != '\n') { o.append(' '); i++; } }
            else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                o.append("  "); i += 2;
                while (i < n && !(s.charAt(i) == '*' && i + 1 < n && s.charAt(i + 1) == '/')) { o.append(s.charAt(i) == '\n' ? '\n' : ' '); i++; }
                if (i < n) { o.append("  "); i += 2; }
            } else if (c == '"' || c == '\'') {
                char q = c; o.append(q); i++;
                while (i < n && s.charAt(i) != q) { if (s.charAt(i) == '\\' && i + 1 < n) { o.append("  "); i += 2; } else { o.append(' '); i++; } }
                if (i < n) { o.append(q); i++; }
            } else { o.append(c); i++; }
        }
        return o.toString();
    }

    static final class Method { String name, ret, body; }

    static List<Method> methods(String src) {
        String s = strip(src);
        List<Method> out = new ArrayList<>();
        Matcher m = METHOD.matcher(s);
        int from = 0;
        while (m.find(from)) {
            String name = m.group(2), ret = m.group(1);
            int open = m.end() - 1, depth = 0, i = open;
            for (; i < s.length(); i++) { char c = s.charAt(i); if (c == '{') depth++; else if (c == '}' && --depth == 0) break; }
            if (!NOT_METHODS.matcher(name).matches() && !NOT_METHODS.matcher(ret).matches()) {
                Method x = new Method(); x.name = name; x.ret = ret; x.body = s.substring(open + 1, Math.min(i, s.length()));
                out.add(x);
            }
            from = m.end();     // continue inside the body so nested/lambda-free helper declarations are still found
        }
        return out;
    }

    static Map<String, Method> attaching(List<Method> ms) {
        Map<String, Method> a = new LinkedHashMap<>();
        for (Method m : ms) if (ATTACH.matcher(m.body).find()) a.put(m.name, m);
        return a;
    }

    /** R1 + R2 violations for a source text. */
    static List<String> violations(String src) {
        List<String> v = new ArrayList<>();
        List<Method> ms = methods(src);
        Map<String, Method> att = attaching(ms);
        for (Method m : att.values())
            if (!m.ret.equals("void")) v.add("R1: " + m.name + "() attaches a View to a container but returns " + m.ret + " (must return void)");
        String s = strip(src);
        Matcher c = Pattern.compile("\\.\\s*addView\\s*\\(\\s*(\\w+)\\s*\\(").matcher(s);
        while (c.find()) {
            String callee = c.group(1);
            if (att.containsKey(callee)) {
                int line = 1; for (int i = 0; i < c.start(); i++) if (s.charAt(i) == '\n') line++;
                v.add("R2: line " + line + ": addView(" + callee + "(...)) re-attaches a View that " + callee + "() already attached");
            }
        }
        return v;
    }

    public static void main(String[] args) throws Exception {
        String path = args.length > 0 ? args[0] : "app/src/com/neon/notes/VaultScreen.java";

        // --- detector self-tests (synthetic) ---
        String bad1 = "class A {\n  void f(){ body.addView(label(\"x\")); }\n  TextView label(String v){ TextView t=new TextView(a); body.addView(t); return t; }\n}";
        String bad2 = "class A {\n  void f(){ panel.addView(act(\"x\")); }\n  private void g(){ securityPanel.addView(act(\"y\")); }\n  TextView act(String v){ TextView t=new TextView(a); securityPanel.addView(t,lp); return t; }\n}";
        String good = "class A {\n  void f(){ addLabel(\"x\"); body.addView(plain(\"y\")); }\n  void addLabel(String v){ TextView t=new TextView(a); body.addView(t); }\n  TextView plain(String v){ return new TextView(a); }\n}";
        String commented = "class A {\n  void f(){ /* body.addView(label(\"x\")); */ // body.addView(label(\"x\"));\n String s=\"body.addView(label(1))\"; }\n  TextView label(String v){ return new TextView(a); }\n}";
        check("detector flags original bug pattern (R1+R2)", violations(bad1).size() == 2, String.valueOf(violations(bad1)));
        check("detector flags securityPanel variant", violations(bad2).size() >= 2, String.valueOf(violations(bad2)));
        check("detector accepts void attaching helper + non-attaching builder", violations(good).isEmpty(), String.valueOf(violations(good)));
        check("detector ignores comments and string literals", violations(commented).isEmpty(), String.valueOf(violations(commented)));

        // --- the real file ---
        String src = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
        List<Method> ms = methods(src);
        Map<String, Method> att = attaching(ms);
        check("parsed VaultScreen.java methods (sanity: showSetup, showUnlock, updateSecurityOptions found)",
            ms.stream().anyMatch(m -> m.name.equals("showSetup")) && ms.stream().anyMatch(m -> m.name.equals("showUnlock"))
                && ms.stream().anyMatch(m -> m.name.equals("updateSecurityOptions")), ms.size() + " methods");
        check("detector sees the self-attaching helpers in the real file (addHeading and at least one more)",
            att.containsKey("addHeading") && att.size() >= 3, att.keySet().toString());
        List<String> v = violations(src);
        check("VaultScreen: no attaching helper returns a View, and no addView(...) re-attaches a helper result", v.isEmpty(), String.join("\n", v));

        System.out.println();
        System.out.println("VaultScreenViewReuseTest: " + passed + " passed, " + failed + " failed (source: " + path + ")");
        System.exit(failed == 0 ? 0 : 1);
    }
}
