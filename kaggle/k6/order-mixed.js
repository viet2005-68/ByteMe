// Tải hỗn hợp quanh API đơn hàng, chạy ĐỒNG THỜI ba nhóm người dùng:
//  - checkout: khách đặt đơn có món hot (như checkout.js), tăng dần tới 500 VU;
//  - staff:    20 nhân viên xem hàng đợi PENDING rồi xác nhận -> PROCESSING -> COMPLETED;
//  - history:  50 khách xem lịch sử đơn và chi tiết một đơn.
// Mục đích: đo mức "lây" của đợt đặt đơn sang các thao tác đơn hàng không tranh món hot.
// 409 của nhân viên (hai người cùng nhận một đơn) là xung đột nghiệp vụ hợp lệ, không tính là lỗi.
import http from "k6/http";
import { check, sleep } from "k6";
import { BASE_URL, PASSWORD, JSON_HEADERS, bearer, standardStages, thresholdsFor, SUMMARY_STATS } from "./lib.js";
import { setup as loginCustomers } from "./checkout.js";

const STAGES = standardStages();
const TOTAL = STAGES.reduce((s, st) => s + parseInt(st.duration), 0);
const STAFF_VUS = Number(__ENV.STAFF_VUS || 20);
const HISTORY_VUS = Number(__ENV.HISTORY_VUS || 50);

export const options = {
  scenarios: {
    checkout: { executor: "ramping-vus", exec: "checkout", stages: STAGES, startVUs: 0, tags: { phase: "main" } },
    staff: { executor: "constant-vus", exec: "staff", vus: STAFF_VUS, duration: `${TOTAL}s`, tags: { phase: "main" } },
    history: { executor: "constant-vus", exec: "history", vus: HISTORY_VUS, duration: `${TOTAL}s`, tags: { phase: "main" } },
  },
  // Số tổng lọc theo phase:main (mọi request ngoài setup); run_suite ưu tiên tag này.
  thresholds: Object.assign(thresholdsFor(["add", "order", "queue", "confirm", "status", "history", "detail"]), {
    "http_req_duration{phase:main}": ["p(95)<500", "p(99)<1200"],
    "http_req_failed{phase:main}": ["rate<0.01"],
    "http_reqs{phase:main}": ["count>=0"],
  }),
  summaryTrendStats: SUMMARY_STATS,
  setupTimeout: "300s",
};

export function setup() {
  const customers = loginCustomers();
  const staff = [];
  for (const email of ["huong.employee@byteme.example", "nam.employee@byteme.example"]) {
    for (let attempt = 0; attempt < 20; attempt++) {
      const r = http.post(`${BASE_URL}/api/auth/token`, JSON.stringify({ email, password: PASSWORD }),
        { headers: JSON_HEADERS, tags: { ep: "setup" } });
      if (r.status === 200) { staff.push(r.json("accessToken")); break; }
      sleep(1);
    }
  }
  if (staff.length < 2) throw new Error("setup: nhân viên không đăng nhập được");
  return { tokens: customers.tokens, staff };
}

const ORDER = JSON.stringify({ orderType: "DINE_IN", tableNumber: "B05", paymentMethod: "CASH" });
const OTHERS = [2, 3, 4, 5, 7, 8, 9];
const BUSINESS_OK = http.expectedStatuses(200, 201, 409);

export function checkout(data) {
  const h = bearer(data.tokens[(__VU - 1) % data.tokens.length]);
  const add = (foodId) => http.post(`${BASE_URL}/api/cart/items`, JSON.stringify({ foodId, quantity: 1 }),
    { headers: h, tags: { ep: "add" } });
  check(add(1), { add: (r) => r.status === 200 || r.status === 201 });
  check(add(OTHERS[Math.floor(Math.random() * OTHERS.length)]), { add: (r) => r.status === 200 || r.status === 201 });
  check(http.post(`${BASE_URL}/api/orders`, ORDER, { headers: h, tags: { ep: "order" } }), { order: (r) => r.status === 201 });
  sleep(0.1);
}

export function staff(data) {
  const h = bearer(data.staff[__VU % data.staff.length]);
  const page = __VU % 5;
  const queue = http.get(`${BASE_URL}/api/orders?status=PENDING&page=${page}&size=10`, { headers: h, tags: { ep: "queue" } });
  if (!check(queue, { queue: (r) => r.status === 200 })) { sleep(0.5); return; }
  const items = queue.json("items") || queue.json("content") || [];
  if (items.length === 0) { sleep(0.5); return; }
  const id = items[Math.floor(Math.random() * items.length)].id;
  const opt = { headers: h, responseCallback: BUSINESS_OK };
  const c = http.post(`${BASE_URL}/api/orders/${id}/confirm`, null, Object.assign({ tags: { ep: "confirm" } }, opt));
  check(c, { confirm: (r) => r.status === 200 || r.status === 409 });
  if (c.status === 200) {
    for (const status of ["PROCESSING", "COMPLETED"]) {
      const s = http.put(`${BASE_URL}/api/orders/${id}/status`, JSON.stringify({ status }), Object.assign({ tags: { ep: "status" } }, opt));
      check(s, { status: (r) => r.status === 200 || r.status === 409 });
      if (s.status !== 200) break;
    }
  }
  sleep(0.2);
}

export function history(data) {
  const h = bearer(data.tokens[__VU % data.tokens.length]);
  const list = http.get(`${BASE_URL}/api/orders?page=0&size=10`, { headers: h, tags: { ep: "history" } });
  check(list, { history: (r) => r.status === 200 });
  const items = list.status === 200 ? (list.json("items") || list.json("content") || []) : [];
  if (items.length > 0) {
    check(http.get(`${BASE_URL}/api/orders/${items[0].id}`, { headers: h, tags: { ep: "detail" } }), { detail: (r) => r.status === 200 });
  }
  sleep(0.5);
}
