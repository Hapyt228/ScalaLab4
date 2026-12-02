package org.example.dataflow;

import org.example.dataflow.DataFlowResult.ChapinGroup;
import org.example.dataflow.DataFlowResult.SpenItem;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class DataFlowAnalyzer {

    private static final Pattern IN_PATTERN = Pattern.compile(
            "readLine|readInt|readDouble|readLong|readFloat|StdIn|nextInt|nextDouble|nextLine|next\\(|Scanner");
    private static final Pattern OUT_PATTERN = Pattern.compile(
            "\\bprintln\\b|\\bprint\\b|\\bprintf\\b|Console\\.out");

    public DataFlowResult analyze(String source) {
        String text = clean(source);
        List<String> t = tokenize(text);

        Set<String> declared = new LinkedHashSet<>();
        Set<String> params = new HashSet<>();
        findDeclarations(t, declared, params);

        Map<String, Integer> spen = new LinkedHashMap<>();
        for (String d : declared) spen.put(d, -1);
        for (String s : t) {
            if (spen.containsKey(s)) spen.merge(s, 1, Integer::sum);
        }

        Set<String> control = findControl(t, declared);

        Set<String> input = new HashSet<>();
        Set<String> io = new LinkedHashSet<>();
        findIo(text, declared, input, io);

        List<SpenItem> items = new ArrayList<>();
        int total = 0;
        for (Map.Entry<String, Integer> e : spen.entrySet()) {
            items.add(new SpenItem(e.getKey(), e.getValue()));
            total += e.getValue();
        }

        ChapinGroup full = new ChapinGroup(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        ChapinGroup ioGroup = new ChapinGroup(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        for (String v : declared) {
            String g = group(v, spen.get(v), control, input, params);
            addTo(full, g, v);
            if (io.contains(v)) addTo(ioGroup, g, v);
        }
        return new DataFlowResult(items, total, full, ioGroup);
    }

    private String group(String v, int spen, Set<String> control, Set<String> input, Set<String> params) {
        if (spen == 0) return "T";
        if (control.contains(v)) return "C";
        if (input.contains(v) || params.contains(v)) return "P";
        return "M";
    }

    private void addTo(ChapinGroup g, String group, String v) {
        switch (group) {
            case "P" -> g.p().add(v);
            case "M" -> g.m().add(v);
            case "C" -> g.c().add(v);
            default -> g.t().add(v);
        }
    }

    private void findDeclarations(List<String> t, Set<String> declared, Set<String> params) {
        for (int i = 0; i < t.size(); i++) {
            String s = t.get(i);
            if ((s.equals("var") || s.equals("val")) && i + 1 < t.size() && isIdent(t.get(i + 1))) {
                declared.add(t.get(i + 1));
            }
            if (s.equals("for") && i + 1 < t.size() && t.get(i + 1).equals("(")) {
                int end = closing(t, i + 1);
                for (int j = i + 2; j < end; j++) {
                    if (isIdent(t.get(j)) && t.get(j + 1).equals("<-")) declared.add(t.get(j));
                }
            }
            if (s.equals("def")) {
                int open = i;
                while (open < t.size() && !t.get(open).equals("(") && !t.get(open).equals("=")) open++;
                if (open < t.size() && t.get(open).equals("(")) {
                    int end = closing(t, open);
                    for (int j = open + 1; j < end; j++) {
                        if (isIdent(t.get(j)) && t.get(j + 1).equals(":")) {
                            declared.add(t.get(j));
                            params.add(t.get(j));
                        }
                    }
                }
            }
        }
    }

    private Set<String> findControl(List<String> t, Set<String> declared) {
        Set<String> control = new HashSet<>();
        for (int i = 0; i < t.size(); i++) {
            String s = t.get(i);
            if ((s.equals("if") || s.equals("while") || s.equals("for"))
                    && i + 1 < t.size() && t.get(i + 1).equals("(")) {
                int end = closing(t, i + 1);
                for (int j = i + 2; j < end; j++) {
                    if (declared.contains(t.get(j))) control.add(t.get(j));
                }
            }
            if (s.equals("match") && i > 0 && declared.contains(t.get(i - 1))) {
                control.add(t.get(i - 1));
            }
        }
        return control;
    }

    private void findIo(String text, Set<String> declared, Set<String> input, Set<String> io) {
        for (String line : text.split("\\R")) {
            boolean in = IN_PATTERN.matcher(line).find();
            boolean out = OUT_PATTERN.matcher(line).find();
            if (!in && !out) continue;
            for (String tok : tokenize(line)) {
                if (!declared.contains(tok)) continue;
                io.add(tok);
                if (in && !out) input.add(tok);
            }
        }
    }

    private String clean(String src) {
        Pattern p = Pattern.compile("\"(\\\\.|[^\"\\\\\\n])*\"|//[^\\n]*|/\\*[\\s\\S]*?\\*/");
        Matcher m = p.matcher(src);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, m.group().startsWith("\"") ? "\"\"" : " ");
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private List<String> tokenize(String text) {
        Matcher m = Pattern.compile(
                "[A-Za-z_][A-Za-z0-9_]*|\\d+(\\.\\d+)?|<-|=>|[+\\-*/%!<>=]=|\\S").matcher(text);
        List<String> t = new ArrayList<>();
        while (m.find()) t.add(m.group());
        return t;
    }

    private boolean isIdent(String s) {
        return s.matches("[A-Za-z_][A-Za-z0-9_]*");
    }

    private int closing(List<String> t, int open) {
        int depth = 0;
        for (int i = open; i < t.size(); i++) {
            if (t.get(i).equals("(")) depth++;
            else if (t.get(i).equals(")") && --depth == 0) return i;
        }
        return t.size() - 1;
    }
}
