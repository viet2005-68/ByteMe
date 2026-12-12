// Workloads are isolated by the runner; each VU owns one benchmark customer.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { setup as checkoutSetup } from './checkout.js';
import { BASE_URL, login, bearer, standardStages, thresholdsFor, SUMMARY_STATS } from './lib.js';

const mode = __ENV.WRITE_MODE || 'cart';
const errors = new Counter('write_invalid_outcomes');
const expected = http.expectedStatuses({ min: 200, max: 299 }, 409);
export const options = {
  stages: standardStages(), setupTimeout: '300s', summaryTrendStats: SUMMARY_STATS,
  thresholds: { ...thresholdsFor(['add','update','remove','order','cancel','confirm','admin']),
    write_invalid_outcomes: ['count==0'] },
};
const orderBody = JSON.stringify({orderType:'DINE_IN', tableNumber:'B05', paymentMethod:'CASH'});
function verify(ok, name, response) {
  errors.add(ok ? 0 : 1);
  return check(response, {[name]: () => ok});
}
export function setup() {
  const data = checkoutSetup();
  const employee = login('huong.employee@byteme.example', {ep:'setup'});
  const admin = login('admin@byteme.example', {ep:'setup'});
  const food = http.get(`${BASE_URL}/api/foods/1`, {tags:{ep:'setup'}});
  if (employee.status !== 200 || admin.status !== 200 || food.status !== 200) throw new Error('setup failed');
  return {tokens:data.tokens, employee:employee.json('accessToken'), admin:admin.json('accessToken'), food:food.json()};
}
export default function(data) {
  const customer = bearer(data.tokens[(__VU - 1) % data.tokens.length]);
  const foodId = mode === 'distributed' ? [1,2,3,4,5,7,8,9][(__VU - 1) % 8] : 1;
  const add = http.post(`${BASE_URL}/api/cart/items`, JSON.stringify({foodId,quantity:1}), {headers:customer,tags:{ep:'add'}});
  if (!verify(add.status === 200, 'add', add)) return;
  if (mode === 'cart') {
    const item = add.json('items').find(x => x.food && x.food.id === foodId);
    if (!verify(!!item, 'cart item exists', add)) return;
    const update = http.put(`${BASE_URL}/api/cart/items/${item.id}`, JSON.stringify({quantity:2}), {headers:customer,tags:{ep:'update'}});
    if (!verify(update.status === 200, 'update', update)) return;
    const remove = http.del(`${BASE_URL}/api/cart/items/${item.id}`, null, {headers:customer,tags:{ep:'remove'}});
    verify(remove.status === 200 && !remove.json('items').some(x => x.food && x.food.id === foodId), 'remove', remove);
    sleep(0.1); return;
  }
  const checkoutHeaders = mode === 'hot-keyed' ? {...customer, 'Idempotency-Key': `bench-${__VU}-${__ITER}`} : customer;
  let order;
  if (mode === 'admin') {
    const f = data.food;
    const body = JSON.stringify({categoryId:f.categoryId,name:f.name,description:f.description,price:(__ITER % 2 ? 65000 : 66000),imageUrl:f.imageUrl,status:'ACTIVE'});
    const results = http.batch([
      {method:'POST',url:`${BASE_URL}/api/orders`,body:orderBody,params:{headers:customer,tags:{ep:'order'},responseCallback:expected}},
      {method:'PUT',url:`${BASE_URL}/api/foods/1`,body,params:{headers:bearer(data.admin),tags:{ep:'admin'},responseCallback:expected}},
    ]);
    order = results[0]; verify(results[1].status === 200 || results[1].status === 409, 'admin', results[1]);
  } else {
    order = http.post(`${BASE_URL}/api/orders`, orderBody, {headers:checkoutHeaders,tags:{ep:'order'},responseCallback:expected});
  }
  if (mode === 'stock' && order.status === 409) { verify(order.json('code') === 'INSUFFICIENT_STOCK', 'stock conflict', order); sleep(0.1); return; }
  if (!verify(order.status === 201, 'order', order)) return;
  if (mode === 'race') {
    const id = order.json('id');
    const second = (__ITER + __VU) % 2 === 0
      ? {method:'DELETE',url:`${BASE_URL}/api/orders/${id}`,params:{headers:customer,tags:{ep:'cancel'},responseCallback:expected}}
      : {method:'POST',url:`${BASE_URL}/api/orders/${id}/confirm`,params:{headers:bearer(data.employee),tags:{ep:'confirm'},responseCallback:expected}};
    const result = http.batch([
      {method:'DELETE',url:`${BASE_URL}/api/orders/${id}`,params:{headers:customer,tags:{ep:'cancel'},responseCallback:expected}}, second,
    ]);
    verify(result.filter(r => r.status === 200).length === 1 && result.filter(r => r.status === 409).length === 1, 'one transition wins', result[0]);
  }
  sleep(0.1);
}
