package com.auratrade.api;

import com.auratrade.paperbroker.AccountAccess;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.notifications.NotificationKind;
import com.auratrade.platform.notifications.Notifications;
import com.auratrade.platform.security.AppUser;
import com.auratrade.platform.security.CurrentUser;
import com.auratrade.platform.security.OneTimePassword;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.UserAccounts;
import com.auratrade.platform.security.UserAccounts.UserRuleException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The owner manages people and who holds which account (ADR 0079). Owners only (security config).
 * One-time passwords are generated here, shown once in the response, and must be changed at the
 * user's first sign-in; they are handed over in person or by a channel the owner chooses.
 */
@RestController
@RequestMapping("/api/v1/owner")
class OwnerUsersController {

  private final UserAccounts users;
  private final AccountAccess access;
  private final PaperRepository paper;
  private final Notifications notifications;
  private final AuditLog audit;
  private final AutonomySwitches switches;

  OwnerUsersController(
      UserAccounts users,
      AccountAccess access,
      PaperRepository paper,
      Notifications notifications,
      AuditLog audit,
      AutonomySwitches switches) {
    this.audit = audit;
    this.switches = switches;
    this.users = users;
    this.access = access;
    this.paper = paper;
    this.notifications = notifications;
  }

  record UserRow(
      long id,
      String username,
      String displayName,
      Role role,
      boolean active,
      boolean mustChangePassword,
      Instant lockedUntil,
      Instant lastSignInAt,
      Instant createdAt,
      String createdBy,
      List<Long> accounts) {}

  record NewUser(String username, String displayName, Role role) {}

  record WithPassword(UserRow user, String oneTimePassword) {}

  record SetActive(Boolean active) {}

  record SetHolder(Long userId) {}

  @GetMapping("/users")
  List<UserRow> users() {
    Map<Long, List<Long>> held = heldAccounts();
    return users.all().stream().map(u -> row(u, held)).toList();
  }

  @PostMapping("/users")
  @ResponseStatus(HttpStatus.CREATED)
  WithPassword create(@RequestBody NewUser body) {
    String password = OneTimePassword.generate();
    Role role = body.role() == null ? Role.ACCOUNT_USER : body.role();
    AppUser u =
        users.create(body.username(), body.displayName(), role, password, CurrentUser.username());
    return new WithPassword(row(u, heldAccounts()), password);
  }

  @PostMapping("/users/{id}/password-reset")
  WithPassword resetPassword(@PathVariable long id) {
    String password = OneTimePassword.generate();
    AppUser u = users.resetPassword(id, password, CurrentUser.username());
    return new WithPassword(row(u, heldAccounts()), password);
  }

  @PostMapping("/users/{id}/status")
  UserRow setActive(@PathVariable long id, @RequestBody SetActive body) {
    if (body == null || body.active() == null) {
      throw new UserRuleException("Say active true or false.");
    }
    return row(users.setActive(id, body.active(), CurrentUser.username()), heldAccounts());
  }

  /**
   * Assigns the account to a user, or back to the platform (owners) with {@code userId} null. The
   * new holder is notified.
   */
  @PostMapping("/accounts/{id}/holder")
  @Transactional
  Map<String, Object> setHolder(@PathVariable long id, @RequestBody SetHolder body) {
    PaperRepository.Account account =
        paper.account(id).orElseThrow(() -> new AccountAccess.NotFound("paper account " + id));
    Long userId = body == null ? null : body.userId();
    if (userId != null) {
      AppUser u =
          users.find(userId).orElseThrow(() -> new UserRuleException("Unknown user " + userId));
      if (!u.active()) {
        throw new UserRuleException("A disabled user cannot hold an account.");
      }
    }
    Long previous = access.holder(id).orElse(null);
    if (java.util.Objects.equals(previous, userId)) {
      return Map.of("accountId", id, "holderUserId", userId == null ? "" : userId);
    }
    String by = CurrentUser.username();
    access.setHolder(id, userId);
    // A transfer turns the account's autonomy off, so the new holder switches it on knowingly.
    var own = switches.accounts().get(id);
    boolean autonomyWasOn = own != null && own.enabled();
    if (autonomyWasOn) {
      switches.setAccount(id, false, by, "holder changed");
    }
    audit.record(
        by,
        "ACCOUNT_HOLDER_SET",
        "PAPER_ACCOUNT",
        id,
        id,
        AuditLog.details("from", previous, "to", userId, "autonomyTurnedOff", autonomyWasOn));
    String autonomyNote = autonomyWasOn ? " Its autonomy was switched off for the handover." : "";
    if (userId != null) {
      notifications.notify(
          userId,
          NotificationKind.ACCOUNT_ASSIGNED,
          "You now hold the paper account " + account.name() + "." + autonomyNote,
          "/v2/paper?account=" + id);
    }
    if (previous != null) {
      notifications.notify(
          previous,
          NotificationKind.ACCOUNT_UNASSIGNED,
          "You no longer hold the paper account "
              + account.name()
              + "; "
              + (userId == null
                  ? "it is back with the platform owners"
                  : "it was given to another user")
              + " by "
              + by
              + ".",
          null);
    }
    return Map.of("accountId", id, "holderUserId", userId == null ? "" : userId);
  }

  private Map<Long, List<Long>> heldAccounts() {
    return access.holders().entrySet().stream()
        .collect(
            Collectors.groupingBy(
                Map.Entry::getValue, Collectors.mapping(Map.Entry::getKey, Collectors.toList())));
  }

  private static UserRow row(AppUser u, Map<Long, List<Long>> held) {
    return new UserRow(
        u.id(),
        u.username(),
        u.displayName(),
        u.role(),
        u.active(),
        u.mustChangePassword(),
        u.lockedUntil(),
        u.lastSignInAt(),
        u.createdAt(),
        u.createdBy(),
        held.getOrDefault(u.id(), List.of()).stream().sorted().toList());
  }

  @ExceptionHandler(UserRuleException.class)
  ProblemDetail rule(UserRuleException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    p.setProperty("code", "USER_RULE");
    return p;
  }
}
