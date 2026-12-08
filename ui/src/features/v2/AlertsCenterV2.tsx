import { RecommendationActivityPanel } from "./RecommendationActivityPanel";
import { SimulationResearchPanel } from "./SimulationResearchPanel";
import { useState } from "react";
import { useMarkNotificationsRead, useNotifications } from "@/api/queries";
import { istWhen } from "./jobs-format";
import "./operations-center-v2.css";

export function AlertsCenterV2() {
  const inbox = useNotifications();
  const mark = useMarkNotificationsRead();
  const [unreadOnly, setUnreadOnly] = useState(false);
  const items = (inbox.data?.items ?? []).filter((item) => !unreadOnly || item.readAt === null);
  return (
    <div className="oc">
      <header className="oc-top">
        <div>
          <div className="oc-crumb">AURATRADE / NOTIFICATIONS</div>
          <h1>Alerts Center</h1>
        </div>
      </header>
      <RecommendationActivityPanel />
      <SimulationResearchPanel mode="alerts" />
      <section className="oc-panel" aria-label="Notification inbox">
        <div className="oc-panel-body">
          <p className="oc-muted">Account and platform notifications from the authenticated inbox.</p>
          <label>
            <input
              type="checkbox"
              checked={unreadOnly}
              onChange={(event) => {
                setUnreadOnly(event.target.checked);
              }}
            />{" "}
            Unread only
          </label>
          <button
            type="button"
            className="oc-btn"
            disabled={mark.isPending || !inbox.data?.unread}
            onClick={() => {
              mark.mutate(undefined);
            }}
          >
            Mark all read
          </button>
          {inbox.isPending && <p role="status">Loading notifications…</p>}
          {inbox.isError && <p role="alert">Notification inbox unavailable.</p>}
          {mark.isError && <p role="alert">Could not update notification status.</p>}
          {inbox.isSuccess && items.length === 0 && <p>No matching notifications.</p>}
          <ul className="oc-list">
            {items.map((item) => (
              <li key={item.id} className="oc-alert">
                <strong>{item.kind.replaceAll("_", " ")}</strong>
                <p>{item.message}</p>
                <span className="oc-muted">{istWhen(item.createdAt)}</span>
                {item.link && (
                  <a href={item.link} className="oc-btn">
                    Open details
                  </a>
                )}
                {item.readAt === null && (
                  <button
                    type="button"
                    className="oc-btn"
                    disabled={mark.isPending}
                    onClick={() => {
                      mark.mutate(item.id);
                    }}
                  >
                    Mark read
                  </button>
                )}
              </li>
            ))}
          </ul>
        </div>
      </section>
    </div>
  );
}
