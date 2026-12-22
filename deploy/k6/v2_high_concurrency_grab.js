import http from 'k6/http';
import { check } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

/**
 * 压测 V2 架构升级脚本：16 分桶 + Redis Lua 原子预扣 + RocketMQ 事务消息异步建单
 *
 * 运行示例:
 *   k6 run deploy/k6/v2_high_concurrency_grab.js
 *   k6 run -e BASE_URL=http://127.0.0.1:8080 -e USER_POOL_SIZE=1600 -e TARGET_RPS=3000 -e DURATION=60s deploy/k6/v2_high_concurrency_grab.js
 *   k6 run -e JWT_TOKEN=<token> -e HOLDER_ID=50001 -e FETCH_GRAB_TOKEN=true deploy/k6/v2_high_concurrency_grab.js
 *
 * 说明:
 *   - 支持 -e USER_POOL_SIZE=N (默认 5，导入 seed_loadtest_users.sql 后可设为 200~2000)
 *   - 每个 VU 独立绑定专属账号/观演人，避免并发覆写防刷令牌 (10006) 与迅速撞限购 (30002)
 *   - 严格对齐 specs/02 错误码契约: 0 / 20005 / 30001 / 30002 / 42900 / 10006 / 40100
 *
 * 验收参考 (见 architecture_design.md):
 *   - QPS >= 3,000, P99 < 80ms, 0 超卖, 尾票 0 少卖
 */

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const EVENT_ID = Number(__ENV.EVENT_ID || 1001);
const TIER_ID = Number(__ENV.TIER_ID || 2001);
const USER_POOL_SIZE = Math.max(1, Math.min(2000, Number(__ENV.USER_POOL_SIZE || 5)));
const LOGIN_BATCH_SIZE = Math.max(1, Math.min(100, Number(__ENV.LOGIN_BATCH_SIZE || 50)));
const TARGET_RPS = Number(__ENV.TARGET_RPS || 1000);
const DURATION = __ENV.DURATION || '40s';
const PRE_ALLOCATED_VUS = Number(__ENV.PRE_ALLOCATED_VUS || 200);
const MAX_VUS = Number(__ENV.MAX_VUS || 800);
const SEED_PASSWORD = __ENV.SEED_PASSWORD || 'secret';
const JWT_TOKEN = __ENV.JWT_TOKEN || '';
const OVERRIDE_HOLDER_ID = Number(__ENV.HOLDER_ID || 0);
const FETCH_GRAB_TOKEN = (__ENV.FETCH_GRAB_TOKEN || 'true').toLowerCase() !== 'false';
const DUPLICATE_PROB = Number(__ENV.DUPLICATE_PROB || 0.02);

const grabLatency = new Trend('grab_v2_latency_ms', true);
const grabSuccessOrHandled = new Rate('grab_v2_handled_rate');
const respAccepted = new Counter('grab_v2_accepted');
const respSoldOut = new Counter('grab_v2_sold_out');
const respLimitExceeded = new Counter('grab_v2_limit_exceeded');
const respDuplicate = new Counter('grab_v2_duplicate');
const respGrabTokenInvalid = new Counter('grab_v2_grab_token_invalid');
const respUnauthorized = new Counter('grab_v2_unauthorized');
const respRateLimited = new Counter('grab_v2_rate_limited');
const respHttpError = new Counter('grab_v2_http_error');
const respOther = new Counter('grab_v2_other');

const lastKeyPerVu = {};

export const options = {
  scenarios: {
    high_concurrency_sharded_grab: {
      executor: 'ramping-arrival-rate',
      startRate: Math.max(50, Math.floor(TARGET_RPS * 0.2)),
      timeUnit: '1s',
      preAllocatedVUs: PRE_ALLOCATED_VUS,
      maxVUs: MAX_VUS,
      stages: [
        { duration: '10s', target: TARGET_RPS },
        { duration: DURATION, target: TARGET_RPS },
        { duration: '10s', target: 0 },
      ],
    },
  },
  thresholds: {
    grab_v2_latency_ms: ['p(95)<50', 'p(99)<80'],
    grab_v2_handled_rate: ['rate>0.99'],
  },
};

function makeTraceId(prefix) {
  const rand = Math.floor(Math.random() * 1e9).toString(36);
  const raw = `${prefix}${__VU || 0}${__ITER || 0}${Date.now().toString(36)}${rand}`.replace(/[^A-Za-z0-9]/g, '');
  return raw.padEnd(20, '0').slice(0, 32);
}

