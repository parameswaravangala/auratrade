import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

const OWNER = { id: 1, username: "owner", displayName: "Owner", role: "OWNER", mustChangePassword: false };
const SIGN_IN_REQUIRED = {
  title: "Unauthorized",
  status: 401,
  detail: "Sign in to continue.",
  code: "SIGN_IN_REQUIRED",
};

describe("Sign-in gate (ADR 0079)", () => {
  // jsdom ignores Set-Cookie on fetch responses; the browser would store the backend's cookie.
  beforeEach(() => {
    document.cookie = "XSRF-TOKEN=test-token; path=/";
  });

  it("shows only the sign-in page without a session, then the app after signing in", async () => {
    let signedIn = false;
    const logins: string[] = [];
    server.use(
      http.get("*/api/v1/auth/me", () =>
        signedIn ? HttpResponse.json(OWNER) : HttpResponse.json(SIGN_IN_REQUIRED, { status: 401 }),
      ),
      http.post("*/api/v1/auth/login", async ({ request }) => {
        logins.push(`${await request.text()} token=${request.headers.get("X-XSRF-TOKEN") ?? ""}`);
        signedIn = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderApp("/about");
    const user = userEvent.setup();

    await user.type(await screen.findByLabelText("Username"), " owner ");
    await user.type(screen.getByLabelText("Password"), "a long pass phrase");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    expect(await screen.findByRole("button", { name: "Signed in as owner" })).toBeInTheDocument();
    expect(logins).toEqual(["username=owner&password=a+long+pass+phrase token=test-token"]);
  });

  it("shows the backend's message when sign-in fails", async () => {
    server.use(
      http.get("*/api/v1/auth/me", () => HttpResponse.json(SIGN_IN_REQUIRED, { status: 401 })),
      http.post("*/api/v1/auth/login", () =>
        HttpResponse.json(
          {
            title: "Unauthorized",
            status: 401,
            detail: "Sign-in failed. Check the username and password.",
            code: "SIGN_IN_FAILED",
          },
          { status: 401 },
        ),
      ),
    );
    renderApp("/about");
    const user = userEvent.setup();

    await user.type(await screen.findByLabelText("Username"), "owner");
    await user.type(screen.getByLabelText("Password"), "wrong password here");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Sign-in failed");
  });

  it("asks for a new password before anything else after a one-time password", async () => {
    let mustChange = true;
    const bodies: unknown[] = [];
    server.use(
      http.get("*/api/v1/auth/me", () => HttpResponse.json({ ...OWNER, mustChangePassword: mustChange })),
      http.post("*/api/v1/auth/password", async ({ request }) => {
        bodies.push(await request.json());
        mustChange = false;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderApp("/about");
    const user = userEvent.setup();

    expect(await screen.findByRole("heading", { name: "Choose your password" })).toBeInTheDocument();
    await user.type(screen.getByLabelText("Current password"), "one time password");
    await user.type(screen.getByLabelText(/New password \(at least/), "my own pass phrase");
    await user.type(screen.getByLabelText("New password again"), "my own pass phrase");
    await user.click(screen.getByRole("button", { name: "Save password" }));

    await waitFor(() => {
      expect(bodies).toEqual([{ currentPassword: "one time password", newPassword: "my own pass phrase" }]);
    });
    expect(await screen.findByRole("button", { name: "Signed in as owner" })).toBeInTheDocument();
  });

  it("returns to the sign-in page when a call answers 401", async () => {
    let signedIn = true;
    server.use(
      http.get("*/api/v1/auth/me", () =>
        signedIn ? HttpResponse.json(OWNER) : HttpResponse.json(SIGN_IN_REQUIRED, { status: 401 }),
      ),
      http.post("*/api/v1/auth/logout", () => {
        signedIn = false;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderApp("/about");
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: "Signed in as owner" }));
    await user.click(screen.getByRole("menuitem", { name: "Sign out" }));

    expect(await screen.findByRole("form", { name: "Sign in" })).toBeInTheDocument();
  });
});
