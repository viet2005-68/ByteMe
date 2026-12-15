// Như mixed-distinct (L2) nhưng client dùng refresh token như ứng dụng thật: mỗi VU đăng nhập bằng mật khẩu
// MỘT lần (tài khoản riêng cust{VU}), sau đó mỗi vòng lặp gia hạn phiên bằng POST /api/auth/refresh thay vì
// gửi lại mật khẩu. So với L2 để thấy refresh token bỏ được bao nhiêu phép băm BCrypt.
// Cần jar có refresh token (từ nhánh phase2/refresh-token).
import http from "k6/http";
import { check, sleep } from "k6";
import exec from "k6/execution";
import { BASE_URL, JSON_HEADERS, login, bearer, benchEmail, BENCH_USERS, standardStages, thresholdsFor, SUMMARY_STATS } from "./lib.js";

export const options = {
  stages: standardStages(),
  thresholds: thresholdsFor(["foods", "search", "cart", "login", "refresh"]),
  summaryTrendStats: SUMMARY_STATS,
};

export function setup() {
  const res = login("an.customer@byteme.example", { ep: "setup" });
  return { token: res.status === 200 ? res.json("accessToken") : null };
}

let refreshToken = null; // trạng thái riêng của từng VU

export default function (data) {
  const ok = (r) => r.status === 200;
  check(http.get(`${BASE_URL}/api/foods`, { tags: { ep: "foods" } }), { foods: ok });
  check(http.get(`${BASE_URL}/api/foods/search?q=ph%E1%BB%9F`, { tags: { ep: "search" } }), { search: ok });
  check(http.get(`${BASE_URL}/api/cart`, { headers: bearer(data.token), tags: { ep: "cart" } }), { cart: ok });
  if (refreshToken) {
    const r = http.post(`${BASE_URL}/api/auth/refresh`, JSON.stringify({ refreshToken }),
      { headers: JSON_HEADERS, tags: { ep: "refresh" } });
    refreshToken = check(r, { refresh: ok }) ? r.json("refreshToken") : null;
  } else {
    const r = login(benchEmail(1 + ((exec.vu.idInTest - 1) % BENCH_USERS)));
    if (check(r, { login: ok })) refreshToken = r.json("refreshToken");
  }
  sleep(0.1);
}
