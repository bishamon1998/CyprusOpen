// Shows what frontend/server.mjs lets through: starts it with a stand-in for the backend, on free local ports.
// The stand-in answers everything, so a path passed on is a candidate: the real backend may well refuse it.
import { spawn } from "node:child_process";
import http from "node:http";
import { fileURLToPath } from "node:url";

const frontend = fileURLToPath(new URL("../../../../frontend/", import.meta.url));
const listen = (server) => new Promise((done) => server.listen(0, "127.0.0.1", () => done(server.address().port)));

let received = null;
const backend = http.createServer((request, response) => {
  received = request.url;
  response.end("{}");
});
const backendPort = await listen(backend);
const reserved = http.createServer();
const port = await listen(reserved);
await new Promise((done) => reserved.close(done));

const upstream = `http://127.0.0.1:${backendPort}`;
const server = spawn(process.execPath, ["--no-deprecation", "server.mjs"], {
  cwd: frontend,
  env: { ...process.env, PORT: port, STATISTICS_UPSTREAM: upstream, PARKING_UPSTREAM: upstream, PHARMACIES_UPSTREAM: upstream },
  stdio: ["ignore", "ignore", "inherit"],
});

// http.request sends the path as it is; fetch and most clients would resolve ".." first.
const send = (path, method = "GET") =>
  new Promise((done, fail) => {
    received = null;
    http
      .request({ host: "127.0.0.1", port, path, method, agent: false, timeout: 5000 }, (response) => {
        response.resume().on("end", () => done({ status: response.statusCode, headers: response.headers, received }));
      })
      .on("error", fail)
      .end();
  });

try {
  let health;
  for (let attempt = 0; !health; attempt++) {
    if (server.exitCode !== null || attempt > 50) throw new Error("server.mjs did not start; run pnpm install in frontend/");
    health = await send("/healthz").catch(() => new Promise((wait) => setTimeout(wait, 100)));
  }

  console.log("Headers");
  for (const name of ["content-security-policy", "x-content-type-options", "x-frame-options", "referrer-policy", "x-powered-by"])
    console.log(`  ${name}: ${health.headers[name] ?? "-"}`);

  console.log("\nPaths outside the public prefixes (passed on = try it on the real backend)");
  for (const path of [
    "/actuator/health",
    "/api/v1/other",
    "/api/v1/parkingx",
    "/api/v1/parking/../../../actuator/health",
    "/api/v1/parking/..;/..;/..;/actuator/health",
    "/api/v1/parking/%2e%2e/%2e%2e/%2e%2e/actuator/health",
    "/api/v1/parking/..%2f..%2f..%2factuator/health",
    "/api/v1/parking/..\\..\\..\\actuator/health",
  ]) {
    const answer = await send(path);
    console.log(`  ${answer.received ? "passed on" : "stopped  "}  ${path}`);
  }

  console.log("\nMethods on /api/v1/parking");
  for (const method of ["GET", "POST", "PUT", "DELETE"])
    console.log(`  ${method.padEnd(6)} ${(await send("/api/v1/parking", method)).received ? "passed on" : "stopped"}`);
} finally {
  server.kill();
  backend.close();
}
