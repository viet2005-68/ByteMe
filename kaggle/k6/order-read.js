// R2: khách đọc lịch sử đơn và chi tiết một đơn (dữ liệu lớn: mỗi khách ~25 đơn cũ).
import http from "k6/http";
import { check, sleep } from "k6";
import { BASE_URL, bearer, standardStages, thresholdsFor, SUMMARY_STATS } from "./lib.js";
import { setup as checkoutSetup } from "./checkout.js";

// Set ORDER_VIEW=history for the customer projection. Keep the original URL by default.
const view = __ENV.ORDER_VIEW || "full";
if (view !== "full" && view !== "history") throw new Error("Use ORDER_VIEW=full or history");
const suffix = view === "history" ? "&view=history" : "";

export const options = {
  stages: standardStages(), setupTimeout: "300s", summaryTrendStats: SUMMARY_STATS,
  thresholds: thresholdsFor(["history", "detail"]),
};
export function setup() { return checkoutSetup(); }
export default function (data) {
  const h = bearer(data.tokens[(__VU - 1) % data.tokens.length]);
  const page = Math.floor(Math.random() * 3);
  const list = http.get(`${BASE_URL}/api/orders?page=${page}&size=10${suffix}`, { headers: h, tags: { ep: "history" } });
  check(list, { history: (r) => r.status === 200 });
  let items = [];
  try { const b = list.json(); items = b.content || b.items || b; } catch (_) { /* ignore */ }
  if (Array.isArray(items) && items.length) {
    const id = items[Math.floor(Math.random() * items.length)].id;
    check(http.get(`${BASE_URL}/api/orders/${id}`, { headers: h, tags: { ep: "detail" } }), { detail: (r) => r.status === 200 });
  }
  sleep(0.1);
}
