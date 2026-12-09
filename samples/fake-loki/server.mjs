#!/usr/bin/env node
// A stand-in for Grafana + Loki that serves synthetic logs, so the runner can be tried without access to a real
// Grafana. It answers only the two calls the runner makes:
//   GET /api/datasources/uid/<uid>                                   (the runner's `status` check)
//   GET /api/datasources/proxy/uid/<uid>/loki/api/v1/query_range     (reading logs, oldest first, in pages)
// Logs are generated on the fly for any requested window from the scenarios in demo-shop.log. Any bearer token is
// accepted. Node 18+ only, no dependencies.
//
//   node samples/fake-loki/server.mjs            # listens on http://localhost:3100
//   PORT=3200 node samples/fake-loki/server.mjs
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const PORT = Number(process.env.PORT ?? 3100);
const here = dirname(fileURLToPath(import.meta.url));
const scenarios = parseScenarios(readFileSync(join(here, 'demo-shop.log'), 'utf8'));
const HOUR_NS = 3_600_000_000_000n;
const MS_NS = 1_000_000n;

function parseScenarios(text) {
  const out = [];
  let current = null;
  for (const raw of text.split(/\r?\n/)) {
    if (raw.startsWith('#')) continue;
    const head = raw.match(/^=== (\S+) every=(\d+)(?: offset=(\d+))?$/);
    if (head) {
      current = { name: head[1], every: Number(head[2]), offset: Number(head[3] ?? 0), lines: [] };
      out.push(current);
    } else if (current && raw.trim() !== '') {
      current.lines.push(raw);
    }
  }
  return out;
}

const pad = (n, w = 2) => String(n).padStart(w, '0');
function stamp(ns) {
  const d = new Date(Number(ns / MS_NS));
  return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())} ` +
    `${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}:${pad(d.getUTCSeconds())}.${pad(d.getUTCMilliseconds(), 3)}`;
}

/** Every generated line with a timestamp in [startNs, endNs), oldest first. */
function linesBetween(startNs, endNs) {
  const now = BigInt(Date.now()) * MS_NS;
  const end = endNs < now ? endNs : now;
  const out = [];
  for (let hour = (startNs / HOUR_NS) - 1n; hour * HOUR_NS < end; hour++) {
    for (const s of scenarios) {
      if (hour % BigInt(s.every) !== 0n) continue;
      const n = Number(hour % 100000n);
      const trace = `${hour.toString(16)}${s.name.length.toString(16)}`.padStart(16, '0').slice(-16) + '-' + s.name;
      let ts = hour * HOUR_NS + BigInt(s.offset) * 60n * 1000n * MS_NS;
      for (const line of s.lines) {
        if (ts >= startNs && ts < end) {
          const text = line
            .replace(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}/, stamp(ts))
            .replaceAll('{TRACE}', trace)
            .replaceAll('{N}', String(n));
          out.push([ts, text]);
        }
        ts += MS_NS;
      }
    }
  }
  return out.sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0));
}

/** {container_name="/demo-shop-backend"} becomes { container_name: "/demo-shop-backend" }. */
function labels(selector) {
  const out = {};
  for (const m of (selector ?? '').matchAll(/(\w+)\s*=\s*"([^"]*)"/g)) out[m[1]] = m[2];
  return Object.keys(out).length ? out : { container_name: '/demo-shop-backend' };
}

function send(res, status, body) {
  res.writeHead(status, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(body));
}

createServer((req, res) => {
  const url = new URL(req.url, `http://localhost:${PORT}`);
  if (!/^Bearer \S+/.test(req.headers.authorization ?? '')) {
    return send(res, 401, { message: 'Unauthorized: send any bearer token' });
  }
  const ds = url.pathname.match(/^\/api\/datasources\/uid\/([^/]+)$/);
  if (ds) {
    return send(res, 200, { uid: ds[1], name: 'Loki (fake, synthetic demo logs)', type: 'loki' });
  }
  if (/^\/api\/datasources\/proxy\/uid\/[^/]+\/loki\/api\/v1\/query_range$/.test(url.pathname)) {
    const start = BigInt(url.searchParams.get('start') ?? '0');
    const end = BigInt(url.searchParams.get('end') ?? String(BigInt(Date.now()) * MS_NS));
    const limit = Number(url.searchParams.get('limit') ?? 5000);
    const values = linesBetween(start, end).slice(0, limit).map(([ts, text]) => [ts.toString(), text]);
    console.log(`${new Date().toISOString()} query_range ${values.length} lines`);
    return send(res, 200, {
      status: 'success',
      data: { resultType: 'streams', result: values.length ? [{ stream: labels(url.searchParams.get('query')), values }] : [] },
    });
  }
  send(res, 404, { message: `Not found: ${url.pathname}` });
}).listen(PORT, () => {
  console.log(`fake Loki listening on http://localhost:${PORT} (${scenarios.length} scenarios)`);
  console.log('Runner config: runner.grafana.base-url=http://localhost:' + PORT + ', any datasource-uid, any token.');
});
