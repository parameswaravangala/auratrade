import { Link } from "@tanstack/react-router";
import { useState } from "react";
import type { z } from "zod";
import { istHm } from "@/lib/time";
import { type SelfReview, useTrackB } from "./administration-api";

type Review = z.infer<typeof SelfReview>;

/** Sessions that must be counted before OMEGA may change its list for the first time. */
const FIRST = 40;
const PARTS: Record<string, string> = {
  no_jumpers: "leave out shares that already rose 8% or more the day before",
  fresh_only: "count only news that came after the last market close",
  company_only: "count only news about the company itself, not its industry",
};
const inWords = (rule: string) =>
  rule === "plain"
    ? "the list as it is, with no change"
    : rule
        .split("+")
        .map((p) => PARTS[p] ?? p)
        .join("; and ");
const pct = (x: number | null) =>
  x === null ? "not known" : `${x > 0 ? "+" : x < 0 ? "−" : ""}${Math.abs(x * 100).toFixed(2)}%`;
const date = (day: string) =>
  new Date(`${day}T00:00:00Z`).toLocaleDateString("en-IN", {
    weekday: "short",
    day: "numeric",
    month: "short",
    year: "numeric",
    timeZone: "UTC",
  });

/** How OMEGA judges its own list after each session. Research; nothing here places an order. */
export function OmegaReviewPanel() {
  const q = useTrackB();
  const [day, setDay] = useState<string | null>(null);
  const reviews = q.data?.reviews ?? [];
  const newest = reviews[0];
  const shown = reviews.find((r) => r.session === day) ?? newest;
  return (
    <section className="dd-card omegaCard omega-review" aria-label="OMEGA's review">
      <h2 className="dd-h2">OMEGA&apos;s review of its own list</h2>
      <p className="dd-note">
        After each market close OMEGA checks how its morning list did, why picks failed and which big gainers
        it missed. Experiment, not validated. It places no orders.
      </p>
      {q.isPending && <p className="dd-note">Loading the reviews…</p>}
      {q.isError && <p className="dd-error">The reviews could not be loaded.</p>}
      {q.data && !newest && (
        <p className="dd-note">
          No review yet. The first one comes after the close of the first full session that OMEGA reviews. 0
          of {FIRST} sessions are counted so far.
        </p>
      )}
      {newest && <Learning review={newest} />}
      {newest && <Days reviews={reviews} shown={shown?.session} show={setDay} />}
      {shown && <Day review={shown} />}
    </section>
  );
}

function Learning({ review: r }: { review: Review }) {
  const tried = r.tried.filter((t) => t.rule !== "plain");
  return (
    <>
      <h3>What OMEGA is testing</h3>
      <p>
        <b>
          {r.sessions} of {r.nextLook} sessions
        </b>{" "}
        counted before the next decision. OMEGA changes its list only if a change has clearly beaten the
        present list over all of them.
      </p>
      <progress value={r.sessions} max={r.nextLook} aria-label="Sessions counted" />
      <p>
        {r.change
          ? `Last change, on ${date(r.change.day)}: ${inWords(r.change.rule)}. Reason: ${r.change.why}.`
          : "OMEGA has not changed anything by itself yet."}
      </p>
      <div className="omega-review-scroll">
        <table aria-label="Changes being tested">
          <thead>
            <tr>
              <th>Change being tested</th>
              <th>Average difference per session</th>
            </tr>
          </thead>
          <tbody>
            {tried.map((t) => (
              <tr key={t.rule}>
                <td>{inWords(t.rule)}</td>
                <td>{t.lead === null ? "not counted yet" : pct(t.lead)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="dd-note">Plus means better than the list without changes. A few sessions can be luck.</p>
    </>
  );
}

function Days({
  reviews,
  shown,
  show,
}: {
  reviews: Review[];
  shown: string | undefined;
  show: (day: string) => void;
}) {
  return (
    <>
      <h3>Each day</h3>
      <div className="omega-review-scroll">
        <table aria-label="Result of each day">
          <thead>
            <tr>
              <th>Session</th>
              <th>OMEGA&apos;s list</th>
              <th>All shares</th>
              <th>Picks that fell</th>
            </tr>
          </thead>
          <tbody>
            {reviews.map((r) => (
              <tr key={r.session}>
                <td>
                  <button
                    type="button"
                    className="omega-review-day"
                    aria-pressed={r.session === shown}
                    onClick={() => {
                      show(r.session);
                    }}
                  >
                    {date(r.session)}
                  </button>
                </td>
                <td>{pct(r.result)}</td>
                <td>{pct(r.market)}</td>
                <td>
                  {r.picks.filter((p) => p.change < 0).length} of {r.picks.length}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="dd-note">
        Average from the market open to the close. OMEGA&apos;s list is after 0.15% trading costs; all shares
        is before costs.
      </p>
    </>
  );
}

function Day({ review: r }: { review: Review }) {
  const lost = r.picks.filter((p) => p.change < 0);
  const won = r.picks.filter((p) => p.change >= 0);
  return (
    <>
      <h3>{date(r.session)}: picks that fell, and why</h3>
      {lost.length === 0 ? (
        <p>No pick fell.</p>
      ) : (
        <Shares label="Picks that fell" rows={lost} head="Likely reason" empty="no known reason" />
      )}
      {won.length > 0 && (
        <p>Picks that did not fall: {won.map((p) => `${p.symbol} ${pct(p.change)}`).join(", ")}.</p>
      )}
      <h3>Big gainers OMEGA missed, and why</h3>
      {r.missed.length === 0 ? (
        <p>None of the ten biggest gainers was missed.</p>
      ) : (
        <Shares label="Big gainers missed" rows={r.missed} head="Why it was missed" empty="not known" />
      )}
      <p className="dd-note">
        Picks are measured from the open to the close, big gainers from the close before. OMEGA wrote this at{" "}
        {istHm(new Date(r.madeAt))} IST, using fixed rules, so a reason is likely, not certain.
      </p>
    </>
  );
}

function Shares({
  label,
  rows,
  head,
  empty,
}: {
  label: string;
  rows: Review["picks"];
  head: string;
  empty: string;
}) {
  return (
    <div className="omega-review-scroll">
      <table aria-label={label}>
        <thead>
          <tr>
            <th>Share</th>
            <th>Change</th>
            <th>{head}</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((p) => (
            <tr key={p.symbol}>
              <td>
                <Link to="/v2/stocks/$symbol" params={{ symbol: p.symbol }}>
                  {p.symbol}
                </Link>
              </td>
              <td>{pct(p.change)}</td>
              <td>
                {p.why ?? empty}
                {p.headline && (
                  <>
                    <br />
                    <small className="dd-muted">{p.headline}</small>
                  </>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
