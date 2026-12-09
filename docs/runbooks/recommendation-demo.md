# Actual-platform recommendation demo

This is a research-only demonstration on the normal AuraTrade runtime, not historical simulation or broker execution. Use the existing live provider, EOD jobs, database and authenticated owner account. Never inject fake production prices or recommendations to make the demo look successful.

## Enable the demo services

Use the following explicit Spring properties on the normal backend (for example, in a local configuration override or Spring Boot application arguments):

- `auratrade.jobs.enabled=true`
- `auratrade.intelligence.intraday.enabled=true`
- `auratrade.intelligence.swing.enabled=true`
- `auratrade.intelligence.recommendation-alerts.enabled=true`
- `auratrade.realtime.enabled=true`
- `auratrade.realtime.broadcast-enabled=true`

The new swing and inbox schedulers are opt-in and excluded from the simulation profile. The existing market-data provider authentication, live feed and EOD prerequisites must be configured separately. Do not enable account autonomy or actual broker execution for this demo.

## Demonstrate

1. Verify feed health, market calendar, current NIFTY 500 membership, completed candles and EOD data readiness. A missing prerequisite is an explicit demo blocker, not permission to publish fabricated opportunities.
2. Run the normal EOD strategy job. The swing runtime selects the latest complete stored run for each registered EOD swing strategy and attempts its top five passing evaluations. It also reconciles existing swing expiry and withdrawal.
3. During a covered regular market session, observe the opt-in intraday research scheduler. It publishes only eligible fully covered runs, subject to existing regime and plan gates.
4. Open `/v2/opportunities` and switch between Swing and Intraday. The published-strategy panel uses `GET /api/v1/recommendations/current`, not the legacy discovery/signal list. Filter by persisted lifecycle state; entry, stop, targets, timestamps and warnings come from the stored plan and revision. Confidence is uncalibrated.
5. Open `/v2/alerts` or the notification bell as an active owner. The dispatcher claims committed outbox events and writes one private inbox item per owner and revision. Retry does not duplicate the item. The link opens the recommendation's immutable revision history. The UI polls the inbox and listens to existing recommendation refresh events.
6. Inspect the original and revised plan, evidence trace, invalidation reason and expiry. A triggered research recommendation is not evidence of an executed order.
7. Verify restart/retry and duplicate prevention using the existing integration tests and a controlled development database. Do not force a real market event.

## Acceptance gates still outstanding

- Green CI for the new code and database migration, followed by a live founder-machine demonstration.
- Swing monitoring handles explicit unresolved feed gaps and confirmed previous-session daily-close invalidation. Confirmed first-session opening prices may establish a delayed research trigger for NEXT_OPEN or BUY_STOP within the plan's bounds, only if still active. A delayed trigger carries DELAYED_OPEN_CONFIRMATION and cannot establish a fill. Same-day provisional bars, expired setups, unknown corporate-action readiness and above-cap prices cannot produce these transitions. Real-time verified swing opening and intraday buy-stop crossing coverage remain outstanding.
- Verify live intraday material revisions from a newer fully covered top-five run of the same setup and eligible recorded regime. Minimum five minutes between observed and published revisions; at least one price-level change of 25% of prior planned entry-to-stop risk; no lower stop/invalidation or wider maximum-entry risk. Original expiry remains fixed, replay is excluded, and terminal recommendations never reopen. Advisory-only warning changes and calibration do not revise the plan. These are provisional research controls, not calibrated performance claims.
- Verify negative material-event reaction advisories for active live intraday recommendations. Completed matching runs, post-publication negative benchmark-adjusted material movement, and event trace are required. The advisory is deduplicated per owner, recommendation and trace; it does not change the plan or assert causation. Swing monitoring now uses the same recorded material-event and benchmark policies, with a 30-second polling interval and no lifecycle mutation. Verify both styles using actual paired NIFTY and stock minute candles. Approved news-driven revisions remain outstanding.
- Verify alert severity from persisted event states: invalidated is critical; stale, withdrawn, triggered, news risk and regime change are high; material revision is warning; entry proximity, new and expired are informational. The inbox severity filter is independent of the unread filter.
- Verify EOD regime-change advisories: active setups with a pinned complete NIFTY trend snapshot are compared against the latest known reading for the expected closed trading session, with identical methodology, index, source and adjustment. A changed state produces one advisory per owner and snapshot pair; missing, incomplete, future or reconstructed replay evidence cannot produce a change advisory. Intraday regime classification is not implemented by this feature.
- Verify the entry-proximity advisory during a regular session: a fresh mapped quote within 0.5% below a published buy-stop entry creates one advisory per owner and revision. A gap, stale quote or price at/above the trigger cannot create this advisory. The threshold is provisional; this is sampled research information, not entry confirmation. NEXT_OPEN swing plans are excluded.
- User-specific subscription/recipient policy beyond active owners, if needed.
- Complete cross-screen acceptance including reconnect/restart and terminal lifecycle transitions. No production claims until evidence exists.

No historical simulation engine changes are required to complete this demonstration.
