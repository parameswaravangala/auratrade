package com.auratrade.paperbroker;

import com.auratrade.platform.security.CurrentUser;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.SignedInUser;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.ErrorResponseException;

/**
 * The one check on every account-scoped request (ADR 0079): the owner may act on every account; an
 * account user only on accounts they hold. Anything else answers 404, not 403, so account, order
 * and review ids cannot be probed. Fails closed when nobody is signed in.
 */
public class AccountAccess {

  /** What the caller wants to do. Today every action has the same rule; kept for the audit. */
  public enum Action {
    VIEW,
    DECIDE,
    EDIT,
    AUTONOMY
  }

  /** 404 for an account, order or review the caller may not see (or that does not exist). */
  public static class NotFound extends ErrorResponseException {
    public NotFound(String what) {
      super(HttpStatus.NOT_FOUND, problem(what), null);
    }

    private static ProblemDetail problem(String what) {
      ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "No " + what + ".");
      p.setProperty("code", "NOT_FOUND");
      return p;
    }
  }

  private final JdbcClient jdbc;

  public AccountAccess(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Throws {@link NotFound} unless the signed-in user may act on this account. */
  public void require(long accountId, Action action) {
    if (!allowed(accountId)) {
      throw new NotFound("paper account " + accountId);
    }
  }

  /** Checks the order's account; returns that account id. */
  public long requireOrder(long orderId, Action action) {
    Optional<Long> account =
        jdbc.sql("select account_id from paper_order where id = :id")
            .param("id", orderId)
            .query(Long.class)
            .optional();
    if (account.isEmpty() || !allowed(account.get())) {
      throw new NotFound("order " + orderId);
    }
    return account.get();
  }

  /** Checks the review's account; returns that account id. */
  public long requireReview(long reviewId, Action action) {
    Optional<Long> account =
        jdbc.sql("select account_id from paper_review where id = :id")
            .param("id", reviewId)
            .query(Long.class)
            .optional();
    if (account.isEmpty() || !allowed(account.get())) {
      throw new NotFound("review " + reviewId);
    }
    return account.get();
  }

  /** The accounts the signed-in user may see. */
  public List<PaperRepository.Account> visible(List<PaperRepository.Account> accounts) {
    SignedInUser u = CurrentUser.require();
    if (u.role() == Role.OWNER) {
      return accounts;
    }
    Map<Long, Long> holders = holders();
    return accounts.stream().filter(a -> Long.valueOf(u.id()).equals(holders.get(a.id()))).toList();
  }

  /** Account id to holder user id, for accounts that have a holder. */
  public Map<Long, Long> holders() {
    Map<Long, Long> out = new HashMap<>();
    jdbc.sql("select id, holder_user_id from paper_account where holder_user_id is not null")
        .query((rs, n) -> out.put(rs.getLong(1), rs.getLong(2)))
        .list();
    return out;
  }

  /** The holder's user id, or empty when the platform (owners) holds it. */
  public Optional<Long> holder(long accountId) {
    return jdbc.sql("select holder_user_id from paper_account where id = :id")
        .param("id", accountId)
        .query((rs, n) -> Optional.ofNullable(rs.getObject(1, Long.class)))
        .optional()
        .flatMap(o -> o);
  }

  /** Sets or clears the holder. Callers check that the caller is an owner. */
  public void setHolder(long accountId, Long userId) {
    int n =
        jdbc.sql("update paper_account set holder_user_id = :u where id = :id")
            .param("u", userId)
            .param("id", accountId)
            .update();
    if (n == 0) {
      throw new NotFound("paper account " + accountId);
    }
  }

  private boolean allowed(long accountId) {
    SignedInUser u = CurrentUser.require();
    return allowedFor(accountId, u.id(), u.role());
  }

  /**
   * Background read authorization; caller must obtain the current role from the user repository.
   */
  public boolean allowedFor(long accountId, long userId, Role role) {
    if (userId <= 0 || role == null) {
      return false;
    }
    Optional<Optional<Long>> row =
        jdbc.sql("select holder_user_id from paper_account where id = :id")
            .param("id", accountId)
            .query((rs, n) -> Optional.ofNullable(rs.getObject(1, Long.class)))
            .optional();
    if (row.isEmpty()) {
      return false;
    }
    return role == Role.OWNER || row.get().filter(h -> h == userId).isPresent();
  }
}
