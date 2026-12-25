import { describe, it, expect } from "vitest";
import { workspaceNavigation } from "./navigation";
describe("Workspace navigation", () => {
  it("keeps owner destinations out of the account user menu and search", () => {
    const routes = workspaceNavigation(false).map((item) => item.to);
    expect(routes).not.toContain("/v2/omega");
    expect(routes).not.toContain("/v2/accounts");
    expect(routes).not.toContain("/v2/operations");
    expect(routes).toContain("/v2/paper");
    expect(routes).toContain("/v2/calendar");
    expect(routes).toContain("/v2/dashboard");
  });
  it("offers one destination per tool including Omega for owners", () => {
    const routes = workspaceNavigation(true).map((item) => item.to);
    expect(new Set(routes).size).toBe(routes.length);
    expect(routes).toContain("/v2/omega");
    expect(routes).toContain("/v2/accounts");
    expect(routes).toContain("/v2/operations");
    // Their facts live in Operations for an owner (ADR 0094).
    expect(routes).not.toContain("/v2/calendar");
    expect(routes).not.toContain("/v2/dashboard");
  });
});
