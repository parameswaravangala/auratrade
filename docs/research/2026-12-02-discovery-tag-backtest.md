# Discovery tags: first backtest (2026-12-02)

Research record, not investment advice. Method: ADR 0067 (tags), ADR 0021 (screen replay),
endpoint `/dev/backtest/discovery-tags?from=2019-01-01&to=2026-08-31&step=5&horizons=5,20,60&topN=10`.
Run once on the dev profile against the local database, after the split and bonus adjustment of
ADR 0068 (22 ACTIVE factors, TECHM re-synced). 2,429 shares, 381 signal dates, 2.55 million
samples, 107 s.

- Entry at the next session's open, exit at the close h sessions after the signal.
- Excess is the return minus NIFTY over the same window.
- **Gross of costs.**
- "All matches" is every tagged share; "top 10" is the 10 best discovery scores per date (for
  relative strength: the 10 highest relative strengths).
- The control `all-eligible` is every share that passed the screener guards, so a tag only adds
  something if it beats the control, not just NIFTY.

## All matches (mean excess % / hit rate % / median excess %)

| Tag | 5 sessions | 20 sessions | 60 sessions | Samples (h20) |
|---|---|---|---|---|
| Control: all eligible shares | -0.02 / 44.8 / -0.53 | 0.43 / 46.1 / -0.88 | 2.16 / 46.7 / -1.39 | 377,436 |
| momentum-breakout | -0.59 / 42.2 / -1.22 | 0.72 / 47.0 / -0.95 | 3.16 / 47.9 / -0.99 | 5,093 |
| **pullback-continuation** | 0.26 / 47.1 / -0.31 | **1.53 / 50.4 / 0.10** | **4.16 / 52.0 / 0.85** | 51,583 |
| relative-strength-leadership | -0.10 / 45.2 / -0.69 | 0.77 / 46.3 / -1.12 | 3.25 / 46.8 / -1.66 | 37,916 |
| volume-expansion | -0.38 / 41.1 / -1.18 | 0.30 / 44.6 / -1.40 | 2.05 / 45.7 / -1.94 | 26,938 |
| 52w-high-momentum | -0.25 / 44.3 / -0.75 | 1.00 / 48.0 / -0.50 | 3.75 / 49.9 / -0.04 | 11,536 |
| potential-trend-reversal | 0.58 / 50.7 / 0.15 | 1.46 / 49.8 / -0.15 | 2.35 / 47.8 / -0.71 | 834 |

## Top 10 per date, 20 sessions, mean excess % by year

| Tag | 2019 | 2020 | 2021 | 2022 | 2023 | 2024 | 2025 | 2026 |
|---|---|---|---|---|---|---|---|---|
| Control (best 10 discovery scores) | -1.91 | 1.36 | 3.78 | -0.47 | 2.12 | -1.74 | 0.11 | 0.70 |
| pullback-continuation | -0.17 | 1.13 | 3.68 | 1.82 | 3.31 | 1.60 | -0.19 | 1.14 |
| relative-strength-leadership | -4.40 | 0.36 | 7.14 | -3.51 | 2.10 | 0.30 | -2.16 | 1.86 |
| momentum-breakout | -3.51 | 2.08 | 3.79 | -1.32 | 1.81 | -2.23 | -0.37 | 1.00 |

## Reading

- **The average share is the bar to beat, and it already "beats" NIFTY on the mean** (+0.43% at 20
  sessions) while losing on the median (-0.88%) and in 54% of samples. A few big winners pull the
  mean up; survivorship bias adds to that. Mean excess alone overstates every tag.
- **Only pullback-continuation beats the control on every measure**: higher mean, a positive median
  and a hit rate at or above 50% at 20 and 60 sessions, and positive in 6 of 8 years in the top-10
  variant. The edge is small: a median of +0.10% at 20 sessions is easily eaten by costs.
- **Volume expansion is worse than the average share** at every horizon.
- **Relative-strength leadership does not help as a one-day tag.** The top decile's median is
  below the control's, and the 10 strongest shares per date have the worst median of all (-4.46% at
  60 sessions, hit rate 42.8%). This is not the same rule as the relative-strength-leaders portfolio
  (ADR 0022/0023, 120-session hold, ATR stop, regime filter), which this run does not test.
- **The discovery score does not pick better shares.** The 10 best scores per date have a lower
  median than the average share (-1.19% vs -0.88% at 20 sessions).
- Breakout and 52-week-high tags sit between the control and pullback. Neither has a positive
  median.

## Caveats
- Gross of costs. Delivery costs per round trip (see `CostModel`) are larger than most of the
  differences above at 5 and 20 sessions.
- Survivorship bias: today's listed shares only (ADR 0068: no free source for delisted shares).
- Splits and bonuses are adjusted only where detected and confirmed (ADR 0068); 31 unconfirmed and
  89 unmatched gaps remain, and samples with a one-day move over 40% are dropped.
- Holding periods overlap, so samples are not independent; hit rates near 50% are within noise.
- The tag thresholds were chosen before this run (ADR 0067) and were not tuned on it. Tuning them
  now would turn this period into in-sample data.

## Decision
- No tag is evidence of an edge on its own. The radar keeps saying "Not validated".
- pullback-continuation is the only candidate worth a pre-registered strategy version through the
  gate (ADR 0042), with costs. Write its specification before running it.
- Revisit ranking by discovery score: on this evidence it ranks no better than chance.
