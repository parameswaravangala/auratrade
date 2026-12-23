"""Operations Center administration in a real browser, against the real backend and a disposable database.

Synthetic accounts, candles and a synthetic "circular" only. It checks the workflow, not real data: the 2027
rows below are test values and say nothing about the exchange's calendar.
"""
import os

from playwright.sync_api import expect, sync_playwright

from recommendation_browser import BASE, OUT, login, sql

PDF = b"%PDF-1.4\n% synthetic browser-test document, not an exchange circular\n%%EOF\n"
YEAR = int(sql("select extract(year from now() at time zone 'Asia/Kolkata')::int + 1"))


def seed():
    return sql("""
    WITH i AS (
      INSERT INTO instrument (exchange, segment, trading_symbol, series, instrument_type, name, isin,
        tick_size, lot_size, first_seen_on, last_seen_on)
      VALUES ('NSE','EQ','E2EADMIN','EQ','EQ','E2E ADMIN LTD','INE000A01004',0.05,1,current_date,current_date)
      RETURNING id),
    k AS (
      INSERT INTO instrument_provider_key (provider, provider_key, instrument_id, first_seen_on, last_seen_on)
      SELECT 'UPSTOX', 'NSE_EQ|E2EADMIN', id, current_date, current_date FROM i RETURNING 1),
    a AS (
      INSERT INTO paper_account (name, screen, initial_capital, cash, max_positions, risk_per_trade,
        max_position, atr_multiple, max_hold_sessions, regime_filter, slippage_bps, go_live_criteria,
        started_on, created_at)
      SELECT n, 'relative-strength-leaders', 1000000, 351604.57, 10, 0.01, 0.20, 3, 120, true, 5,
        'synthetic', '2026-12-04', now() FROM (VALUES ('e2e-one'), ('e2e-two'), ('e2e-evidence')) v(n)
      RETURNING id, name),
    p AS (
      INSERT INTO paper_test_eligibility (account_id, purpose, granted_by, note)
      SELECT id, 'PAPER_TEST', 'e2e', 'synthetic' FROM a WHERE name = 'e2e-evidence' RETURNING 1),
    o AS (
      INSERT INTO paper_order (account_id, instrument_id, symbol, side, quantity, reason, signal_date,
        fill_date, status, created_at)
      SELECT a.id, i.id, 'E2EADMIN', 'BUY', 100, 'ENTRY', '2026-12-04', '2026-12-07', 'FILLED', now()
      FROM a, i RETURNING 1),
    h AS (
      INSERT INTO paper_position (account_id, instrument_id, symbol, quantity, entry_price, entry_date,
        entry_costs, stop_price, sessions_held)
      SELECT a.id, i.id, 'E2EADMIN', 100, 500, '2026-12-07', 60, 470, 5 FROM a, i RETURNING 1),
    e AS (
      INSERT INTO paper_equity (account_id, session_date, cash, equity, positions)
      SELECT id, '2026-12-04', 351604.57, 1000000, 1 FROM a RETURNING 1),
    c AS (
      INSERT INTO candle (instrument_id, bar_interval, source, ts, open, high, low, close, volume, ingested_at)
      SELECT i.id, 'DAY', 'UPSTOX', d::timestamp AT TIME ZONE 'Asia/Kolkata', 100, 101, 99, 100, 1000, now()
      FROM i, (VALUES ('2026-12-07'), ('2026-12-08'), ('2026-12-11')) v(d) RETURNING 1)
    SELECT string_agg(name || '=' || id, ',' ORDER BY id) FROM a;
    """)


def rows(account):
    return sql(f"""select concat_ws('|', (select count(*) from paper_order where account_id={account}),
      (select count(*) from paper_position where account_id={account}),
      (select count(*) from paper_equity where account_id={account}),
      (select cash from paper_account where id={account}))""")


def reset(page, ids):
    page.get_by_role("radio", name="All eligible accounts").check()
    page.get_by_role("button", name="Preview impact").click()
    impact = page.get_by_role("table", name="Reset impact")
    expect(impact.get_by_role("row", name="e2e-one")).to_contain_text("3,51,604.57")
    expect(impact.get_by_role("row", name="e2e-evidence")).to_contain_text("protected")
    page.screenshot(path=OUT / "10-reset-preview.png", full_page=True)
    form = page.get_by_role("form", name="Confirm reset")
    label = form.get_by_text("Type RESET").inner_text().strip()
    text = label.removeprefix("Type ").splitlines()[0].strip()
    form.get_by_label("Reason").fill("synthetic browser test")
    form.get_by_label(label).fill(text)
    form.get_by_label("Your password").fill("not the password")
    form.get_by_role("button").click()
    expect(page.get_by_role("alert")).to_be_visible()
    assert rows(ids["e2e-one"]) == "1|1|1|351604.57", "a wrong password changed something"
    form.get_by_label("Your password").fill(os.environ["E2E_PASSWORD"])
    form.get_by_role("button").click()
    operation = page.get_by_role("article", name="Reset 1")
    expect(operation.get_by_text("waiting for you to resume")).to_be_visible(timeout=60000)
    expect(operation.get_by_text("balances and counts match")).to_be_visible()
    assert rows(ids["e2e-one"]) == rows(ids["e2e-two"]) == "0|0|0|1000000.00"
    assert rows(ids["e2e-evidence"]) == "1|1|1|351604.57", "the protected account changed"
    page.screenshot(path=OUT / "11-reset-done.png", full_page=True)
    # The recovery path: put everything back, release, then reset one account and resume it.
    operation.get_by_label("Password to restore").fill(os.environ["E2E_PASSWORD"])
    operation.get_by_role("button", name="Restore backup").click()
    expect(operation.get_by_text("Backup restored")).to_be_visible()
    assert rows(ids["e2e-one"]) == "1|1|1|351604.57", "the restore is not exact"
    operation.get_by_role("button", name="Release hold").click()
    expect(operation.get_by_text("hold released")).to_be_visible()

    page.get_by_role("radio", name="Selected accounts").check()
    page.get_by_role("checkbox", name="e2e-two").check()
    page.get_by_role("button", name="Preview impact").click()
    text = form.get_by_text("Type RESET").inner_text().strip()
    form.get_by_label("Reason").fill("synthetic single reset")
    form.get_by_label(text).fill(text.removeprefix("Type ").splitlines()[0].strip())
    form.get_by_label("Your password").fill(os.environ["E2E_PASSWORD"])
    form.get_by_role("button", name="Back up and reset 1 account").click()
    single = page.get_by_role("article", name="Reset 2")
    single.get_by_role("button", name="Resume accounts").click(timeout=60000)
    expect(single.get_by_text("accounts resumed")).to_be_visible()
    assert rows(ids["e2e-one"]) == "1|1|1|351604.57" and rows(ids["e2e-two"]) == "0|0|0|1000000.00"


