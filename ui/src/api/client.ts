import type { z } from "zod";
import { ProblemDetail } from "./schemas";

/** A failed call, with the backend's problem detail (and its `code`, when it sent one). */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly code?: string,
  ) {
    super(message);
    this.name = "ApiError";
  }
}

type Init = {
  method?: "GET" | "POST" | "PUT" | "DELETE";
  body?: string;
  contentType?: string;
  signal?: AbortSignal;
};

/** Session events (ADR 0079): the sign-in gate listens and shows the sign-in or password page. */
type AuthListener = (event: "signed-out" | "password-change-required") => void;
const authListeners = new Set<AuthListener>();
export function onAuthEvent(listener: AuthListener): () => void {
  authListeners.add(listener);
  return () => {
    authListeners.delete(listener);
  };
}

/**
 * Fetches JSON from the backend (same origin; Vite proxies in development) and validates it with the
 * given schema. A response that does not match is an error, never silently used. Writes carry the
 * CSRF token; a 401 tells the sign-in gate the session is gone.
 */
export async function getJson<S extends z.ZodType>(
  path: string,
  schema: S,
  init: Init = {},
): Promise<z.output<S>> {
  const method = init.method ?? "GET";
  const send = async (freshToken: boolean) => {
    const headers: Record<string, string> = { Accept: "application/json, application/problem+json" };
    if (init.contentType) headers["Content-Type"] = init.contentType;
    if (method !== "GET") headers["X-XSRF-TOKEN"] = await csrfToken(freshToken);
    return fetch(url(path), { method, headers, body: init.body ?? null, signal: init.signal ?? null });
  };
  let res = await send(false);
  let text = await res.text();
  let json: unknown = text ? safeParse(text) : null;
  if (res.status === 403 && method !== "GET" && problemCode(json) === "FORBIDDEN") {
    // A stale CSRF token (for example after signing in again): fetch a fresh one and retry once.
    res = await send(true);
    text = await res.text();
    json = text ? safeParse(text) : null;
  }
  if (!res.ok) {
    const issue = res.status === 404 ? ProblemDetail.safeParse(json) : null;
    const code =
      issue?.success && issue.data.detail?.startsWith("No static resource ")
        ? "FEATURE_DISABLED"
        : problemCode(json);
    if (res.status === 401) emit("signed-out");
    if (code === "PASSWORD_CHANGE_REQUIRED") emit("password-change-required");
    throw new ApiError(
      res.status,
      import.meta.env.DEV && res.status === 404 && path.startsWith("/dev/") && !problemCode(json)
        ? "Development service unavailable. Check SPRING_PROFILES_ACTIVE=dev."
        : problemMessage(res.status, json),
      code,
    );
  }
  const parsed = schema.safeParse(json);
  if (!parsed.success) {
    throw new ApiError(
      res.status,
      `Unexpected response from ${path}: ${parsed.error.issues[0]?.message ?? "invalid"}`,
    );
  }
  return parsed.data;
}

/** Signs in with Spring Security's form login. Throws ApiError with the backend's message. */
export async function signIn(username: string, password: string): Promise<void> {
  const res = await fetch(url("/api/v1/auth/login"), {
    method: "POST",
    headers: {
      Accept: "application/json, application/problem+json",
      "Content-Type": "application/x-www-form-urlencoded",
      "X-XSRF-TOKEN": await csrfToken(true),
    },
    body: new URLSearchParams({ username, password }).toString(),
  });
  if (!res.ok) {
    const text = await res.text();
    const json: unknown = text ? safeParse(text) : null;
    throw new ApiError(res.status, problemMessage(res.status, json), problemCode(json));
  }
}

function emit(event: "signed-out" | "password-change-required") {
  for (const l of authListeners) l(event);
}

/** The CSRF token from the readable XSRF-TOKEN cookie, asking the backend to set one if needed. */
async function csrfToken(fresh: boolean): Promise<string> {
  let token = fresh ? undefined : readCookie("XSRF-TOKEN");
  if (!token) {
    await fetch(url("/api/v1/auth/csrf"), { headers: { Accept: "application/json" } });
    token = readCookie("XSRF-TOKEN");
  }
  return token ?? "";
}

function readCookie(name: string): string | undefined {
  if (typeof document === "undefined") return undefined;
  const hit = document.cookie.split("; ").find((c) => c.startsWith(`${name}=`));
  return hit ? decodeURIComponent(hit.slice(name.length + 1)) : undefined;
}

function problemCode(body: unknown): string | undefined {
  if (body && typeof body === "object" && "code" in body) {
    const code = body.code;
    return typeof code === "string" ? code : undefined;
  }
  return undefined;
}

/** Same origin as the page: absolute so it also works under Node's fetch in tests. */
const url = (path: string): string => new URL(path, window.location.origin).toString();

function safeParse(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

export function problemMessage(status: number, body: unknown): string {
  const p = ProblemDetail.safeParse(body);
  if (status === 404 && p.success && p.data.detail?.startsWith("No static resource "))
    return "This feature is disabled in this deployment. Other workspace tools remain available.";
  if (p.success && (p.data.detail ?? p.data.title)) return p.data.detail ?? p.data.title ?? "";
  if (status === 404) return "This information is unavailable. Refresh to try again.";
  if (status === 502 || status === 503 || status === 504 || status === 500) {
    return typeof body === "string" && body.length < 200 && body
      ? body
      : `Backend unavailable (HTTP ${status}). Please try again later.`;
  }
  return `Request failed (HTTP ${status})`;
}