function makeIdempotencyKey() {
  const reuse = Math.random() < DUPLICATE_PROB && lastKeyPerVu[__VU];
  if (reuse) {
    return lastKeyPerVu[__VU];
  }
  const key = `v2${__VU}${__ITER}${Date.now()}${Math.floor(Math.random() * 1e6)}`;
  lastKeyPerVu[__VU] = key;
  return key;
}

function buildSeedAccount(seq) {
  const userId = 10000 + seq;
  const phone = `138${String(seq).padStart(8, '0')}`;
  let holderIds;
  if (seq === 1) {
    holderIds = [50001, 50002];
  } else if (seq >= 2 && seq <= 5) {
    holderIds = [50001 + seq];
  } else {
    // 严格匹配 seed_loadtest_users.sql: holder_id = 50001 + n = user_id + 40001
    holderIds = [userId + 40001];
  }
  return { seq, phone, userId, holderIds };
}

export function setup() {
  if (JWT_TOKEN) {
    return {
      sessions: [
        {
          userId: 10001,
          holderIds: OVERRIDE_HOLDER_ID > 0 ? [OVERRIDE_HOLDER_ID] : [50001],
          accessToken: JWT_TOKEN,
        },
      ],
    };
  }

  const sessions = [];
  for (let start = 1; start <= USER_POOL_SIZE; start += LOGIN_BATCH_SIZE) {
    const end = Math.min(USER_POOL_SIZE, start + LOGIN_BATCH_SIZE - 1);
    const accounts = [];
    const requests = [];

    for (let seq = start; seq <= end; seq++) {
      const acc = buildSeedAccount(seq);
      accounts.push(acc);
      requests.push([
        'POST',
        `${BASE_URL}/api/v1/auth/login`,
        JSON.stringify({ phone: acc.phone, password: SEED_PASSWORD }),
        {
          headers: {
            'Content-Type': 'application/json',
            'X-Trace-Id': makeTraceId(`v2l${seq}`),
          },
          tags: { name: 'POST /api/v1/auth/login' },
        },
      ]);
    }

    const responses = http.batch(requests);
    for (let i = 0; i < responses.length; i++) {
      const loginRes = responses[i];
      const acc = accounts[i];
      if (loginRes && loginRes.status === 200) {
        try {
          const body = loginRes.json();
          const token = body && body.code === 0 && body.data && body.data.accessToken;
          if (token) {
            sessions.push({
              userId: (body.data && body.data.userId) || acc.userId,
              holderIds: acc.holderIds,
              accessToken: token,
            });
          }
        } catch (_) {
          // 忽略单账号解析失败，保留其余已登录会话
        }
      }
    }
  }

  if (sessions.length === 0) {
    console.error('[setup] No seed accounts logged in successfully. Requests will likely return 40100.');
  } else {
    console.log(`[setup] Logged in ${sessions.length}/${USER_POOL_SIZE} seed accounts.`);
  }
  return { sessions };
}

function resolveGrabToken(authHeaders) {
  if (!FETCH_GRAB_TOKEN) {
    return '';
  }
  const tokenRes = http.post(
    `${BASE_URL}/api/v1/orders/grab-token`,
    JSON.stringify({ eventId: EVENT_ID }),
    { headers: authHeaders, tags: { name: 'POST /api/v1/orders/grab-token' } }
  );
  if (tokenRes.status === 200) {
    try {
      const body = tokenRes.json();
      if (body && body.code === 0 && body.data && body.data.grabToken) {
        return body.data.grabToken;
      }
    } catch (_) {
      return '';
    }
  }
  return '';
}

function classifyResponse(res) {
  if (res.status === 401) {
    respUnauthorized.add(1);
    return false;
  }
  if (res.status === 429) {
    respRateLimited.add(1);
    return true;
  }
  if (res.status >= 500 || res.status === 0) {
    respHttpError.add(1);
    return false;
  }

  let body = null;
  try {
    body = res.json();
  } catch (_) {
    if (res.status === 202) {
      respAccepted.add(1);
      return true;
    }
    respOther.add(1);
    return res.status < 500;
  }

  const code = Number(body && body.code);
  if (code === 0 && (res.status === 202 || res.status === 200)) {
    respAccepted.add(1);
    return true;
  }
  if (code === 20005) {
    respSoldOut.add(1);
    return true;
  }
  if (code === 30001) {
    respDuplicate.add(1);
    return true;
  }
  if (code === 30002) {
    respLimitExceeded.add(1);
    return true;
  }
  if (code === 10006) {
    respGrabTokenInvalid.add(1);
    return true;
  }
  if (code === 40100) {
    respUnauthorized.add(1);
    return false;
  }
  if (code === 42900) {
    respRateLimited.add(1);
    return true;
  }

  respOther.add(1);
  return res.status < 500;
}

