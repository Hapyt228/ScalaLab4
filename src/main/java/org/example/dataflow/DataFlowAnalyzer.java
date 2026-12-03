package org.example.dataflow;

import org.example.dataflow.DataFlowResult.ChapinGroup;
import org.example.dataflow.DataFlowResult.SpenItem;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class DataFlowAnalyzer {

    private static final String GLOBAL = "глобальная";

    private static final Set<String> KEYWORDS = Set.of(
            "abstract", "case", "catch", "class", "def", "do", "else", "extends", "false", "final",
            "finally", "for", "if", "implicit", "import", "lazy", "match", "new", "null", "object",
            "override", "package", "private", "protected", "return", "sealed", "super", "this",
            "throw", "trait", "true", "try", "type", "val", "var", "while", "with", "yield", "_");
    private static final Set<String> INPUT_NAMES = Set.of(
            "readLine", "readInt", "readDouble", "readLong", "readFloat", "readBoolean", "readChar",
            "nextInt", "nextDouble", "nextLong", "nextLine", "StdIn");
    private static final Set<String> OUTPUT_NAMES = Set.of("print", "println", "printf");
    private static final Set<String> ASSIGN = Set.of("=", "+=", "-=", "*=", "/=", "%=");
    private static final Set<String> MUTATING = Set.of(
            "append", "addOne", "clear", "update", "remove", "insert", "prepend", "sortInPlace");
    private static final Set<String> OPEN = Set.of("(", "[", "{");
    private static final Set<String> CLOSE = Set.of(")", "]", "}");

    private record Tok(String v, int line) {}

    private record Fn(String name, int start, int end, List<Integer> params) {}

    private record Occ(boolean decl, boolean write, boolean read, boolean control, boolean io, boolean inputTarget) {}

    private static class Var {
        String name;
        String scope;
        String kind;
        boolean initInput;
        List<Occ> occ = new ArrayList<>();
    }

    public DataFlowResult analyze(String source) {
        List<Tok> t = tokenize(clean(source));
        int n = t.size();
        int[] pair = pairs(t);
        List<Fn> fns = findFunctions(t, pair);

        String[] scopeOf = new String[n];
        Arrays.fill(scopeOf, GLOBAL);
        Set<String> fnNames = new HashSet<>();
        for (Fn f : fns) {
            fnNames.add(f.name());
            for (int i = f.start(); i <= f.end() && i < n; i++) scopeOf[i] = f.name();
        }
        Set<String> inputFns = findInputFunctions(t, fns);

        boolean[] control = new boolean[n];
        boolean[] io = new boolean[n];
        markRanges(t, pair, control, io);

        TreeMap<Integer, String> kindAt = new TreeMap<>();
        for (int i = 0; i < n; i++) {
            String v = t.get(i).v();
            if ((v.equals("var") || v.equals("val")) && i + 1 < n && isIdent(t.get(i + 1).v())) {
                kindAt.put(i + 1, "let");
            }
            if (v.equals("for") && i + 1 < n && t.get(i + 1).v().equals("(") && pair[i + 1] > i) {
                for (int j = i + 2; j < pair[i + 1]; j++) {
                    if (isIdent(t.get(j).v()) && t.get(j + 1).v().equals("<-")) kindAt.put(j, "loop");
                }
            }
        }
        for (Fn f : fns) {
            for (int p : f.params()) kindAt.put(p, "param");
        }

        Map<String, Var> vars = new LinkedHashMap<>();
        Map<Integer, Var> declVar = new HashMap<>();
        for (Map.Entry<Integer, String> e : kindAt.entrySet()) {
            int idx = e.getKey();
            String name = t.get(idx).v();
            String scope = scopeOf[idx];
            String kind = e.getValue();
            Var var = vars.computeIfAbsent(scope + "::" + name, k -> {
                Var nv = new Var();
                nv.name = name;
                nv.scope = scope;
                nv.kind = kind;
                return nv;
            });
            declVar.put(idx, var);
        }

        for (int i = 0; i < n; i++) {
            Var dv = declVar.get(i);
            if (dv != null) {
                addOcc(dv, t, i, true, control, io, inputFns);
                continue;
            }
            String v = t.get(i).v();
            if (!isIdent(v) || KEYWORDS.contains(v)) continue;
            String prev = i > 0 ? t.get(i - 1).v() : "";
            String next = i + 1 < n ? t.get(i + 1).v() : "";
            if (prev.equals(".") || prev.equals("def") || prev.equals("object")
                    || prev.equals("class") || prev.equals("trait")) continue;
            if (fnNames.contains(v) && next.equals("(")) continue;
            Var var = vars.get(scopeOf[i] + "::" + v);
            if (var == null) var = vars.get(GLOBAL + "::" + v);
            if (var != null) addOcc(var, t, i, false, control, io, inputFns);
        }

        Set<String> scopes = new HashSet<>();
        for (Var v : vars.values()) scopes.add(v.scope);
        boolean multi = scopes.size() > 1;

        List<SpenItem> items = new ArrayList<>();
        int total = 0;
        ChapinGroup full = newGroup();
        ChapinGroup ioGroup = newGroup();
        for (Var v : vars.values()) {
            String display = multi ? v.scope + "." + v.name : v.name;
            int spen = Math.max(v.occ.size() - 1, 0);
            items.add(new SpenItem(display, spen));
            total += spen;
            String g = classify(v);
            addTo(full, g, display);
            if (v.occ.stream().anyMatch(Occ::io)) addTo(ioGroup, g, display);
        }
        return new DataFlowResult(items, total, full, ioGroup);
    }

    private String classify(Var v) {
        long reads = v.occ.stream().filter(Occ::read).count();
        long writes = v.occ.stream().filter(Occ::write).count();
        boolean controls = v.occ.stream().anyMatch(Occ::control);
        boolean input = v.kind.equals("param") || v.initInput || v.occ.stream().anyMatch(Occ::inputTarget);
        if (v.kind.equals("loop")) return "C";
        if (reads == 0) return writes > 0 ? "M" : "T";
        if (controls) return "C";
        if (input && writes == 0) return "P";
        return "M";
    }

    private void addOcc(Var v, List<Tok> t, int i, boolean decl, boolean[] control, boolean[] io,
                        Set<String> inputFns) {
        int n = t.size();
        String next = i + 1 < n ? t.get(i + 1).v() : "";
        boolean hasInput = lineHasInput(t, i, inputFns);
        boolean inputTarget = !decl && next.equals("=") && hasInput;
        boolean write = !decl && !inputTarget && (ASSIGN.contains(next)
                || (next.equals(".") && i + 3 < n && MUTATING.contains(t.get(i + 2).v())
                && t.get(i + 3).v().equals("(")));
        boolean isControl = control[i] || (decl && v.kind.equals("loop"));
        boolean declInput = decl && v.kind.equals("let") && hasInput;
        if (declInput) v.initInput = true;
        boolean isIo = io[i] || inputTarget || declInput;
        v.occ.add(new Occ(decl, write, !decl && !write && !inputTarget, isControl, isIo, inputTarget));
    }

    private boolean lineHasInput(List<Tok> t, int i, Set<String> inputFns) {
        int line = t.get(i).line();
        for (int j = i + 1; j < t.size() && t.get(j).line() == line; j++) {
            String v = t.get(j).v();
            if (INPUT_NAMES.contains(v) || inputFns.contains(v)) return true;
        }
        return false;
    }

    private void markRanges(List<Tok> t, int[] pair, boolean[] control, boolean[] io) {
        int n = t.size();
        for (int i = 0; i < n; i++) {
            String v = t.get(i).v();
            String next = i + 1 < n ? t.get(i + 1).v() : "";
            boolean paren = next.equals("(") && pair[i + 1] > i + 1;

            if ((v.equals("if") || v.equals("while")) && paren) {
                for (int j = i + 2; j < pair[i + 1]; j++) control[j] = true;
            } else if (v.equals("if")) {
                int line = t.get(i).line();
                for (int j = i + 1; j < n && t.get(j).line() == line && !t.get(j).v().equals("=>"); j++) {
                    control[j] = true;
                }
            }

            if (v.equals("for") && paren) {
                int arrow = -1;
                for (int j = i + 2; j < pair[i + 1]; j++) {
                    if (t.get(j).v().equals("<-")) {
                        arrow = j;
                        break;
                    }
                }
                if (arrow > 0) {
                    for (int j = arrow + 1; j < pair[i + 1]; j++) control[j] = true;
                }
            }

            if (v.equals("match") && i > 0) {
                control[i - 1] = true;
                if (t.get(i - 1).v().equals(")") && pair[i - 1] >= 0) {
                    for (int j = pair[i - 1]; j < i; j++) control[j] = true;
                }
            }

            if (OUTPUT_NAMES.contains(v) && paren) {
                for (int j = i + 2; j < pair[i + 1]; j++) io[j] = true;
            }
        }
    }

    private List<Fn> findFunctions(List<Tok> t, int[] pair) {
        List<Fn> res = new ArrayList<>();
        int n = t.size();
        for (int i = 0; i + 1 < n; i++) {
            if (!t.get(i).v().equals("def") || !isIdent(t.get(i + 1).v())) continue;
            String name = t.get(i + 1).v();
            List<Integer> params = new ArrayList<>();
            int p = i + 2;
            while (p < n && t.get(p).v().equals("(") && pair[p] > p) {
                for (int j = p + 1; j < pair[p]; j++) {
                    String prev = t.get(j - 1).v();
                    if (isIdent(t.get(j).v()) && t.get(j + 1).v().equals(":")
                            && (prev.equals("(") || prev.equals(","))) {
                        params.add(j);
                    }
                }
                p = pair[p] + 1;
            }
            int j = p;
            while (j < n && !t.get(j).v().equals("=") && !t.get(j).v().equals("{")) {
                if ((t.get(j).v().equals("(") || t.get(j).v().equals("[")) && pair[j] > j) j = pair[j];
                j++;
            }
            if (j >= n) continue;
            int end;
            if (t.get(j).v().equals("{")) {
                end = pair[j] > j ? pair[j] : n - 1;
            } else {
                int b = j + 1;
                if (b >= n) continue;
                if (t.get(b).v().equals("{") && pair[b] > b) {
                    end = pair[b];
                } else {
                    end = b;
                    while (end + 1 < n && t.get(end + 1).line() == t.get(b).line()) end++;
                }
            }
            res.add(new Fn(name, i, end, params));
        }
        return res;
    }

    private Set<String> findInputFunctions(List<Tok> t, List<Fn> fns) {
        Set<String> res = new HashSet<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Fn f : fns) {
                if (res.contains(f.name())) continue;
                for (int i = f.start(); i <= f.end() && i < t.size(); i++) {
                    String v = t.get(i).v();
                    boolean call = i + 1 < t.size() && t.get(i + 1).v().equals("(");
                    if (INPUT_NAMES.contains(v) || (call && res.contains(v))) {
                        res.add(f.name());
                        changed = true;
                        break;
                    }
                }
            }
        }
        return res;
    }

    private int[] pairs(List<Tok> t) {
        int[] pair = new int[t.size()];
        Arrays.fill(pair, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for (int i = 0; i < t.size(); i++) {
            String v = t.get(i).v();
            if (OPEN.contains(v)) {
                stack.push(i);
            } else if (CLOSE.contains(v) && !stack.isEmpty()) {
                int open = stack.pop();
                pair[open] = i;
                pair[i] = open;
            }
        }
        return pair;
    }

    private List<Tok> tokenize(String text) {
        Pattern p = Pattern.compile("[\\p{L}\\p{N}_]+|<-|=>|[=!<>+*/%-]=|\\S");
        List<Tok> res = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        for (int ln = 0; ln < lines.length; ln++) {
            Matcher m = p.matcher(lines[ln]);
            while (m.find()) res.add(new Tok(m.group(), ln + 1));
        }
        return res;
    }

    private String clean(String s) {
        StringBuilder out = new StringBuilder();
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                for (; i < end; i++) out.append(s.charAt(i) == '\n' ? '\n' : ' ');
            } else if (c == '"') {
                int len = out.length();
                boolean interp = len > 0 && (out.charAt(len - 1) == 's' || out.charAt(len - 1) == 'f')
                        && (len < 2 || !isWord(out.charAt(len - 2)));
                int j = i + 1;
                while (j < n && s.charAt(j) != '"' && s.charAt(j) != '\n') {
                    if (s.charAt(j) == '\\') j++;
                    j++;
                }
                String body = s.substring(i + 1, Math.min(j, n));
                if (interp) {
                    out.setLength(len - 1);
                    out.append("\"\"");
                    appendInterpolated(out, body);
                } else {
                    out.append("\"\"");
                }
                i = Math.min(j + 1, n);
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private void appendInterpolated(StringBuilder out, String body) {
        int i = 0;
        while (i < body.length()) {
            if (body.charAt(i) == '$' && i + 1 < body.length()) {
                if (body.charAt(i + 1) == '{') {
                    int end = body.indexOf('}', i + 2);
                    if (end < 0) end = body.length();
                    appendIdents(out, body.substring(i + 2, end));
                    i = end + 1;
                } else {
                    int j = i + 1;
                    while (j < body.length() && isWord(body.charAt(j))) j++;
                    appendIdents(out, body.substring(i + 1, j));
                    i = j;
                }
            } else {
                i++;
            }
        }
    }

    private void appendIdents(StringBuilder out, String expr) {
        int i = 0;
        while (i < expr.length()) {
            if (Character.isLetter(expr.charAt(i)) || expr.charAt(i) == '_') {
                int j = i;
                while (j < expr.length() && isWord(expr.charAt(j))) j++;
                out.append(" + ").append(expr, i, j);
                i = j;
            } else {
                i++;
            }
        }
    }

    private boolean isWord(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private boolean isIdent(String s) {
        if (s.isEmpty() || !(Character.isLetter(s.charAt(0)) || s.charAt(0) == '_')) return false;
        for (int i = 1; i < s.length(); i++) {
            if (!isWord(s.charAt(i))) return false;
        }
        return true;
    }

    private ChapinGroup newGroup() {
        return new ChapinGroup(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    private void addTo(ChapinGroup g, String group, String name) {
        switch (group) {
            case "P" -> g.p().add(name);
            case "M" -> g.m().add(name);
            case "C" -> g.c().add(name);
            default -> g.t().add(name);
        }
    }
}
