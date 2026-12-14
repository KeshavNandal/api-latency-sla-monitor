# API Latency SLA Monitor

Command-line tool that reads daily API telemetry (CSV) and alert rules (JSON),
and prints which alerts fired on which day.

## How to run
Requires **Java 17 or newer** (developed on Java 25). No libraries, nothing to install.

    java src/Alerts.java sample/telemetry.csv sample/rules.json

Run the tests:

    javac -d out src/Alerts.java src/TestAlerts.java
    java -cp out TestAlerts



## How I used the AI assistant (Claude)
I had no experience with this domain, so I first asked the AI to explain it in
simple words (what an API, SLA, p95 and telemetry are, and what each rule means).
Then I built the tool in small steps with prompts like:
- "Explain the project and the four rules in simple English."
- "Which language and tools should I use?" (I chose Java; no libraries, own tiny JSON reader.)
- "Reconsider all design decisions and tell me the final ones."
- "Write the CSV loader / each rule / the test harness, one piece at a time."

Honest note: the AI wrote most of the code and I pasted it in. I ran every
step myself and checked the output.  I then studied the code piece by piece
so I could explain it.

## How I verified it
- The brief's example output (4 lines) is reproduced exactly on `sample/`.
  The sample data was built by the AI to match that output, so on its own it
  proves little. The tests matter more.
- 23 tests in `src/TestAlerts.java` (each has a WHY comment): threshold exactly
  equal (not an alert), streak fires once, cooldown blocked and allowed at the
  boundary, missing day breaks a streak, out-of-order rows, window not full,
  today excluded from the pct_spike baseline, average exactly at the limit,
  re-crossing fires again, rule ids sorted as numbers (2 before 10).
- Mutation check: I changed `streak == needed` to `streak >= needed`. The test
  `slaBreach_longStreak_firesOnlyOnce` failed (alerts on 3 days instead of 1).
  I reverted it.
- Verified from a clean folder:Yes

## What the AI got wrong (and what I changed)
1. First reading of sla_breach "(not already in breach the prior day)": taken
   literally it would NOT fire in the brief's own example (Sep 2 is already
   slow). I used: fire on the day the streak first reaches `consecutive_days`.
2. It said I would see 4 warning lines when the output really had 3.


## My decisions on unclear points
- Windows count **calendar days**. A missing day makes the window undefined (no alert).
- Duplicate endpoint+date: last row wins, warning on stderr.
- Bad row (non-numeric, negative, NaN, bad date): skipped, warning with line number.
- Columns are read by header name; BOM in header is removed.
- Windowed rules fire on the first day the condition becomes true; staying true
  gives one alert; dropping and re-crossing gives another.
- sla_breach: a streak blocked by the cooldown does not fire later in that same streak.
  **This is my interpretation of an ambiguous sentence.**
- Decimals compared with a small tolerance (1e-9); whole numbers print without ".0".
- Unknown rule type or bad settings: that rule is skipped with a warning.

## Known limits
- The JSON reader only supports a list of flat objects (text and numbers).
- [Not yet done: clear messages for missing file or bad JSON; extra messy-data tests.]