export default function (data) {
  const sessions = (data && data.sessions) || [];
  // 按 VU 独立绑定专属账号，防止多 VU 并发覆写同一用户的防刷令牌 (10006)
  const slot = sessions.length > 0 ? (__VU - 1) % sessions.length : 0;
  const session = sessions.length > 0
    ? sessions[slot]
    : { userId: 10001, holderIds: [50001], accessToken: '' };

  const holderId = session.holderIds[__ITER % session.holderIds.length];

  const baseHeaders = {
    'Content-Type': 'application/json',
    'X-Trace-Id': makeTraceId('v2grab'),
  };
  if (session.accessToken) {
    baseHeaders['Authorization'] = `Bearer ${session.accessToken}`;
  }

  const grabToken = resolveGrabToken(baseHeaders);
  const idempotencyKey = makeIdempotencyKey();

  const grabHeaders = Object.assign({}, baseHeaders, {
    'X-Idempotency-Key': idempotencyKey,
    'X-Grab-Token': grabToken,
  });

  const payload = JSON.stringify({
    eventId: EVENT_ID,
    tierId: TIER_ID,
    ticketCount: 1,
    holderIds: [holderId],
  });

  const res = http.post(`${BASE_URL}/api/v1/orders/grab`, payload, {
    headers: grabHeaders,
    tags: { name: 'POST /api/v1/orders/grab (V2)' },
    timeout: '3s',
  });

  grabLatency.add(res.timings.duration);
  const handled = classifyResponse(res);
  grabSuccessOrHandled.add(handled);

  check(res, {
    'status is not 5xx': (r) => r.status > 0 && r.status < 500,
    'latency under 80ms': (r) => r.timings.duration < 80,
  });
}

export function handleSummary(data) {
  const m = data.metrics;
  const lat = (m.grab_v2_latency_ms && m.grab_v2_latency_ms.values) || {};
  const totalReqs = (m.http_reqs && m.http_reqs.values && m.http_reqs.values.count) || 0;
  const rps = (m.http_reqs && m.http_reqs.values && m.http_reqs.values.rate) || 0;
  const handledRate = (m.grab_v2_handled_rate && m.grab_v2_handled_rate.values && m.grab_v2_handled_rate.values.rate) || 0;
  const getCount = (name) => (m[name] && m[name].values && m[name].values.count) || 0;

  const lines = [
    '',
    '======= V2 High-Concurrency Grab Load Test Summary =======',
    `Target URL            : ${BASE_URL}/api/v1/orders/grab`,
    `User Pool Size        : ${USER_POOL_SIZE}`,
    `Target Arrival RPS    : ${TARGET_RPS} req/s`,
    `Actual Throughput     : ${totalReqs} reqs (${rps.toFixed(2)} req/s)`,
    `Handled Rate          : ${(handledRate * 100).toFixed(2)}%`,
    `Latency avg / med     : ${(lat.avg || 0).toFixed(2)}ms / ${(lat.med || 0).toFixed(2)}ms`,
    `Latency P95 / P99     : ${(lat['p(95)'] || 0).toFixed(2)}ms / ${(lat['p(99)'] || 0).toFixed(2)}ms`,
    '--- Response Breakdown (specs/02 ErrorCode) ---',
    `Accepted (code=0)     : ${getCount('grab_v2_accepted')}`,
    `Sold Out (20005)      : ${getCount('grab_v2_sold_out')}`,
    `Duplicate (30001)     : ${getCount('grab_v2_duplicate')}`,
    `Limit Exceeded (30002): ${getCount('grab_v2_limit_exceeded')}`,
    `Token Invalid (10006) : ${getCount('grab_v2_grab_token_invalid')}`,
    `Unauthorized (40100)  : ${getCount('grab_v2_unauthorized')}`,
    `Rate Limited (42900)  : ${getCount('grab_v2_rate_limited')}`,
    `HTTP 5xx / NetErr     : ${getCount('grab_v2_http_error')}`,
    `Other                 : ${getCount('grab_v2_other')}`,
    '==========================================================',
    '',
  ];

  return {
    stdout: lines.join('\n'),
  };
}
