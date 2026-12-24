# ADR 0091: One live news feed in place of the moving strip

Status: accepted. Replaces the breaking news strip and the "News to watch" panel on the Radar.

## Decision

- `GET /api/v1/owner/omega-link/live-news` joins the three kinds of news Omega already sends (by company, linked by
  theme, carried by several publishers) for the last 24 hours, newest first, at most 100 stories. No new message and no
  new table.
- Omega sends the big stories of twelve hours and every other story of the last three, at most 30.
- Each story shows when it was published, first arrived here and first appeared in the feed on an open screen. The last
  is kept in `news_shown`, once per story, so that delays can be studied; a story below the visible part counts too.
- A story with the same words is shown once. Company filings repeat their wording, so there the company and the day are
  part of what makes one the same. Two different readings of one story make it "unclear"; a serious one stays "bad".
- Each share is marked when an active paper account holds it or Omega's list for today has it.
- Each share has its own effect, read only from news about the company itself; a share linked by theme is "unclear",
  because the same news can help one company and hurt another. A held share shows the suggestion of
  `HoldingAdvice`. For any other share fixed rules over its newest news give "consider buying" (good news, one of Omega's
  picks, a live price, not up 5% today), "watch" or "don't buy now".
- The Radar shows the feed beside the holdings and Omega's list, or below them on a narrow screen; a button on every screen shows the unread count and opens the same feed at the side.
- A pop-up appears once per browser for news under two hours old: bad or serious about a held share, or serious about a
  listed one.

## Limits

The effect is read from the words of a headline and can be wrong; the panel says so and links to the story. What was
read or warned about is remembered in the browser only. Nothing here proposes or places an order.
