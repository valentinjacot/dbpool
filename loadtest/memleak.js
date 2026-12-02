// Memory-leak scenario (k6 version of memleak.sh). Independent of the
// orders pool overload: switches on the leaky snapshot cache in inventory,
// then sends steady traffic to /api/inventory. Every request keeps
// KB_PER_REQUEST KB on the heap, forever.
//
// Default: grows to the service's safety cap (150 MB, heap ~85%), no user
// impact - the early-detection window. CRASH=true removes the cap: the JVM
// ends in a GC death spiral and failures propagate to checkout/frontend.
// Recovery afterwards: ./memleak.sh recover
//
// Run normal.js alongside it so the checkout path carries traffic.
//
// Run: docker run --rm --network host -v "$PWD:/scripts" grafana/k6 run /scripts/memleak.js
//      (add -e RATE_PER_SEC=10 -e DURATION=5m -e CRASH=true as needed)
import http from 'k6/http';
import { check } from 'k6';

const INVENTORY_URL = __ENV.INVENTORY_URL || 'http://localhost:8082';
const RATE_PER_SEC = Number(__ENV.RATE_PER_SEC || 5);
const DURATION = __ENV.DURATION || '10m';
const KB_PER_REQUEST = Number(__ENV.KB_PER_REQUEST || 64);
const CRASH = __ENV.CRASH === 'true';
const ADMIN = `${INVENTORY_URL}/api/inventory/admin/leak`;

export const options = {
    scenarios: {
        leak: {
            executor: 'constant-arrival-rate',
            rate: RATE_PER_SEC,
            timeUnit: '1s',
            duration: DURATION,
            preAllocatedVUs: 10,
            maxVUs: 100,
            exec: 'inventory',
        },
    },
};

export function setup() {
    let query = `kbPerRequest=${KB_PER_REQUEST}`;
    if (CRASH) {
        query += '&maxMb=0';
    } else if (__ENV.LEAK_MAX_MB) {
        query += `&maxMb=${__ENV.LEAK_MAX_MB}`;
    }
    const res = http.post(`${ADMIN}/start?${query}`);
    console.log(`leak ON: ${res.body}`);
}

export function inventory() {
    const res = http.get(`${INVENTORY_URL}/api/inventory`, { timeout: '10s' });
    check(res, { 'inventory status is 200': (r) => r.status === 200 });
}

// Stop growing but keep the leaked memory, so the high heap stays visible.
export function teardown() {
    http.post(`${ADMIN}/stop`, null, { timeout: '5s' });
}
