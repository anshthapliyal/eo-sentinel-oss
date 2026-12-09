#!/usr/bin/env node
// Loads the synthetic demo dataset (dataset.json) into a running EO Sentinel backend through its public API, so the
// dashboard has incidents, investigation jobs, AI findings and status history to show. It plays both roles: the
// administrator (creates a runner key and investigation jobs) and the runner (claims the jobs, submits grouped
// evidence and analysis results). Nothing is written to the database directly.
//
// Use it on a local or demo backend only: it creates a runner named "demo-seed-runner-<time>" and four jobs, and a
// real runner polling the same backend could pick the jobs up first.
//
//   EO_URL=http://localhost:8080 EO_EMAIL=admin@example.com EO_PASSWORD='<your admin password>' node samples/demo-data/seed.mjs
//
// The administrator must already have changed the bootstrap password (sign in once in the dashboard).
// Node 18+ only, no dependencies.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { randomUUID } from 'node:crypto';

const BASE = (process.env.EO_URL ?? 'http://localhost:8080').replace(/\/+$/, '');
const EMAIL = process.env.EO_EMAIL;
const PASSWORD = process.env.EO_PASSWORD;
const data = JSON.parse(readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'dataset.json'), 'utf8'));

if (!EMAIL || !PASSWORD) {
  console.error('Set EO_EMAIL and EO_PASSWORD (an ADMIN account) and, if not local, EO_URL.');
  process.exit(2);
}

async function call(method, path, { token, runnerKey, body, idempotent } = {}) {
  const headers = { Accept: 'application/json' };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (token) headers.Authorization = `Bearer ${token}`;
  if (runnerKey) headers.Authorization = `Runner ${runnerKey}`;
  if (idempotent) headers['Idempotency-Key'] = randomUUID();
  const res = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  const json = text ? JSON.parse(text) : null;
  if (!res.ok) {
    const detail = json?.detail ?? text;
    const errors = json?.errors ? ` ${JSON.stringify(json.errors)}` : '';
    throw new Error(`${method} ${path} -> HTTP ${res.status} ${json?.code ?? ''}: ${detail}${errors}`);
  }
  return { status: res.status, json };
}

const iso = (date) => date.toISOString();
const hoursAgo = (h) => new Date(Date.now() - h * 3_600_000);

/** The occurrences body a runner would submit for a job: the dataset's groups, timed inside the job's window. */
function occurrencesBody(job, start, end) {
  const span = end.getTime() - start.getTime();
  const groups = job.groups.map((key, i) => {
    const g = data.groups[key];
    const first = new Date(start.getTime() + span * (0.1 + 0.05 * i));
    const last = new Date(end.getTime() - span * (0.05 + 0.03 * i));
    return {
      level: g.level, exceptionType: g.exceptionType, logger: g.logger, normalisedMessage: g.normalisedMessage,
      message: g.message, appFrame: g.appFrame, endpoint: g.endpoint, firstSeen: iso(first), lastSeen: iso(last),
      count: g.count,
      occurrences: g.occurrences.map((o) => ({ ...o, at: iso(last) })),
    };
  });
  const redactionCounts = { USER_SESSION_ID: Math.round(job.linesRead / 40), EMAIL: 3, IP: 2, PHONE: 2 };
  return {
    linesRead: job.linesRead, stitchingFailures: 0, redactionCounts,
    deployedShas: data.deployedShas, deployedShaSource: 'BRANCH_HEAD', groups,
  };
}

async function claim(runnerKey, expectedId) {
  const next = await call('GET', '/api/runner/jobs/next', { runnerKey });
  if (next.status === 204 || next.json?.id !== expectedId) {
    throw new Error('Another pending job was claimed first. Stop any runner that polls this backend, cancel '
      + 'pending jobs on the dashboard, and run the seed again.');
  }
}

async function main() {
  console.log(`Seeding demo data into ${BASE}`);
  const login = await call('POST', '/api/auth/login', { body: { email: EMAIL, password: PASSWORD } });
  if (login.json.user.mustChangePassword) {
    throw new Error('This account must change its password first: sign in to the dashboard once, then run again.');
  }
  if (login.json.user.role !== 'ADMIN') throw new Error('EO_EMAIL must be an ADMIN account.');
  const token = login.json.token;

  const runnerName = `${data.runnerName}-${Date.now().toString(36)}`;
  const runnerKey = (await call('POST', '/api/runners', { token, body: { name: runnerName } })).json.apiKey;
  await call('POST', '/api/runner/hello', { runnerKey, body: { version: 'demo-seed', hostname: 'demo-host' } });
  console.log(`  runner ${runnerName} created`);

  const fingerprints = {};
  for (const job of data.jobs) {
    const end = hoursAgo(job.endHoursAgo);
    const start = new Date(end.getTime() - job.hours * 3_600_000);
    const created = await call('POST', '/api/jobs', {
      token, body: { environment: data.environment, windowStart: iso(start), windowEnd: iso(end) },
    });
    const id = created.json.id;

    if (job.then === 'fail') {
      for (let attempt = 0; attempt < 5; attempt++) {
        await claim(runnerKey, id);
        const failed = await call('POST', `/api/runner/jobs/${id}/fail`, { runnerKey, idempotent: true, body: job.fail });
        if (failed.json.status === 'FAILED') break;
      }
      console.log(`  job "${job.label}": FAILED (${job.fail.code})`);
      continue;
    }

    await claim(runnerKey, id);
    await call('POST', `/api/runner/jobs/${id}/heartbeat`, {
      runnerKey, body: { stage: 'COLLECTING', message: `Reading ${job.linesRead} lines from Loki (demo data)` },
    });
    const occ = await call('POST', `/api/runner/jobs/${id}/occurrences`, {
      runnerKey, idempotent: true, body: occurrencesBody(job, start, end),
    });
    occ.json.incidents.forEach((ref, i) => { fingerprints[job.groups[i]] = ref.fingerprint; });

    if (job.then === 'analyse' && occ.json.jobStatus === 'READY_FOR_REVIEW') {
      await call('POST', `/api/runner/jobs/${id}/analysis/start`, { runnerKey });
      const findings = job.groups
        .filter((key) => data.findings[key])
        .map((key) => ({ fingerprint: fingerprints[key], ...data.findings[key] }));
      const result = { schemaVersion: '1', jobId: id, notes: 'Demo analysis (synthetic data).', findings };
      const done = await call('POST', `/api/runner/jobs/${id}/complete`, { runnerKey, idempotent: true, body: result });
      console.log(`  job "${job.label}": COMPLETED with ${done.json.findings} findings`);
    } else {
      console.log(`  job "${job.label}": ${occ.json.jobStatus} (${occ.json.activeIncidents} incidents to review)`);
    }
  }

  const incidents = (await call('GET', '/api/incidents?size=100', { token })).json.items;
  for (const change of data.statusChanges) {
    const incident = incidents.find((i) => i.fingerprint === fingerprints[change.group]);
    if (!incident) continue;
    await call('PATCH', `/api/incidents/${incident.id}/status`, {
      token, body: { status: change.status, reason: change.reason },
    });
    console.log(`  incident "${incident.title}": ${change.status}`);
  }
  console.log(`Done. Open the dashboard and sign in as ${EMAIL}.`);
}

main().catch((e) => {
  console.error(`Seeding failed: ${e.message}`);
  process.exit(1);
});
