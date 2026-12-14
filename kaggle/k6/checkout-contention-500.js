// 500 distinct customers submit one checkout each against 50 units of food #1.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import execution from 'k6/execution';
import { setup as checkoutSetup } from './checkout.js';
import { BASE_URL, bearer, SUMMARY_STATS } from './lib.js';

const buyers = 500;
const created = new Counter('checkout_created');
const soldOut = new Counter('checkout_insufficient_stock');
const lockConflict = new Counter('checkout_lock_conflict');
const unavailable = new Counter('checkout_unavailable');
const admissionBusy = new Counter('checkout_admission_busy');
const resourceUnavailable = new Counter('checkout_resource_unavailable');
const other = new Counter('checkout_other_errors');
const okDuration = new Trend('checkout_success_duration', true);
const soldOutDuration = new Trend('checkout_soldout_duration', true);
const probeDuration = new Trend('browse_during_checkout_duration', true);
const probeErrors = new Counter('browse_during_checkout_errors');
export const options = {
  scenarios: {
    default: { executor:'per-vu-iterations', vus:buyers, iterations:1, maxDuration:'120s', exec:'checkout' },
    probe: { executor:'constant-vus', vus:3, duration:'5s', exec:'probe' },
  },
  setupTimeout:'300s', summaryTrendStats:SUMMARY_STATS,
  thresholds: { checkout_created:['count==50'], checkout_insufficient_stock:['count==450'],
    checkout_lock_conflict:['count==0'], checkout_unavailable:['count==0'], checkout_other_errors:['count==0'] },
};
export function setup() {
  const {tokens} = checkoutSetup();
  if (tokens.length < buyers) throw new Error('Set VU_SCALE=1 to prepare 500 buyers');
  for (let start=0; start<buyers; start+=20) {
    const responses=http.batch(tokens.slice(start,start+20).map(token => ({
      method:'POST', url:`${BASE_URL}/api/cart/items`, body:JSON.stringify({foodId:1,quantity:1}),
      params:{headers:bearer(token),tags:{ep:'setup'}},
    })));
    if (responses.some(r => r.status !== 200)) throw new Error(`Cannot prepare carts for buyers ${start+1}–${start+20}`);
  }
  return {tokens};
}
export function checkout(data) {
  const response=http.post(`${BASE_URL}/api/orders`,
    JSON.stringify({orderType:'DINE_IN',tableNumber:'B05',paymentMethod:'CASH'}),
    {headers:bearer(data.tokens[execution.scenario.iterationInTest]),tags:{ep:'order'},timeout:'30s',
      responseCallback:http.expectedStatuses(201,409)});
  let code='';
  try { code=response.json('code') || ''; } catch (_) { /* transport or non-JSON error */ }
  const success=response.status===201;
  const insufficient=response.status===409 && code==='INSUFFICIENT_STOCK';
  const concurrent=response.status===409 && code==='CONCURRENT_UPDATE';
  const busy=response.status===503;
  created.add(success ? 1 : 0); soldOut.add(insufficient ? 1 : 0);
  lockConflict.add(concurrent ? 1 : 0); unavailable.add(busy ? 1 : 0);
  admissionBusy.add(busy && code === 'CHECKOUT_BUSY' ? 1 : 0);
  resourceUnavailable.add(busy && code !== 'CHECKOUT_BUSY' ? 1 : 0);
  other.add(!(success || insufficient || concurrent || busy) ? 1 : 0);
  if (success) okDuration.add(response.timings.duration);
  if (insufficient) soldOutDuration.add(response.timings.duration);
  check(response, {'checkout created or sold out': () => success || insufficient});
}

export function probe() {
  const response=http.get(`${BASE_URL}/api/foods/search?q=pho`, {tags:{ep:'probe'},timeout:'10s'});
  probeDuration.add(response.timings.duration);
  probeErrors.add(response.status === 200 ? 0 : 1);
  check(response, {'browse during checkout': r => r.status === 200});
  sleep(0.1);
}
