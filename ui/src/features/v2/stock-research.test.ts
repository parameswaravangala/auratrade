import { expect, it } from "vitest";
import { newsRows } from "./stock-research";

const filing = {
  at: "2026-12-23T12:48:09Z",
  source: "NSE Corporate Announcements",
  title: "ACME LIMITED",
  text: "Acme Limited has informed the Exchange about Action(s) taken or orders passed |SUBJECT: Orders",
  link: "https://example.com/a.xml",
};
const story = (headline: string, effect: string) => ({
  at: filing.at,
  headline,
  link: filing.link,
  source: "NSE",
  reason: "its own filing",
  effect,
});

it("shows what Omega read in an official order instead of the exchange's title", () => {
  const said = "Official order against the company: Rs 5.12 crore, 1.8% of the company's value.";
  const rows = newsRows([filing], [story("Action(s) taken or orders passed", "unclear"), story(said, "bad")]);
  expect(rows).toHaveLength(1);
  expect(rows[0]).toMatchObject({ headline: said, effect: "bad", source: filing.source });
});

it("keeps the exchange's own words when Omega only labelled the headline", () => {
  expect(newsRows([filing], [story("Something else", "good")])[0]).toMatchObject({
    headline: "Action(s) taken or orders passed",
    effect: "good",
  });
});
