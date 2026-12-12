// Đặt đơn KHÔNG có món hot: mỗi đơn 2 món ngẫu nhiên khác nhau trong các món đang bán.
// So với checkout.js (mọi đơn đều có món #1) để tách chi phí "tranh một hàng" khỏi chi phí đặt đơn thường.
import http from "k6/http";
import { check, sleep } from "k6";
import { BASE_URL, bearer, standardStages, thresholdsFor, SUMMARY_STATS } from "./lib.js";
import { setup as loginAll } from "./checkout.js";

export const options = {
  stages: standardStages(),
  thresholds: thresholdsFor(["add", "order"]),
  summaryTrendStats: SUMMARY_STATS,
  setupTimeout: "300s",
};

export const setup = loginAll;

const FOODS = [1, 2, 3, 4, 5, 7, 8, 9];
const ORDER = JSON.stringify({ orderType: "DINE_IN", tableNumber: "B05", paymentMethod: "CASH" });

export default function (data) {
  const h = bearer(data.tokens[(__VU - 1) % data.tokens.length]);
  const a = FOODS[Math.floor(Math.random() * FOODS.length)];
  let b = FOODS[Math.floor(Math.random() * FOODS.length)];
  if (b === a) b = FOODS[(FOODS.indexOf(a) + 1) % FOODS.length];
  const add = (foodId) => http.post(`${BASE_URL}/api/cart/items`, JSON.stringify({ foodId, quantity: 1 }),
    { headers: h, tags: { ep: "add" } });
  check(add(a), { add: (r) => r.status === 200 || r.status === 201 });
  check(add(b), { add: (r) => r.status === 200 || r.status === 201 });
  check(http.post(`${BASE_URL}/api/orders`, ORDER, { headers: h, tags: { ep: "order" } }), { order: (r) => r.status === 201 });
  sleep(0.1);
}
