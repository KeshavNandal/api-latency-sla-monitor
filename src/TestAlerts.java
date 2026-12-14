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

    static String rule(String json) { return "[" + json + "]"; }

    static String pct(int window, int pct, int minBase) {
        return rule("{\"id\":\"2\",\"endpoint\":\"/a\",\"type\":\"pct_spike\",\"window_days\":" + window
                + ",\"increase_pct\":" + pct + ",\"min_baseline_ms\":" + minBase + "}");
    }
    static String burn(int window, String max) {
        return rule("{\"id\":\"3\",\"endpoint\":\"/a\",\"type\":\"error_budget_burn\",\"window_days\":" + window
                + ",\"max_avg_error_rate\":" + max + "}");
    }
    static String vol(int window, int range) {
        return rule("{\"id\":\"4\",\"endpoint\":\"/a\",\"type\":\"p95_volatility\",\"window_days\":" + window
                + ",\"max_range_ms\":" + range + "}");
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

        // WHY: baseline of 100,100 is 100; 125 is exactly +25%, and the rule says >=, so it fires
        check("pctSpike_exactlyAtThreshold_fires",
                List.of("2026-09-03 2 /a pct_spike >= 25% (2d)"),
                run(csv("2026-09-01,/a,100,0", "2026-09-02,/a,100,0", "2026-09-03,/a,125,0"), pct(2, 25, 50)));

        // WHY: baseline 100 is below min_baseline 200, so the rule must stay quiet
        check("pctSpike_baselineBelowMinimum_doesNotFire",
                List.of(),
                run(csv("2026-09-01,/a,100,0", "2026-09-02,/a,100,0", "2026-09-03,/a,500,0"), pct(2, 25, 200)));

        // WHY: only 2 prior days exist but the window is 3, so the rule is not defined yet
        check("pctSpike_fewerDaysThanWindow_doesNotFire",
                List.of(),
                run(csv("2026-09-01,/a,100,0", "2026-09-02,/a,100,0", "2026-09-03,/a,500,0"), pct(3, 25, 50)));

        // WHY: today must be EXCLUDED from the baseline. If it were included, the mean of 100,100,200 is 133
        // and 200 would be only +50%... either way fires; so use a case where inclusion hides the spike:
        // prior 100,100 -> baseline 100, today 126 = +26% fires. With today included, mean=108.7, 126 is +16%, no fire.
        check("pctSpike_todayExcludedFromBaseline",
                List.of("2026-09-03 2 /a pct_spike >= 25% (2d)"),
                run(csv("2026-09-01,/a,100,0", "2026-09-02,/a,100,0", "2026-09-03,/a,126,0"), pct(2, 25, 50)));

        // WHY: average of 0.01 and 0.02 is exactly 0.015, which is NOT above 0.015
        check("errorBurn_averageExactlyAtLimit_doesNotFire",
                List.of(),
                run(csv("2026-09-01,/a,100,0.01", "2026-09-02,/a,100,0.02"), burn(2, "0.015")));

        // WHY: average stays above the limit for 3 days; only the first day alerts
        check("errorBurn_staysAbove_firesOnce",
                List.of("2026-09-02 3 /a error_budget_burn > 0.015 (2d)"),
                run(csv("2026-09-01,/a,100,0.02", "2026-09-02,/a,100,0.02", "2026-09-03,/a,100,0.02", "2026-09-04,/a,100,0.02"),
                        burn(2, "0.015")));

        // WHY: range 120 is exactly the limit, not above it
        check("volatility_rangeExactlyAtLimit_doesNotFire",
                List.of(),
                run(csv("2026-09-01,/a,100,0", "2026-09-02,/a,220,0"), vol(2, 120)));

        // WHY: fires, drops back to calm, then spikes again; a re-crossing must fire a second time
        check("volatility_dropsThenRecrosses_firesTwice",
                List.of("2026-09-02 4 /a p95_volatility > 120ms (2d)", "2026-09-05 4 /a p95_volatility > 120ms (2d)"),
                run(csv("2026-09-01,/a,100,0", "2026-09-02,/a,300,0", "2026-09-03,/a,300,0",
                        "2026-09-04,/a,300,0", "2026-09-05,/a,100,0"), vol(2, 120)));

        // WHY: ids 2 and 10 on the same day must sort as numbers (2 before 10), not as text
        check("sorting_ruleIds_numericNotAlphabetical",
                List.of("2026-09-02 2 /a sla_breach > 300ms (2d)", "2026-09-02 10 /a sla_breach > 300ms (2d)"),
                run(csv("2026-09-01,/a,310,0", "2026-09-02,/a,320,0"),
                        "[{\"id\":\"10\",\"endpoint\":\"/a\",\"type\":\"sla_breach\",\"max_ms\":300,\"consecutive_days\":2,\"cooldown_days\":0},"
                                + "{\"id\":\"2\",\"endpoint\":\"/a\",\"type\":\"sla_breach\",\"max_ms\":300,\"consecutive_days\":2,\"cooldown_days\":0}]"));
        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

}