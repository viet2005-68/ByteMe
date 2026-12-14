// Kịch bản "login + browse chạy song song" (Người 4): bão login không được kéo P95 của browse quá 500 ms.
//
//   k6 run -e BASE_URL=http://localhost:8080 -e BROWSE_VUS=200 -e LOGIN_VUS=100 scripts/k6/login-browse.js
//
// Server phải nới rate limiter để đo tải (giống notebook Kaggle):
//   AUTH_LOGIN_EMAIL_LIMIT=1000000 AUTH_LOGIN_IP_LIMIT=1000000 API_RATE_LIMIT_ENABLED=false
// Login trả 503 (bulkhead đầy) hoặc 429 là hành vi mong đợi, không tính là lỗi;
// tỉ lệ 503 được báo riêng qua metric login_rejected.
import http from "k6/http";
import { check, sleep } from "k6";
import { Rate, Trend } from "k6/metrics";

const BASE_URL = __ENV.BASE_URL || "http://localhost:8080";
const BROWSE_VUS = Number(__ENV.BROWSE_VUS || 200);
const LOGIN_VUS = Number(__ENV.LOGIN_VUS || 100);
const DURATION = __ENV.DURATION || "1m";

const loginRejected = new Rate("login_rejected");
const loginOkDuration = new Trend("login_ok_duration", true);

export const options = {
  scenarios: {
    browse: {
      executor: "ramping-vus",
      exec: "browse",
      startVUs: 0,
      stages: [
        { duration: "15s", target: BROWSE_VUS },
        { duration: DURATION, target: BROWSE_VUS },
        { duration: "5s", target: 0 },
      ],
    },
    login: {
      executor: "constant-vus",
      exec: "login",
      vus: LOGIN_VUS,
      startTime: "15s",
      duration: DURATION,
    },
  },
  thresholds: {
    "http_req_duration{scenario:browse}": ["p(95)<500"],
    "http_req_failed{scenario:browse}": ["rate<0.01"],
  },
  summaryTrendStats: ["avg", "med", "p(90)", "p(95)", "p(99)", "max"],
};

const ACCOUNTS = ["an.customer@byteme.example", "binh.customer@byteme.example"];
const loginExpected = http.expectedStatuses(200, 429, 503);

export function browse() {
  const foods = http.get(`${BASE_URL}/api/foods`, { tags: { name: "GET /api/foods" } });
  check(foods, { "foods 200": (r) => r.status === 200 });
  http.get(`${BASE_URL}/api/foods/search?q=ph%E1%BB%9F`, { tags: { name: "GET /api/foods/search" } });
  http.get(`${BASE_URL}/api/foods/1`, { tags: { name: "GET /api/foods/{id}" } });
  sleep(0.1);
}

export function login() {
  const email = ACCOUNTS[(__VU + __ITER) % ACCOUNTS.length];
  const res = http.post(`${BASE_URL}/api/auth/token`, JSON.stringify({ email, password: "ByteMeDemo!2026" }), {
    headers: { "Content-Type": "application/json" },
    tags: { name: "POST /api/auth/token" },
    responseCallback: loginExpected,
  });
  loginRejected.add(res.status === 503);
  if (res.status === 200) loginOkDuration.add(res.timings.duration);
  check(res, { "login 200/429/503": (r) => [200, 429, 503].includes(r.status) });
  if (res.status === 503) sleep(Number(res.headers["Retry-After"] || 1));
}

export function handleSummary(data) {
  const out = {};
  if (__ENV.SUMMARY_JSON) out[__ENV.SUMMARY_JSON] = JSON.stringify(data, null, 2);
  const m = data.metrics;
  const browse = m["http_req_duration{scenario:browse}"];
  const lines = [
    `browse  P95 = ${browse ? browse.values["p(95)"].toFixed(1) : "?"} ms`,
    `login OK P95 = ${m.login_ok_duration ? m.login_ok_duration.values["p(95)"].toFixed(1) : "?"} ms`,
    `login 503 rate = ${m.login_rejected ? (m.login_rejected.values.rate * 100).toFixed(1) : "?"} %`,
  ];
  out.stdout = lines.join("\n") + "\n";
  return out;
}
