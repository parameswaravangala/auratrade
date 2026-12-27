import { readFile } from "node:fs/promises";
import type { Plugin } from "vite";

// Local Track B preview only. Never expose the store through Vite's public directory.
export function radarPreview(backend: string): Plugin {
  return {
    name: "omega-local-radar",
    configurePreviewServer(server) {
      const file = process.env.OMEGA_RADAR_FILE;
      server.middlewares.use("/omega-local/radar", (req, res) => {
        res.setHeader("Cache-Control", "private, no-store");
        res.setHeader("X-Content-Type-Options", "nosniff");
        const fail = (status: number) => {
          res.statusCode = status;
          res.end();
        };
        if (!file || backend !== "http://127.0.0.1:8080") {
          fail(404);
          return;
        }
        if (
          req.method !== "GET" ||
          !["127.0.0.1", "::1", "::ffff:127.0.0.1"].includes(req.socket.remoteAddress ?? "") ||
          !/^(localhost|127\.0\.0\.1):5174$/.test(req.headers.host ?? "") ||
          (req.headers.origin && req.headers.origin !== "http://" + (req.headers.host ?? "")) ||
          (req.headers["sec-fetch-site"] && req.headers["sec-fetch-site"] !== "same-origin") ||
          !req.headers.cookie
        ) {
          fail(403);
          return;
        }
        const cookie = req.headers.cookie;
        const serve = async () => {
          const check = await fetch(backend + "/api/v1/owner/omega-link/status", {
            headers: { cookie },
            redirect: "error",
            signal: AbortSignal.timeout(5000),
          });
          await check.body?.cancel();
          if (check.status !== 200 || !check.headers.get("content-type")?.startsWith("application/json")) {
            fail(403);
            return;
          }
          const payload = await readFile(file, "utf8");
          if (payload.length > 8000000 || !Array.isArray((JSON.parse(payload) as { rows?: unknown }).rows)) {
            fail(503);
            return;
          }
          res.setHeader("Content-Type", "application/json; charset=utf-8");
          res.end(payload);
        };
        void serve().catch(() => {
          fail(503);
        });
      });
    },
  };
}
