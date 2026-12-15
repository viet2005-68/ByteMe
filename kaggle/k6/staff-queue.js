// R3 uses one employee token. Set API_RATE_LIMIT_ENABLED=false on the isolated benchmark server.
// Compare ORDER_VIEW=full, summary and queue on the same data.
import http from "k6/http";
import { check, sleep } from "k6";
import { Trend } from "k6/metrics";
import { BASE_URL, login, bearer, SUMMARY_STATS } from "./lib.js";

const view = __ENV.ORDER_VIEW || "full";
if (!["full", "summary", "queue"].includes(view)) throw new Error("ORDER_VIEW must be full, summary or queue");
const seconds = (n) => Math.max(1, Math.round(n * Number(__ENV.TIME_SCALE || 1))) + "s";
const users = (n) => Math.max(1, Math.round(n * Number(__ENV.VU_SCALE || 1)));
const bodyBytes = new Trend("queue_body_bytes");

export const options = {
  stages: [100, 300, 500].flatMap((count) => [
    { duration: seconds(10), target: users(count) },
    { duration: seconds(50), target: users(count) },
  ]),
  summaryTrendStats: SUMMARY_STATS,
  thresholds: {
    "http_req_duration{ep:queue}": ["p(95)<500"],
    "http_req_failed{ep:queue}": ["rate<0.01"],
    "http_reqs{ep:queue}": ["count>0"],
  },
};

function url(page) {
  const query = `status=PENDING&page=${page}&size=10`;
  return `${BASE_URL}/api/orders?${query}` + (view === "full" ? "" : "&view=" + view);
}

export function setup() {
  const r = login("huong.employee@byteme.example", { ep: "setup" });
  if (r.status !== 200) throw new Error("Employee login failed: " + r.status);
  const headers = bearer(r.json("accessToken"));
  const probe = http.get(url(0), { headers, tags: { ep: "setup" } });
  const first = probe.status === 200 && probe.json("content.0");
  if (!first || first.status !== "PENDING" || ("items" in first) !== (view === "full")) {
    throw new Error("Expected a nonempty PENDING page for view=" + view);
  }
  if (view === "queue" && (typeof probe.json("hasNext") !== "boolean" || "totalElements" in probe.json())) {
    throw new Error("Expected a queue slice");
  }
  return headers;
}

export default function (headers) {
  const page = Math.floor(Math.random() * 20);
  const r = http.get(url(page), { headers, tags: { ep: "queue", view }, responseType: "binary" });
  if (check(r, { queue: (response) => response.status === 200 })) bodyBytes.add(r.body.byteLength);
  sleep(0.1);
}
