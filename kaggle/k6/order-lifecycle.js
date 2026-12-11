// Mỗi VU dùng một khách riêng: tạo đơn rồi hủy hoặc xử lý đến hoàn tất.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { setup as checkoutSetup } from './checkout.js';
import { BASE_URL, login, bearer, standardStages, thresholdsFor, SUMMARY_STATS } from './lib.js';

export const options = {
  stages: standardStages(),
  thresholds: thresholdsFor(['add', 'order', 'cancel', 'confirm', 'processing', 'complete']),
  summaryTrendStats: SUMMARY_STATS,
  setupTimeout: '300s',
};
export function setup() {
  const customers = checkoutSetup();
  const employee = login('huong.employee@byteme.example', { ep: 'setup' });
  if (employee.status !== 200) throw new Error(`employee login: ${employee.status}`);
  return { tokens: customers.tokens, employee: employee.json('accessToken') };
}
export default function(data) {
  const customer = bearer(data.tokens[(__VU - 1) % data.tokens.length]);
  const employee = bearer(data.employee);
  const add = http.post(`${BASE_URL}/api/cart/items`, JSON.stringify({foodId: 1, quantity: 1}), {headers: customer, tags: {ep: 'add'}});
  if (!check(add, {add: r => r.status === 200 || r.status === 201})) return;
  const order = http.post(`${BASE_URL}/api/orders`, JSON.stringify({orderType:'DINE_IN',tableNumber:'B05',paymentMethod:'CASH'}), {headers: customer, tags: {ep: 'order'}});
  if (!check(order, {order: r => r.status === 201})) return;
  const id = order.json('id');
  if ((__ITER + __VU) % 2 === 0) {
    check(http.del(`${BASE_URL}/api/orders/${id}`, null, {headers: customer, tags: {ep:'cancel'}}), {cancel: r => r.status === 200});
  } else {
    const confirm = http.post(`${BASE_URL}/api/orders/${id}/confirm`, null, {headers: employee, tags: {ep:'confirm'}});
    if (!check(confirm, {confirm: r => r.status === 200})) return;
    const processing = http.put(`${BASE_URL}/api/orders/${id}/status`, JSON.stringify({status:'PROCESSING'}), {headers: employee, tags: {ep:'processing'}});
    if (!check(processing, {processing: r => r.status === 200})) return;
    check(http.put(`${BASE_URL}/api/orders/${id}/status`, JSON.stringify({status:'COMPLETED'}), {headers: employee, tags: {ep:'complete'}}), {complete: r => r.status === 200});
  }
  sleep(0.1);
}
