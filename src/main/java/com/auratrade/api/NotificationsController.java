package com.auratrade.api;

import com.auratrade.platform.notifications.Notifications;
import com.auratrade.platform.security.CurrentUser;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's own in-app notifications (ADR 0079). */
@RestController
@RequestMapping("/api/v1/notifications")
class NotificationsController {

  private final Notifications notifications;

  NotificationsController(Notifications notifications) {
    this.notifications = notifications;
  }

  record Inbox(int unread, List<Notifications.Notification> items) {}

  @GetMapping
  Inbox inbox(@RequestParam(defaultValue = "30") int limit) {
    long me = CurrentUser.require().id();
    return new Inbox(notifications.unread(me), notifications.list(me, limit));
  }

  @PostMapping("/{id}/read")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void read(@PathVariable long id) {
    notifications.markRead(CurrentUser.require().id(), id);
  }

  @PostMapping("/read-all")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void readAll() {
    notifications.markAllRead(CurrentUser.require().id());
  }
}
