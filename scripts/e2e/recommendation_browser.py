"""Real Chromium + authenticated API + disposable Postgres acceptance test.

All observations and recommendations are synthetic, isolated test fixtures. This
does not assert the live scanner, broker, or market-data provider is functioning.
"""
import os
import subprocess
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

BASE = os.environ.get("E2E_BASE", "http://127.0.0.1:5173")
# CI uses the compose project; a local run can name its own disposable container instead.
DB = os.environ.get("E2E_DB_CONTAINER")
OUT = Path("browser-evidence")
OUT.mkdir(exist_ok=True)


def sql(statement):
    return subprocess.run(
        [*(["docker", "exec", "-i", DB] if DB
           else ["docker", "compose", "-p", "aura-browser-test", "exec", "-T", "db"]),
         "psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "aura", "-d", "auratrade", "-At"],
        input=statement, text=True, check=True, capture_output=True,
    ).stdout.strip()


def seed():
    sql("""
    DO $fixture$
    DECLARE inst bigint; run_id bigint; rec bigint; s date := current_date;
            t timestamptz := now() - interval '1 minute';
            sym text; mode text; sid text; plan jsonb; source text;
    BEGIN
      FOR mode IN SELECT unnest(ARRAY['SWING','INTRADAY']) LOOP
        sym := 'E2E' || mode;
        sid := 'browser-test-' || lower(mode);
        source := CASE WHEN mode='SWING' THEN 'upstox' ELSE 'UPSTOX_LIVE' END;
        INSERT INTO instrument(exchange,trading_symbol,series,segment,instrument_type,
          tick_size,lot_size,first_seen_on,last_seen_on)
        VALUES ('NSE',sym,'EQ','EQ','EQ',0.05,1,s-1,s) RETURNING id INTO inst;
        INSERT INTO strategy_version(strategy_id,version,name,description,descriptor,parameters,registered_at)
        VALUES (sid,'1.0.0',sym,'Isolated browser fixture',jsonb_build_object('style',mode),'{}',t);
        IF mode='SWING' THEN
          plan := '{"entry":{"type":"BUY_STOP","trigger":100,"maxPrice":105,"validSessions":3},
            "stop":90,"stopReason":"Fixture stop","targets":[{"rMultiple":2,"fraction":1}],
            "trailing":{"type":"NONE"},"invalidation":{"level":96,"reason":"Fixture close below"},
            "maxHoldSessions":5}';
        ELSE
          plan := jsonb_build_object('signalType','VWAP_RECLAIM','entry',100,'maxEntry',101,
            'stop',95,'target',110,'invalidation',96,'validUntil',t+interval '15 minutes');
        END IF;
        INSERT INTO strategy_run(strategy_id,strategy_version,session_date,status,provider,
          universe_scope,universe_count,universe_hash,data_as_of,regime_read_seq,
          canonical_inputs,input_hash,idempotency_key,evaluation_count,covered_count,
          passed_count,partial_count,failed_count,not_evaluated_count,skipped_count,error_count,
          coverage_pct,app_version,started_at,completed_at)
        VALUES (sid,'1.0.0',s,'COMPLETED',source,
          CASE WHEN mode='SWING' THEN 'ALL_EQ' ELSE 'NIFTY500' END,
          CASE WHEN mode='SWING' THEN 1 ELSE 500 END,repeat('0',64),s,0,'{}',
          repeat('0',64),encode(sha256(convert_to(sid,'UTF8')),'hex'),
          CASE WHEN mode='SWING' THEN 1 ELSE 500 END,
          CASE WHEN mode='SWING' THEN 1 ELSE 500 END,1,0,
          CASE WHEN mode='SWING' THEN 0 ELSE 499 END,0,0,0,100,'test',t-interval '1 minute',t)
        RETURNING id INTO run_id;
        INSERT INTO strategy_evaluation(run_id,instrument_id,symbol,evaluation_status,score,explanation,trade_plan)
        VALUES (run_id,inst,sym,'PASSED',80,'Synthetic browser-test decision evidence',plan);
        IF mode='INTRADAY' THEN
          INSERT INTO intraday_run_window(run_id,window_start,window_end,membership_date,candle_source)
          VALUES (run_id,t-interval '1 minute',t,s,source);
          INSERT INTO intraday_evaluation_evidence(run_id,instrument_id,candle_time,observed_at,
            open,high,low,close,volume,volume_complete,evidence)
          VALUES (run_id,inst,t-interval '1 minute',t,99,101,98,100,1000,true,'{}');
        END IF;
        INSERT INTO recommendation(strategy_id,strategy_version,instrument_id,style,signal_session,
          signal_type,setup_key,first_published_at)
        VALUES (sid,'1.0.0',inst,mode,s,
          CASE WHEN mode='INTRADAY' THEN 'VWAP_RECLAIM' END,
          CASE WHEN mode='INTRADAY' THEN 'VWAP_RECLAIM:'||s::text ELSE s::text END,t)
        RETURNING id INTO rec;
        INSERT INTO recommendation_revision(recommendation_id,revision,run_id,instrument_id,state,
          session_date,candle_time,observed_at,published_at,valid_until,change_reason,event_key,rank_in_run,warnings)
        VALUES (rec,1,run_id,inst,'PUBLISHED',s,
          CASE WHEN mode='INTRADAY' THEN t-interval '1 minute' END,t,t,t+interval '15 minutes',
          'NEW',repeat('a',64),1,'["UNCALIBRATED"]');
      END LOOP;
    END;
    $fixture$;
    """)
    return int(sql("select id from recommendation where style='SWING' and strategy_id='browser-test-swing';"))


def invalidate(rec):
    # Real schema guards and outbox triggers run. The test deliberately supplies a
    # synthetic observation; it is not a test of provider provenance or dispatch.
    sql(f"""
    BEGIN;
    INSERT INTO recommendation_market_evidence(recommendation_id,evaluated_revision,provider,
      source_event_key,observation_kind,observed_at,received_at,assessed_at,price,
      source_verified,coverage_complete,decision,reason)
    VALUES ({rec},1,'upstox','browser-test-close','DAILY_CLOSE',now(),now(),now(),95,
      true,true,'INVALIDATED','Synthetic browser-test close');
    INSERT INTO recommendation_revision(recommendation_id,revision,run_id,instrument_id,state,
      session_date,observed_at,published_at,valid_until,change_reason,event_key,rank_in_run,warnings,
      market_evidence_id)
    SELECT p.recommendation_id,2,p.run_id,p.instrument_id,'INVALIDATED',p.session_date,
      now(),now(),p.valid_until,'INVALIDATED',repeat('b',64),1,p.warnings,e.id
    FROM recommendation_revision p JOIN recommendation_market_evidence e
      ON e.recommendation_id=p.recommendation_id
    WHERE p.recommendation_id={rec} AND p.revision=1;
    INSERT INTO user_notification(user_id,kind,message,link,created_at,recommendation_event_id)
    SELECT u.id,'RECOMMENDATION_REVISED','E2ESWING: INVALIDATED (synthetic browser test)',
      '/v2/alerts?recommendation='||o.recommendation_id::text,now(),o.id
    FROM recommendation_outbox o CROSS JOIN app_user u
    WHERE o.recommendation_id={rec} AND o.revision=2 AND u.username='browser-owner';
    COMMIT;
    """)


def login(context):
    csrf = context.request.get(BASE + "/api/v1/auth/csrf")
    assert csrf.ok, csrf.status
    token = next(c["value"] for c in context.cookies() if c["name"] == "XSRF-TOKEN")
    response = context.request.post(
        BASE + "/api/v1/auth/login",
        form={"username": "browser-owner", "password": os.environ["E2E_PASSWORD"]},
        headers={"X-XSRF-TOKEN": token},
    )
    assert response.status == 204, f"Login returned {response.status}"
    assert context.request.get(BASE + "/api/v1/auth/me").ok


def main():
    rec = seed()
    with sync_playwright() as p:
        browser = p.chromium.launch(channel=os.environ.get("E2E_CHANNEL"))
        context = browser.new_context(viewport={"width": 1600, "height": 900})
        page = context.new_page()
        context.tracing.start(screenshots=True, snapshots=True, sources=True)
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        try:
            assert context.request.get(BASE + "/api/v1/recommendations/current?style=SWING").status == 401
            login(context)
            page.goto(BASE + "/v2/opportunities?horizon=swing")
            workspace = page.get_by_role("region", name="Published strategy recommendations")
            expect(workspace.get_by_role("button", name="E2ESWING", exact=True)).to_be_visible(timeout=30000)
            expect(workspace.get_by_text("₹120.00", exact=True).first).to_be_visible()
            page.screenshot(path=OUT / "01-swing.png", full_page=True)
            workspace.get_by_role("button", name="View All Recommendations").click()
            expect(workspace.get_by_role("heading", name="All Swing Recommendations")).to_be_visible()
            workspace.get_by_role("button", name="View Full Analysis").click()
            expect(workspace.get_by_role("heading", name="Rationale & decision evidence")).to_be_visible()
            expect(workspace.get_by_text("Synthetic browser-test decision evidence", exact=True)).to_be_visible()
            page.screenshot(path=OUT / "02-analysis.png", full_page=True)
            invalidate(rec)
            expect(workspace.get_by_role("complementary", name="Selected recommendation")
                   .get_by_text("invalidated", exact=True).first).to_be_visible(timeout=45000)
            expect(workspace.get_by_role("heading", name="E2ESWING NSE")).to_be_visible()
            workspace.get_by_role("button", name="Opportunity lifecycle").click()
            expect(workspace.get_by_role("button", name="E2ESWING", exact=True)).to_be_visible()
            page.screenshot(path=OUT / "03-lifecycle.png", full_page=True)
            page.get_by_role("link", name="Intraday Opportunities").click()
            expect(workspace.get_by_role("button", name="E2EINTRADAY", exact=True)).to_be_visible()
            expect(workspace.get_by_role("button", name="E2ESWING", exact=True)).to_have_count(0)
            page.screenshot(path=OUT / "04-intraday.png", full_page=True)
            page.goto(BASE + f"/v2/alerts?recommendation={rec}")
            inbox = page.get_by_role("region", name="Notification inbox")
            expect(inbox.get_by_text("E2ESWING: INVALIDATED (synthetic browser test)")).to_be_visible()
            inbox.get_by_label("Severity").select_option("CRITICAL")
            expect(inbox.get_by_text("E2ESWING: INVALIDATED (synthetic browser test)")).to_be_visible()
            inbox.get_by_role("button", name="Mark read", exact=True).click()
            inbox.get_by_label("Unread only").check()
            expect(inbox.get_by_text("No matching notifications.")).to_be_visible()
            page.screenshot(path=OUT / "05-alerts.png", full_page=True)
            page.reload()
            expect(page.get_by_role("region", name="Notification inbox")).to_be_visible()
            assert not errors, errors
            print("PASS: authenticated browser, swing and intraday separation, full analysis, persisted invalidation, alert severity, mark-read and reload")
        except Exception:
            page.screenshot(path=OUT / "failure.png", full_page=True)
            raise
        finally:
            context.tracing.stop(path=OUT / "trace.zip")
            browser.close()


if __name__ == "__main__":
    main()