def backfill(page):
    page.get_by_role("button", name="Market data backfill").click()
    form = page.get_by_role("form", name="Coverage scope")
    form.get_by_label("Symbols").fill("E2EADMIN")
    form.get_by_label("From").fill("2026-12-07")
    form.get_by_label("To", exact=True).fill("2026-12-11")
    form.get_by_role("button", name="Check coverage").click()
    share = page.get_by_role("table", name="Shares with gaps").get_by_role("row", name="E2EADMIN")
    expect(share).to_contain_text("2026-12-09 to 2026-12-10")
    page.screenshot(path=OUT / "12-backfill.png", full_page=True)
    # No provider token in this environment: the plan is shown and the start stays closed.
    expect(page.get_by_role("button", name="Start backfill")).to_be_disabled()
    assert sql("select count(*) from backfill_request") == "0"


def calendar(page):
    page.get_by_role("button", name="Exchange calendar").click()
    form = page.get_by_role("form", name="Calendar import")
    form.get_by_label("Address on nseindia.com").fill("https://example.com/circular.pdf")
    form.get_by_label("Circular number").fill("NSE/CMTR/00000")
    form.get_by_label("Circular date").fill(sql("select (now() at time zone 'Asia/Kolkata')::date"))
    form.get_by_label("Note").fill("synthetic browser test, not an exchange calendar")
    form.get_by_label("Circular PDF").set_input_files(
        dict(name="synthetic.pdf", mimeType="application/pdf", buffer=PDF))
    form.get_by_label("Holidays and announced").fill(f"{YEAR}-03-02, HOLIDAY, SYNTHETIC TEST DAY")
    form.get_by_role("button", name="Check and compare").click()
    expect(page.get_by_text("must be an https address on nseindia.com")).to_be_visible()
    expect(page.get_by_role("button", name=f"Import {YEAR} calendar")).to_have_count(0)
    form.get_by_label("Address on nseindia.com").fill("https://nsearchives.nseindia.com/synthetic-test.pdf")
    form.get_by_role("button", name="Check and compare").click()
    expect(page.get_by_role("table", name="Calendar changes")).to_contain_text("SYNTHETIC TEST DAY")
    go = page.get_by_role("button", name=f"Import {YEAR} calendar")
    expect(go).to_be_disabled()
    page.get_by_label("I compared every row").check()
    go.click()
    expect(page.get_by_text(f"{YEAR} version 1 is in use.")).to_be_visible()
    expect(page.get_by_text("Covered:")).to_contain_text(str(YEAR))
    page.screenshot(path=OUT / "13-calendar.png", full_page=True)


def track_b(page):
    page.get_by_role("button", name="Track B research").click()
    form = page.get_by_role("form", name="Track B switch")
    form.get_by_label("Paper account").select_option(label="e2e-evidence")
    form.get_by_label("Note for the audit log").fill("synthetic")
    form.get_by_role("button", name="Activate").click()
    expect(page.get_by_text("protected paper-test")).to_be_visible()
    form.get_by_label("Paper account").select_option(label="e2e-two")
    form.get_by_role("button", name="Activate").click()
    expect(page.get_by_text("On for e2e-two")).to_be_visible()
    page.screenshot(path=OUT / "14-track-b.png", full_page=True)
    form.get_by_label("Note for the audit log").fill("synthetic off")
    form.get_by_role("button", name="Turn off").click()
    expect(page.get_by_text("Off: proposals are kept as research only.")).to_be_visible()


def main():
    ids = {k: int(v) for k, v in (x.split("=") for x in seed().split(","))}
    with sync_playwright() as p:
        browser = p.chromium.launch(channel=os.environ.get("E2E_CHANNEL"))
        context = browser.new_context(viewport={"width": 1600, "height": 900})
        page = context.new_page()
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        try:
            url = BASE + "/api/v1/owner/portfolio-resets"
            assert context.request.get(url).status == 401
            login(context)
            refused = context.request.post(url + "/preview", data=dict(all=True, accountIds=[]))
            assert refused.status == 403, "a write without the CSRF token must be refused"
            page.goto(BASE + "/v2/operations")
            page.get_by_role("button", name="Administration", exact=True).click()
            reset(page, ids)
            backfill(page)
            calendar(page)
            track_b(page)
            assert not errors, errors
            print("PASS: reset (all, restore, release, single, resume), protected account untouched, gaps and"
                  " closed start without a token, calendar source check and import, Track B switch")
        except Exception:
            page.screenshot(path=OUT / "admin-failure.png", full_page=True)
            raise
        finally:
            browser.close()


if __name__ == "__main__":
    main()
