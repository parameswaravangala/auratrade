import { Bell } from "lucide-react";
import { useState } from "react";
import { useMarkNotificationsRead, useNotifications } from "@/api/queries";
import { istDayMonth, istHm } from "@/lib/time";
import "./auth.css";

/** The signed-in user's in-app notifications (ADR 0079), newest first. */
export function NotificationBell({ className }: { className?: string }) {
  const inbox = useNotifications();
  const mark = useMarkNotificationsRead();
  const [open, setOpen] = useState(false);
  const unread = inbox.data?.unread ?? 0;

  return (
    <div className="notif">
      <button
        type="button"
        className={className}
        aria-label={unread > 0 ? `Notifications, ${String(unread)} unread` : "Notifications"}
        aria-expanded={open}
        onClick={() => {
          setOpen(!open);
        }}
      >
        <Bell size={18} />
        {unread > 0 && <span className="notif-count">{unread > 9 ? "9+" : unread}</span>}
      </button>
      {open && (
        <div className="notif-pop" role="region" aria-label="Notifications list">
          <div className="notif-head">
            <b>Notifications</b>
            {unread > 0 && (
              <button
                type="button"
                className="notif-link"
                onClick={() => {
                  mark.mutate(undefined);
                }}
              >
                Mark all read
              </button>
            )}
          </div>
          {inbox.isError && <p className="auth-error">Notifications could not be loaded.</p>}
          {inbox.data?.items.length === 0 && <p className="auth-muted">Nothing yet.</p>}
          <ol className="notif-list">
            {inbox.data?.items.map((n) => (
              <li key={n.id} className={n.readAt ? "notif-read" : undefined}>
                <span className="auth-muted">
                  {istDayMonth(new Date(n.createdAt))} {istHm(new Date(n.createdAt))} IST
                </span>
                <p>{n.message}</p>
                <span className="notif-actions">
                  {n.link && (
                    <a
                      href={n.link}
                      onClick={() => {
                        if (!n.readAt) mark.mutate(n.id);
                      }}
                    >
                      Open
                    </a>
                  )}
                  {!n.readAt && (
                    <button
                      type="button"
                      className="notif-link"
                      onClick={() => {
                        mark.mutate(n.id);
                      }}
                    >
                      Mark read
                    </button>
                  )}
                </span>
              </li>
            ))}
          </ol>
        </div>
      )}
    </div>
  );
}
