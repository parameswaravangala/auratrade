package com.auratrade.platform.news;

/**
 * Omega cannot change a story it has sent. When it judged one wrongly it sends the story again with
 * a fixed opening and a new effect; from then on only the correction counts.
 */
public final class CorrectedNews {
  /** The condition, for a query that reads {@code omega_share_news n}. */
  public static final String NOT_CORRECTED =
      """
       not exists (select 1 from omega_share_news c
         where c.symbol = n.symbol and c.at = n.at and c.source = n.source
           and c.link is not distinct from n.link
           and (c.made_at > n.made_at or c.message_id = n.message_id)
           and starts_with(c.headline, 'Correction, too small to matter: ')
           and not starts_with(n.headline, 'Correction, too small to matter: ')
           and starts_with('Correction, too small to matter: ' || n.headline, c.headline))
      """;

  private CorrectedNews() {}
}
