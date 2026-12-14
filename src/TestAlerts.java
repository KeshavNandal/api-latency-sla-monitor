import java.util.*;

public class TestAlerts {
    static int passed = 0, failed = 0;

    // Build CSV text from short lines like "2026-09-01,/a,310,0.01"
    static List<String> csv(String... rows) {
        List<String> l = new ArrayList<>();
        l.add("date,endpoint,p95_ms,error_rate");
        l.addAll(Arrays.asList(rows));
        return l;
    }

    static String sla(int max, int days, int cool) {
        return "[{\"id\":\"1\",\"endpoint\":\"/a\",\"type\":\"sla_breach\",\"max_ms\":" + max
                + ",\"consecutive_days\":" + days + ",\"cooldown_days\":" + cool + "}]";
    }

    static void check(String name, List<String> expected, List<String> actual) {
        if (expected.equals(actual)) { passed++; System.out.println("PASS  " + name); }
        else { failed++; System.out.println("FAIL  " + name + "\n   expected: " + expected + "\n   actual:   " + actual); }
    }

    static List<String> run(List<String> csv, String rules) {
        return Alerts.run(csv, rules, new ArrayList<>());
    }

    public static void main(String[] args) {
        // WHY: streak reaches 2 on 09-02 and stays slow; must fire once, not every day
        check("slaBreach_longStreak_firesOnlyOnce",
                List.of("2026-09-02 1 /a sla_breach > 300ms (2d)"),
                run(csv("2026-09-01,/a,310,0", "2026-09-02,/a,320,0", "2026-09-03,/a,330,0", "2026-09-04,/a,340,0"),
                        sla(300, 2, 0)));

        // WHY: exactly equal to the limit is NOT above it
        check("slaBreach_exactlyAtLimit_doesNotFire",
                List.of(),
                run(csv("2026-09-01,/a,300,0", "2026-09-02,/a,300,0"), sla(300, 2, 0)));

        // WHY: a missing day breaks the streak, so no alert
        check("slaBreach_gapInDates_breaksStreak",
                List.of(),
                run(csv("2026-09-01,/a,310,0", "2026-09-03,/a,310,0"), sla(300, 2, 0)));

        // WHY: rows given out of order must give the same answer as sorted rows
        check("slaBreach_rowsOutOfOrder_sameResult",
                List.of("2026-09-02 1 /a sla_breach > 300ms (2d)"),
                run(csv("2026-09-02,/a,320,0", "2026-09-01,/a,310,0"), sla(300, 2, 0)));

        // WHY: new streak at d5 is only 3 days after the alert at d2; cooldown is 5, so blocked
        check("slaBreach_cooldownBlocksSecondAlert",
                List.of("2026-09-02 1 /a sla_breach > 300ms (2d)"),
                run(csv("2026-09-01,/a,310,0", "2026-09-02,/a,320,0", "2026-09-03,/a,290,0",
                        "2026-09-04,/a,310,0", "2026-09-05,/a,320,0"), sla(300, 2, 5)));

        // WHY: exactly 3 days after the first alert, cooldown 3 => allowed (3 >= 3)
        check("slaBreach_cooldownBoundary_allowsAtExactlyCooldown",
                List.of("2026-09-02 1 /a sla_breach > 300ms (2d)", "2026-09-05 1 /a sla_breach > 300ms (2d)"),
                run(csv("2026-09-01,/a,310,0", "2026-09-02,/a,320,0", "2026-09-03,/a,290,0",
                        "2026-09-04,/a,310,0", "2026-09-05,/a,320,0"), sla(300, 2, 3)));

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}