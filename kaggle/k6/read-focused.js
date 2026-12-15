// On an isolated DB seed bench users, big orders and read-focused.sql first.
import http from "k6/http";
import { check, sleep } from "k6";
import { BASE_URL, bearer, standardStages, thresholdsFor, SUMMARY_STATS } from "./lib.js";
import { setup as loginCustomers } from "./checkout.js";

const target = __ENV.TARGET || "cart";
if (!["cart", "contains", "words"].includes(target)) throw new Error("Invalid TARGET");
const keywords = ["phở", "bánh", "chay", "trứng", "nướng", "cuốn", "sườn", "chả", "khoai", "chiên"];
const url = (q, page) => BASE_URL + "/api/foods/search?q=" + encodeURIComponent(q)
    + "&page=" + page + "&size=10" + (target === "words" ? "&match=words" : "");
export const options = {
  stages: standardStages(), setupTimeout: "300s", summaryTrendStats: SUMMARY_STATS,
  thresholds: thresholdsFor([target]),
};
export function setup() {
  if (target === "cart") {
    const data = loginCustomers();
    const cart = http.get(BASE_URL + "/api/cart", { headers: bearer(data.tokens[0]), tags: { ep: "setup" } });
    if (cart.status !== 200 || cart.json("items").length !== 10) throw new Error("Expected 10 items");
    return data;
  }
  for (const q of keywords) {
    const r = http.get(url(q, 2), { tags: { ep: "setup" } });
    if (r.status !== 200 || r.json().length !== 10) throw new Error("Missing seed for " + q);
  }
  return {};
}
export default function (data) {
  const tags = { ep: target };
  const r = target === "cart"
    ? http.get(BASE_URL + "/api/cart", { headers: bearer(data.tokens[__VU - 1]), tags })
    : http.get(url(keywords[Math.floor(Math.random() * keywords.length)], Math.floor(Math.random() * 3)), { tags });
  check(r, { ok: (res) => res.status === 200 });
  sleep(0.1);
}
