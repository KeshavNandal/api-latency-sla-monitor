import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;

public class Alerts {

    // One row of the CSV = one endpoint on one day
    record Row(LocalDate date, String endpoint, double p95, double errorRate) {}

    // Turns text into a number; rejects NaN, Infinity and negatives
    static double parseNumber(String text) {
        double v = Double.parseDouble(text.trim());
        if (Double.isNaN(v) || Double.isInfinite(v) || v < 0)
            throw new IllegalArgumentException("bad number: " + text);
        return v;
    }

    // Reads CSV lines and returns valid rows. Bad rows are skipped, with a message added to warnings.
    static List<Row> parseCsv(List<String> lines, List<String> warnings) {
        List<Row> rows = new ArrayList<>();
        if (lines.isEmpty()) return rows;

        // Header: remove the hidden BOM character Excel sometimes adds, then map name -> position
        String headerLine = lines.get(0);
        if (headerLine.startsWith("\uFEFF")) headerLine = headerLine.substring(1);
        String[] header = headerLine.split(",", -1);
        Map<String, Integer> col = new HashMap<>();
        for (int i = 0; i < header.length; i++) col.put(header[i].trim(), i);
        for (String need : List.of("date", "endpoint", "p95_ms", "error_rate"))
            if (!col.containsKey(need))
                throw new IllegalArgumentException("CSV is missing column: " + need);

        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) continue;                      // ignore empty lines
            String[] p = line.split(",", -1);
            try {
                rows.add(new Row(
                        LocalDate.parse(p[col.get("date")].trim()),
                        p[col.get("endpoint")].trim(),
                        parseNumber(p[col.get("p95_ms")]),
                        parseNumber(p[col.get("error_rate")])));
            } catch (RuntimeException e) {
                warnings.add("line " + (i + 1) + " skipped: " + e.getMessage());
            }
        }
        return rows;
    }
    // Tiny JSON reader: only supports [ { "key": "text" or number, ... }, ... ]
    static class JsonReader {
        final String s;
        int i = 0;

        JsonReader(String s) { this.s = s; }

        IllegalArgumentException err(String msg) {
            return new IllegalArgumentException("Bad JSON at position " + i + ": " + msg);
        }

        void skipSpaces() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        char peek() {                       // look at the next real character
            skipSpaces();
            if (i >= s.length()) throw err("unexpected end of file");
            return s.charAt(i);
        }

        void expect(char c) {
            if (peek() != c) throw err("expected '" + c + "'");
            i++;
        }

        List<Map<String, Object>> readArray() {
            List<Map<String, Object>> list = new ArrayList<>();
            expect('[');
            if (peek() == ']') { i++; return list; }          // empty list is fine
            while (true) {
                list.add(readObject());
                char c = peek();
                i++;
                if (c == ']') break;
                if (c != ',') throw err("expected ',' or ']'");
            }
            skipSpaces();
            if (i < s.length()) throw err("extra text after the closing ]");
            return list;
        }

        Map<String, Object> readObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            expect('{');
            if (peek() == '}') { i++; return map; }
            while (true) {
                String key = readString();
                expect(':');
                map.put(key, readValue());
                char c = peek();
                i++;
                if (c == '}') break;
                if (c != ',') throw err("expected ',' or '}'");
            }
            return map;
        }

        String readString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (i < s.length() && s.charAt(i) != '"') {
                char c = s.charAt(i++);
                if (c == '\\' && i < s.length()) c = s.charAt(i++);   // simple escape: \" or \\
                sb.append(c);
            }
            if (i >= s.length()) throw err("text is not closed with a quote");
            i++;                                                       // skip closing quote
            return sb.toString();
        }

        Object readValue() {
            if (peek() == '"') return readString();
            int start = i;
            while (i < s.length() && "+-.eE0123456789".indexOf(s.charAt(i)) >= 0) i++;
            if (start == i) throw err("expected text or a number");
            return Double.parseDouble(s.substring(start, i));          // numbers become double
        }
    }

    static List<Map<String, Object>> parseRulesJson(String text) {
        if (text.startsWith("\uFEFF")) text = text.substring(1);       // remove BOM
        return new JsonReader(text).readArray();
    }

    // One fired alert
    record Alert(LocalDate date, String ruleId, String text) {}

    // Group rows by endpoint. A TreeMap keeps the dates sorted automatically.
    // If the same endpoint+date appears twice, keep the last row and warn.
    static Map<String, TreeMap<LocalDate, Row>> groupByEndpoint(List<Row> rows, List<String> warnings) {
        Map<String, TreeMap<LocalDate, Row>> map = new HashMap<>();
        for (Row r : rows) {
            TreeMap<LocalDate, Row> series = map.computeIfAbsent(r.endpoint(), k -> new TreeMap<>());
            if (series.put(r.date(), r) != null)
                warnings.add("duplicate row for " + r.endpoint() + " on " + r.date() + ": keeping the last one");
        }
        return map;
    }

    // Print whole numbers without ".0" (300.0 -> 300, 0.015 -> 0.015)
    static String fmt(double v) {
        if (v == Math.rint(v)) return String.valueOf((long) v);
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }

    // Read a number setting from a rule, with a clear error if missing or wrong
    static double num(Map<String, Object> rule, String key) {
        Object o = rule.get(key);
        if (!(o instanceof Double)) throw new IllegalArgumentException("missing or non-numeric '" + key + "'");
        return (Double) o;
    }

    // Read a text setting from a rule
    static String text(Map<String, Object> rule, String key) {
        Object o = rule.get(key);
        if (o == null) throw new IllegalArgumentException("missing '" + key + "'");
        return o instanceof Double d ? fmt(d) : o.toString();     // id may be written as 1 or "1"
    }

    // Compare rule ids as numbers when possible, so "2" comes before "10"
    static int compareIds(String a, String b) {
        try { return Double.compare(Double.parseDouble(a), Double.parseDouble(b)); }
        catch (NumberFormatException e) { return a.compareTo(b); }
    }

    // RULE 1: sla_breach
    static List<Alert> slaBreach(String id, Map<String, Object> rule, TreeMap<LocalDate, Row> series) {
        double maxMs = num(rule, "max_ms");
        int needed = (int) num(rule, "consecutive_days");
        int cooldown = (int) num(rule, "cooldown_days");
        if (needed < 1 || cooldown < 0) throw new IllegalArgumentException("bad consecutive_days or cooldown_days");

        List<Alert> out = new ArrayList<>();
        int streak = 0;                    // how many slow days in a row, right now
        LocalDate lastFired = null;
        for (LocalDate d = series.firstKey(); !d.isAfter(series.lastKey()); d = d.plusDays(1)) {
            Row r = series.get(d);         // null if this calendar day is missing
            if (r != null && r.p95() > maxMs) streak++; else streak = 0;

            if (streak == needed) {        // the streak JUST reached the required length
                boolean coolOk = lastFired == null || ChronoUnit.DAYS.between(lastFired, d) >= cooldown;
                if (coolOk) {
                    out.add(new Alert(d, id, rule.get("endpoint") + " sla_breach > " + fmt(maxMs) + "ms (" + needed + "d)"));
                    lastFired = d;
                }
            }
        }
        return out;
    }

    static final double EPS = 1e-9;     // tolerance for decimal comparisons (0.015 problem)

    // The rows of the n calendar days ending on 'end'. Returns null if any day is missing.
    static List<Row> window(TreeMap<LocalDate, Row> s, LocalDate end, int n) {
        List<Row> w = new ArrayList<>();
        for (int k = n - 1; k >= 0; k--) {
            Row r = s.get(end.minusDays(k));
            if (r == null) return null;
            w.add(r);
        }
        return w;
    }

    interface DayCheck { boolean test(LocalDate day); }

    // Fire on the first day the check becomes true (it was false the day before)
    static List<Alert> fireOnRise(String id, TreeMap<LocalDate, Row> s, String message, DayCheck check) {
        List<Alert> out = new ArrayList<>();
        boolean previous = false;
        for (LocalDate d = s.firstKey(); !d.isAfter(s.lastKey()); d = d.plusDays(1)) {
            boolean now = check.test(d);
            if (now && !previous) out.add(new Alert(d, id, message));
            previous = now;
        }
        return out;
    }

    static int windowDays(Map<String, Object> rule) {
        int n = (int) num(rule, "window_days");
        if (n < 1) throw new IllegalArgumentException("window_days must be at least 1");
        return n;
    }

    // RULE 2: pct_spike (baseline = previous n days, NOT including today)
    static List<Alert> pctSpike(String id, Map<String, Object> rule, TreeMap<LocalDate, Row> series) {
        int n = windowDays(rule);
        double pct = num(rule, "increase_pct");
        double minBase = num(rule, "min_baseline_ms");
        String msg = text(rule, "endpoint") + " pct_spike >= " + fmt(pct) + "% (" + n + "d)";
        return fireOnRise(id, series, msg, d -> {
            Row today = series.get(d);
            if (today == null) return false;
            List<Row> w = window(series, d.minusDays(1), n);      // yesterday back n days
            if (w == null) return false;
            double mean = w.stream().mapToDouble(Row::p95).average().orElse(0);
            if (mean <= 0 || mean < minBase - EPS) return false;   // also avoids a zero baseline
            return today.p95() >= mean * (1 + pct / 100) - EPS;
        });
    }

    // RULE 3: error_budget_burn (average of n days INCLUDING today, crosses ABOVE the limit)
    static List<Alert> errorBudgetBurn(String id, Map<String, Object> rule, TreeMap<LocalDate, Row> series) {
        int n = windowDays(rule);
        double max = num(rule, "max_avg_error_rate");
        String msg = text(rule, "endpoint") + " error_budget_burn > " + fmt(max) + " (" + n + "d)";
        return fireOnRise(id, series, msg, d -> {
            List<Row> w = window(series, d, n);
            if (w == null) return false;
            double mean = w.stream().mapToDouble(Row::errorRate).average().orElse(0);
            return mean > max + EPS;
        });
    }

    // RULE 4: p95_volatility (max - min over n days INCLUDING today)
    static List<Alert> p95Volatility(String id, Map<String, Object> rule, TreeMap<LocalDate, Row> series) {
        int n = windowDays(rule);
        double maxRange = num(rule, "max_range_ms");
        String msg = text(rule, "endpoint") + " p95_volatility > " + fmt(maxRange) + "ms (" + n + "d)";
        return fireOnRise(id, series, msg, d -> {
            List<Row> w = window(series, d, n);
            if (w == null) return false;
            double hi = w.stream().mapToDouble(Row::p95).max().orElse(0);
            double lo = w.stream().mapToDouble(Row::p95).min().orElse(0);
            return hi - lo > maxRange + EPS;
        });
    }
    // Run every rule on its endpoint's data
    static List<Alert> runRules(List<Map<String, Object>> rules,
                                Map<String, TreeMap<LocalDate, Row>> data, List<String> warnings) {
        List<Alert> alerts = new ArrayList<>();
        for (Map<String, Object> rule : rules) {
            try {
                String id = text(rule, "id");
                String type = text(rule, "type");
                TreeMap<LocalDate, Row> series = data.get(text(rule, "endpoint"));
                if (series == null) continue;                    // no data for this endpoint
                switch (type) {
                    case "sla_breach" -> alerts.addAll(slaBreach(id, rule, series));
                    case "pct_spike" -> alerts.addAll(pctSpike(id, rule, series));
                    case "error_budget_burn" -> alerts.addAll(errorBudgetBurn(id, rule, series));
                    case "p95_volatility" -> alerts.addAll(p95Volatility(id, rule, series));
                    default -> warnings.add("rule " + id + ": unknown type '" + type + "', skipped");
                }
            } catch (RuntimeException e) {
                warnings.add("rule skipped: " + e.getMessage());
            }
        }
        return alerts;
    }

    // The whole pipeline on text input. Tests call this directly.
    static List<String> run(List<String> csvLines, String rulesJson, List<String> warnings) {
        List<Row> rows = parseCsv(csvLines, warnings);
        List<Map<String, Object>> rules = parseRulesJson(rulesJson);
        List<Alert> alerts = runRules(rules, groupByEndpoint(rows, warnings), warnings);
        alerts.sort(Comparator.comparing(Alert::date).thenComparing(Alert::ruleId, Alerts::compareIds));
        List<String> lines = new ArrayList<>();
        for (Alert a : alerts) lines.add(a.date() + " " + a.ruleId() + " " + a.text());
        return lines;
    }

    public static void main(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: java src/Alerts.java <telemetry.csv> <rules.json>");
            System.exit(2);
        }
        List<String> warnings = new ArrayList<>();
        try {
            List<String> out = run(Files.readAllLines(Path.of(args[0])),
                    Files.readString(Path.of(args[1])), warnings);
            out.forEach(System.out::println);
            warnings.forEach(System.err::println);
        } catch (java.io.IOException e) {
            System.err.println("Cannot read file: " + e);
            System.exit(1);
        } catch (RuntimeException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }
}