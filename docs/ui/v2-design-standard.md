# AuraTrade V2 UI design standard

## Product direction

AuraTrade V2 is a calm, evidence-led market intelligence workspace for research, strategy validation, paper trading, and human decisions. It should feel fast and precise under dense data, with visual emphasis reserved for meaningful changes and risk.

The supplied mock screens are visual research. Their dark cockpit, compact navigation, layered data panels, and clear instrument focus are useful references. Their sample performance figures, probabilities, AI confidence values, market claims, broker actions, and autonomous trading concepts are not product requirements.

## Visual system

- Reuse the shared tokens, typography, and spacing already defined in `ui/src/styles.css` and the V2 shell. Do not introduce page-specific color systems.
- Keep dark mode as the primary V2 presentation and retain the shared light theme.
- Use a clear order: page purpose, current data state/as-of, primary evidence, then secondary detail and actions.
- Use color with labels, icons, or shape so positive, negative, warning, and unavailable states do not rely on color alone.
- Use tabular numerals for prices, quantities, timestamps, and ratios. Label units and exchange/session context.
- Keep dense tables readable with alignment, sticky or persistent column labels where useful, and a mobile card or horizontal-scroll alternative.
- Use maps and charts only when they add a comparison that is hard to read in a table. Provide a text/table alternative for chart evidence.

## Evidence and AI behavior

- Distinguish measured data, derived calculations, AI-generated explanation, and user input in both language and layout.
- Put source, interval, as-of time, freshness, and coverage near every decision-relevant data group.
- Show loading, partial, stale, unavailable, and error states explicitly; do not substitute zero or a stale value for missing evidence.
- AI explanations should cite the evidence available to them, state important limitations, and make uncertainty legible. Do not display a probability or confidence score unless the underlying model is calibrated for that use.
- Give users a visible way to inspect, correct, or dismiss AI output. Keep execution controls outside AI-generated text.
- Paper trading and manual approval remain clearly identified. Every proposed order requires an explicit human decision.

## Interaction and accessibility

- All navigation, filters, charts, dialogs, and actions must work by keyboard with visible focus.
- Meet WCAG 2.2 AA contrast and interaction requirements. Use at least 4.5:1 contrast for normal text, 3:1 for large text and meaningful non-text graphics, and the WCAG minimum target size unless a documented exception applies.
- Support reflow at 320 CSS pixels; allow genuinely two-dimensional datasets such as wide tables to scroll while keeping the surrounding page usable.
- Hover or focus help must remain available while the user moves to it and must be dismissible where required by WCAG.
- Respect reduced-motion preferences and avoid animation that delays access to current data.

## Performance and resilience

- Keep the first meaningful content useful while secondary panels load. Avoid blocking a route on AI generation or optional market-data providers.
- Use existing query caching and job streams; avoid duplicate polling or fetching the same screen data through separate clients.
- Lazy-load heavy route-only charting and research panels. Virtualize long lists when measured sizes justify it.
- Use Core Web Vitals as user-experience measures: target LCP at or below 2.5 seconds, INP at or below 200 milliseconds, and CLS at or below 0.1 at the 75th percentile, split by device class. These are targets to measure, not claims about current V2 performance.

## Pilot screen conventions

- Opportunity Radar scores are research rankings. Label them as rankings, never as confidence or probability, and keep gate-approved strategy selection visually separate from EOD discovery and intraday signals.
- Stock Intelligence must show the provider and stored candle session beside the displayed close. Leave strategy scores, target/stop values, and other derived metrics unavailable when their source data is unavailable; do not fill a visual gauge from a different score.
- Put the symbol, price context, watchlist and paper actions in a stable responsive header. Keep the tab strip usable by keyboard and horizontally scrollable on narrow screens.
- Avoid disabled primary-action buttons for capabilities that are not connected. Where a future module remains visible as a roadmap cue, explain why it is unavailable; where missing data matters to interpretation, show the missing reason beside the field.

## Research references

- [W3C Web Content Accessibility Guidelines 2.2](https://www.w3.org/TR/WCAG22/)
- [IBM Carbon: data visualization color palettes](https://v10.carbondesignsystem.com/data-visualization/color-palettes/)
- [IBM Carbon: legends and chart labeling](https://v10.carbondesignsystem.com/data-visualization/legends/)
- [Nielsen Norman Group: dashboards and preattentive processing](https://www.nngroup.com/articles/dashboards-preattentive/)
- [Microsoft HAX Toolkit: human-AI interaction guidelines](https://www.microsoft.com/en-us/haxtoolkit/ai-guidelines/)
- [Google PAIR: explainability and trust](https://pair.withgoogle.com/guidebook-v2/chapter/explainability-trust/)
- [Google: Core Web Vitals](https://web.dev/articles/vitals)

These sources inform the recommendations above. AuraTrade-specific data, security, trading, and AI constraints remain governed by its accepted architecture decisions and backend contracts.
