// Each of 1,000 customers submits one checkout for a preloaded cart of 10 distinct foods.
import http from 'k6/http';
import { check } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import execution from 'k6/execution';
import { setup as checkoutSetup } from './checkout.js';
import { BASE_URL, bearer, SUMMARY_STATS } from './lib.js';

const buyers = 1000;
const created = new Counter('checkout_created');
const admissionBusy = new Counter('checkout_admission_busy');
const dbUnavailable = new Counter('checkout_resource_unavailable');
const lockConflict = new Counter('checkout_lock_conflict');
const insufficient = new Counter('checkout_insufficient_stock');
const other = new Counter('checkout_other_errors');
const successDuration = new Trend('checkout_success_duration', true);
const busyDuration = new Trend('checkout_busy_duration', true);
export const options = {
  scenarios: { default: { executor:'per-vu-iterations', vus:buyers, iterations:1, maxDuration:'120s' } },
  setupTimeout:'300s', summaryTrendStats:SUMMARY_STATS,
  thresholds: { checkout_created:['count==1000'], checkout_admission_busy:['count==0'],
    checkout_resource_unavailable:['count==0'], checkout_lock_conflict:['count==0'],
    checkout_insufficient_stock:['count==0'], checkout_other_errors:['count==0'],
    'http_req_duration{ep:order}':['max>=0'], 'http_reqs{ep:order}':['count>=0'] },
};
export function setup() {
  const {tokens}=checkoutSetup();
  if (tokens.length < buyers) throw new Error('Set VU_SCALE=2 to prepare 1000 buyers');
  return {tokens};
}
export default function(data) {
  const response=http.post(`${BASE_URL}/api/orders`,
    JSON.stringify({orderType:'DINE_IN',tableNumber:'B05',paymentMethod:'CASH'}),
    {headers:bearer(data.tokens[execution.scenario.iterationInTest]),tags:{ep:'order'},timeout:__ENV.CHECKOUT_REQUEST_TIMEOUT || '30s'});
  let code='';
  try { code=response.json('code') || ''; } catch (_) { /* transport or non-JSON error */ }
  const ok=response.status===201;
  const busy=response.status===503 && code==='CHECKOUT_BUSY';
  const unavailable=response.status===503 && code!=='CHECKOUT_BUSY';
  const locked=response.status===409 && code==='CONCURRENT_UPDATE';
  const noStock=response.status===409 && code==='INSUFFICIENT_STOCK';
  created.add(ok ? 1 : 0); admissionBusy.add(busy ? 1 : 0);
  dbUnavailable.add(unavailable ? 1 : 0); lockConflict.add(locked ? 1 : 0);
  insufficient.add(noStock ? 1 : 0); other.add(!(ok || busy || unavailable || locked || noStock) ? 1 : 0);
  if (ok) successDuration.add(response.timings.duration);
  if (busy) busyDuration.add(response.timings.duration);
  check(response, {'checkout created': () => ok});
}
