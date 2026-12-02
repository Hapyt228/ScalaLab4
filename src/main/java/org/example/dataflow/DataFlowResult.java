package org.example.dataflow;

import java.util.List;

public record DataFlowResult(
        List<SpenItem> spens,
        int totalSpen,
        ChapinGroup full,
        ChapinGroup io) {

    public record SpenItem(String name, int spen) {}

    public record ChapinGroup(List<String> p, List<String> m, List<String> c, List<String> t) {

        public double q() {
            return p.size() + 2.0 * m.size() + 3.0 * c.size() + 0.5 * t.size();
        }

        public String qText() {
            double q = q();
            return q == Math.floor(q) ? String.valueOf((long) q) : String.valueOf(q).replace('.', ',');
        }

        public String pText() { return join(p); }
        public String mText() { return join(m); }
        public String cText() { return join(c); }
        public String tText() { return join(t); }

        public String counts() {
            return "p = " + p.size() + ", m = " + m.size() + ", c = " + c.size() + ", t = " + t.size();
        }

        public String formula() {
            return "Q = 1*" + p.size() + " + 2*" + m.size() + " + 3*" + c.size() + " + 0,5*" + t.size()
                    + " = " + qText();
        }

        private static String join(List<String> l) {
            return l.isEmpty() ? "--" : String.join(", ", l);
        }
    }
}
