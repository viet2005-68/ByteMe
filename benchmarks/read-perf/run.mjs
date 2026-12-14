import http from 'node:http';
import { monitorEventLoopDelay, performance } from 'node:perf_hooks';
import { setTimeout as wait } from 'node:timers/promises';

const baseUrl = new URL(process.env.BYTEME_BASE_URL ?? 'http://127.0.0.1:18080');
const levels = (process.env.BYTEME_VUS ?? '50,200,500').split(',').map(Number);
const repeats = Number(process.env.BYTEME_REPEATS ?? 3);
const warmSeconds = Number(process.env.BYTEME_WARM_SECONDS ?? 5);
const durationSeconds = Number(process.env.BYTEME_DURATION_SECONDS ?? 15);
const cooldownSeconds = Number(process.env.BYTEME_COOLDOWN_SECONDS ?? 0);
const scenarios = (process.env.BYTEME_SCENARIOS ?? 'browse,employee-queue').split(',');
const orderFilter = process.env.BYTEME_ORDER_FILTER ?? 'mixed';
const orderFilters = { queue: '', pending: '&status=PENDING', delivery: '&orderType=DELIVERY',
    completed: '&status=COMPLETED&orderType=DINE_IN' };
const keywords = ['phở', 'bún', 'cơm', 'gỏi', 'bánh', 'chè', 'súp', 'cháo', 'trà', 'cà phê'];

function request(agent, path, { token, body, includeBody = false } = {}) {
    const start = performance.now();
    return new Promise(resolve => {
        const headers = {};
        if (token) headers.Authorization = `Bearer ${token}`;
        if (body) {
            headers['Content-Type'] = 'application/json';
            headers['Content-Length'] = Buffer.byteLength(body);
        }
        const finish = (status, text = '') => resolve({ status, text, ms: performance.now() - start });
        const req = http.request(new URL(path, baseUrl), { agent, headers, method: body ? 'POST' : 'GET' }, res => {
            let text = '';
            res.on('data', chunk => {
                if (includeBody) text += chunk;
            });
            res.on('end', () => finish(res.statusCode, text));
            res.on('error', () => finish(0));
        });
        req.on('error', () => finish(0));
        req.setTimeout(10_000, () => req.destroy());
        req.end(body);
    });
}

function routes(scenario, vu, step) {
    const i = vu + step;
    if (scenario === 'employee-queue') {
        const filter = orderFilter === 'mixed' ? Object.values(orderFilters)[i % 4] : orderFilters[orderFilter];
        return ['orders', `/api/orders?page=${i % 20}&size=20${filter}`];
    }
    switch (step % 3) {
        case 0:
            return ['foods', `/api/foods?categoryId=${1 + i % 6}`];
        case 1:
            return ['search', `/api/foods/search?q=${encodeURIComponent(keywords[i % keywords.length])}`];
        default:
            return ['food-detail', `/api/foods/${10_000 + i % 32}`];
    }
}

function summarize(samples, seconds) {
    const byStatus = {};
    for (const { status } of samples) byStatus[status] = (byStatus[status] ?? 0) + 1;
    const latencies = samples.map(({ ms }) => ms).sort((a, b) => a - b);
    const percentile = p => latencies.length ? +(latencies[Math.ceil(latencies.length * p) - 1].toFixed(2)) : null;
    return {
        requests: latencies.length,
        p50Ms: percentile(.50), p95Ms: percentile(.95), p99Ms: percentile(.99),
        successfulRps: +((byStatus[200] ?? 0) / seconds).toFixed(2),
        errorPercent: latencies.length ? +(100 * (1 - (byStatus[200] ?? 0) / latencies.length)).toFixed(3) : null,
        byStatus,
    };
}

async function run(scenario, vus, repeat, token) {
    const agent = new http.Agent({ keepAlive: true, maxSockets: vus });
    const delay = monitorEventLoopDelay({ resolution: 20 });
    const start = performance.now();
    const warmEnd = start + warmSeconds * 1000;
    const deadline = warmEnd + durationSeconds * 1000;
    const buckets = new Map();
    delay.enable();
    await Promise.all(Array.from({ length: vus }, async (_, vu) => {
        let step = vu % 3;
        while (performance.now() < deadline) {
            const [label, path] = routes(scenario, vu, step++);
            const started = performance.now();
            const result = await request(agent, path, { token: scenario === 'employee-queue' ? token : undefined });
            if (started < warmEnd) continue;
            if (!buckets.has(label)) buckets.set(label, []);
            buckets.get(label).push(result);
        }
    }));
    delay.disable();
    agent.destroy();
    const measurementSeconds = (performance.now() - warmEnd) / 1000;
    const endpoints = Object.fromEntries([...buckets].map(([label, samples]) =>
        [label, summarize(samples, measurementSeconds)]));
    return {
        scenario, vus, repeat, orderFilter, warmSeconds, durationSeconds, measurementSeconds: +measurementSeconds.toFixed(3),
        clientEventLoopP95Ms: +(delay.percentile(95) / 1e6).toFixed(2),
        all: summarize([...buckets.values()].flat(), measurementSeconds), endpoints,
    };
}

if (baseUrl.protocol !== 'http:' || !levels.every(vus => Number.isInteger(vus) && vus > 0)
    || !Number.isInteger(repeats) || repeats < 1
    || !Number.isFinite(durationSeconds) || durationSeconds <= 0
    || !Number.isFinite(warmSeconds) || warmSeconds < 0
    || !Number.isFinite(cooldownSeconds) || cooldownSeconds < 0
    || !scenarios.every(scenario => ['browse', 'employee-queue'].includes(scenario))
    || !(orderFilter === 'mixed' || Object.hasOwn(orderFilters, orderFilter))) {
    throw new Error('Invalid benchmark settings');
}
const tokenAgent = new http.Agent();
const login = await request(tokenAgent, '/api/auth/token', {
    body: JSON.stringify({ email: 'huong.employee@byteme.example', password: 'ByteMeDemo!2026' }),
    includeBody: true,
});
tokenAgent.destroy();
if (login.status !== 200) throw new Error(`Seed employee login failed: ${login.status}`);
const { accessToken: token } = JSON.parse(login.text);
if (!token) throw new Error('Missing benchmark employee token');
let runsRemaining = levels.length * repeats * scenarios.length;
for (const vus of levels) {
    for (let repeat = 1; repeat <= repeats; repeat++) {
        const order = repeat % 2 ? scenarios : scenarios.slice().reverse();
        for (const scenario of order) {
            const result = await run(scenario, vus, repeat, token);
            process.stdout.write(JSON.stringify(result) + '\n');
            process.stderr.write(`${scenario}, ${vus} VU, repeat ${repeat}: P95 ${result.all.p95Ms} ms\n`);
            if (--runsRemaining && cooldownSeconds) await wait(cooldownSeconds * 1000);
        }
    }
}
