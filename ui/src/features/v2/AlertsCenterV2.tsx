import { RecommendationActivityPanel } from "./RecommendationActivityPanel";
import { SimulationResearchPanel } from "./SimulationResearchPanel";
import { useState } from "react";
import { useMarkNotificationsRead, useNotifications } from "@/api/queries";
import { istWhen } from "./jobs-format";
import "./operations-center-v2.css";
import "./recommendation-workspace.css";

const severities = ["CRITICAL", "HIGH", "WARNING", "INFO"] as const;

export function AlertsCenterV2() {
  const inbox = useNotifications();
  const mark = useMarkNotificationsRead();
  const [unreadOnly, setUnreadOnly] = useState(false);
  const [severity, setSeverity] = useState("ALL");
  const [category, setCategory] = useState("ALL");
  const [search, setSearch] = useState("");
  const [focused, setFocused] = useState(() => {
    const id = Number(new URLSearchParams(window.location.search).get("recommendation"));
    return Number.isSafeInteger(id) && id > 0 ? id : null;
  });
  const recent = inbox.data?.items ?? [];
  const items = recent.filter(
    (item) =>
      (!unreadOnly || item.readAt === null) &&
      (severity === "ALL" || item.severity === severity) &&
      (category === "ALL" ||
        (category === "RESEARCH") === item.kind.startsWith("RECOMMENDATION_")) &&
      (focused === null || item.link === `/v2/alerts?recommendation=${String(focused)}`) &&
      (item.message + " " + item.kind).toLowerCase().includes(search.trim().toLowerCase()),
  );
  return (
    <div className="oc">
      <header className="oc-top">
        <div>
          <div className="oc-crumb">AURATRADE / NOTIFICATIONS</div>
          <h1>Alerts Center</h1>
          <p className="oc-muted">Recommendation changes, risk advisories and account notifications.</p>
        </div>
      </header>
      <div className="rw rw-alert-workspace">
        <div className="rw-kpis rw-alert-kpis" aria-label="Recent notification summary">
          <button
            type="button"
            className="rw-kpi"
            aria-pressed={severity === "ALL"}
            onClick={() => {
              setSeverity("ALL");
            }}
          >
            <small>Unread inbox</small>
            <b>{inbox.data?.unread ?? "—"}</b>
          </button>
          {severities.map((value) => (
            <button
              type="button"
              className="rw-kpi"
              key={value}
              aria-pressed={severity === value}
              onClick={() => {
                setSeverity(value);
              }}
            >
              <span className={`oc-inbox-severity oc-inbox-${value.toLowerCase()}`}>{value}</span>
              <b>{inbox.isSuccess ? recent.filter((item) => item.severity === value).length : "—"}</b>
            </button>
          ))}
        </div>
        <section className="rw-card" aria-label="Notification inbox">
          <div className="rw-toolbar">
            <h2>Notification inbox</h2>
            <button
              type="button"
              disabled={mark.isPending || !inbox.data?.unread}
              onClick={() => {
                mark.mutate(undefined);
              }}
            >
              Mark all read
            </button>
          </div>
          <p className="rw-muted">Severity counts cover the recent records returned by the inbox.</p>
          <div className="rw-toolbar rw-filters">
            <label>
              <input
                type="checkbox"
                checked={unreadOnly}
                onChange={(event) => {
                  setUnreadOnly(event.target.checked);
                }}
              />
              Unread only
            </label>
            <label>
              Category{" "}
              <select
                value={category}
                onChange={(event) => {
                  setCategory(event.target.value);
                }}
              >
                <option value="ALL">All notifications</option>
                <option value="RESEARCH">Recommendation alerts</option>
                <option value="ACCOUNT">Account and platform</option>
              </select>
            </label>
            <label>
              Search{" "}
              <input
                value={search}
                placeholder="Stock or message"
                onChange={(event) => {
                  setSearch(event.target.value);
                }}
              />
            </label>
            <label>
              Severity{" "}
              <select
                value={severity}
                onChange={(event) => {
                  setSeverity(event.target.value);
                }}
              >
                <option value="ALL">All severities</option>
                {severities.map((value) => (
                  <option key={value} value={value}>
                    {value}
                  </option>
                ))}
              </select>
            </label>
          </div>
          {focused !== null && (
            <div className="rw-toolbar">
              <span>Recommendation #{focused}</span>
              <button
                type="button"
                onClick={() => {
                  setFocused(null);
                }}
              >
                Show all recommendations
              </button>
            </div>
          )}
          {inbox.isPending && <p role="status">Loading notifications…</p>}
          {inbox.isError && <p role="alert">Notification inbox unavailable.</p>}
          {mark.isError && <p role="alert">Could not update notification status.</p>}
          {inbox.isSuccess && items.length === 0 && <p className="rw-empty">No matching notifications.</p>}
          <ul className="rw-alert-list">
            {items.map((item) => (
              <li key={item.id} className={item.readAt === null ? "rw-unread" : ""}>
                <div className="rw-toolbar">
                  <span className={`oc-inbox-severity oc-inbox-${item.severity.toLowerCase()}`}>
                    {item.severity}
                  </span>
                  <strong>{item.kind.replaceAll("_", " ")}</strong>
                  {item.readAt === null && <span className="rw-new">Unread</span>}
                  <small>{istWhen(item.createdAt)}</small>
                </div>
                <p>{item.message}</p>
                <div className="rw-toolbar">
                  {item.link && <a href={item.link}>Open details</a>}
                  {item.readAt === null && (
                    <button
                      type="button"
                      disabled={mark.isPending}
                      onClick={() => {
                        mark.mutate(item.id);
                      }}
                    >
                      Mark read
                    </button>
                  )}
                </div>
              </li>
            ))}
          </ul>
        </section>
      </div>
      <RecommendationActivityPanel />
      <details className="rw-discovery">
        <summary>Historical simulation research</summary>
        <SimulationResearchPanel mode="alerts" />
      </details>
    </div>
  );
}
