import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { vi } from 'vitest';
import { AuthService } from './core/auth.service';
import {
  IncidentDetail as IncidentDetailModel,
  IncidentSummary,
  JobDetail as JobDetailModel,
  JobView,
} from './core/models';
import { Dashboard } from './dashboard/dashboard';
import { IncidentDetail } from './incidents/incident-detail';
import { IncidentList } from './incidents/incident-list';
import { Investigate } from './jobs/investigate';
import { JOB_POLL_MS, JobDetail } from './jobs/job-detail';
import { Runners } from './runners/runners';
import { Users } from './users/users';

const iso = (offsetHours: number) => new Date(Date.now() + offsetHours * 3_600_000).toISOString();

function job(over: Partial<JobView> = {}): JobView {
  return {
    id: 'job-1', environment: 'UAT', type: 'MANUAL', windowStart: iso(-3), windowEnd: iso(-1), status: 'PENDING',
    attempt: 0, maxAttempts: 3, runnerId: null, runnerName: null, deployedShas: {}, deployedShaSource: null,
    linesRead: null, groupsFound: null, stitchingFailures: null, redactionCounts: {}, errorCode: null,
    errorMessage: null, createdAt: iso(-1), startedAt: null, completedAt: null, ...over,
  };
}

function incident(over: Partial<IncidentSummary> = {}): IncidentSummary {
  return {
    id: 'inc-1', environment: 'UAT', fingerprint: 'f'.repeat(64), title: 'NullPointerException: order is null',
    level: 'ERROR', severity: 'HIGH', status: 'OPEN', category: 'UNKNOWN', exceptionType: 'java.lang.NullPointerException',
    logger: 'com.example.shop.X', appFrame: 'OrderService.placeOrder', endpoint: 'OrderController.placeOrder', firstSeen: iso(-3),
    lastSeen: iso(-2), occurrenceCount: 7, jobOccurrenceCount: null, ...over,
  };
}

async function signIn(role: 'ADMIN' | 'VIEWER' = 'ADMIN') {
  const auth = TestBed.inject(AuthService);
  const ctl = TestBed.inject(HttpTestingController);
  auth.login('a@example.test', 'pw').subscribe();
  ctl.expectOne('/api/auth/login').flush({
    token: 't', expiresAt: iso(8), user: { id: 'u', email: 'a@example.test', role, mustChangePassword: false },
  });
}

function configure(extra: unknown[] = []) {
  sessionStorage.clear();
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'jobs/:id', children: [] }, { path: '**', children: [] }]),
      provideHttpClient(),
      provideHttpClientTesting(),
      ...(extra as never[]),
    ],
  });
}

function render<T>(component: Type<T>) {
  const fixture = TestBed.createComponent(component);
  return { fixture, el: () => fixture.nativeElement as HTMLElement };
}

describe('Dashboard', () => {
  function flushDashboard(ctl: HttpTestingController, lastCollectedHoursAgo: number | null) {
    ctl.expectOne('/api/environments').flush([{
      code: 'UAT', displayName: 'UAT', enabled: true, maxWindowHours: 168,
      lastCollectedUntil: lastCollectedHoursAgo === null ? null : iso(-lastCollectedHoursAgo),
    }]);
    ctl.expectOne((r) => r.url === '/api/jobs').flush([job({ status: 'COMPLETED', groupsFound: 3 })]);
    for (const req of ctl.match((r) => r.url === '/api/incidents')) {
      const sev = req.request.params.get('severity');
      req.flush({ items: [], total: sev === 'HIGH' ? 2 : sev === 'CRITICAL' ? 1 : 9, page: 0, size: 1 });
    }
  }

  it('shows counts, recent investigations and current data', async () => {
    configure();
    await signIn();
    const { fixture, el } = render(Dashboard);
    flushDashboard(TestBed.inject(HttpTestingController), 2);
    fixture.detectChanges();

    const text = el().textContent ?? '';
    expect(text).toContain('data current');
    expect(text).toContain('9');
    expect(text).toContain('1 critical, 2 high');
    expect(el().querySelectorAll('tbody tr').length).toBe(1);
    expect(text).toContain('Investigate UAT');
  });

  it('says data is stale after 26 hours instead of calling it healthy', async () => {
    configure();
    await signIn();
    const { fixture, el } = render(Dashboard);
    flushDashboard(TestBed.inject(HttpTestingController), 30);
    fixture.detectChanges();

    expect(el().textContent).toContain('data stale');
    expect(el().textContent).not.toContain('data current');
  });

  it('says nothing was collected when there is no collection yet, and hides Investigate from viewers', async () => {
    configure();
    await signIn('VIEWER');
    const { fixture, el } = render(Dashboard);
    flushDashboard(TestBed.inject(HttpTestingController), null);
    fixture.detectChanges();

    expect(el().textContent).toContain('no data yet');
    expect(el().textContent).not.toContain('Investigate UAT');
  });
});

describe('Investigate', () => {
  it('creates a job for the chosen window and opens it', async () => {
    configure();
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture } = render(Investigate);
    fixture.detectChanges();
    ctl.expectOne('/api/environments').flush([{ code: 'UAT', displayName: 'UAT', enabled: true, maxWindowHours: 168, lastCollectedUntil: null }]);

    (fixture.componentInstance as unknown as { submit(): void }).submit();

    const req = ctl.expectOne('/api/jobs');
    expect(req.request.method).toBe('POST');
    expect(req.request.body.environment).toBe('UAT');
    const hours = (Date.parse(req.request.body.windowEnd) - Date.parse(req.request.body.windowStart)) / 3_600_000;
    expect(hours).toBeCloseTo(24, 0);
    req.flush(job({ id: 'new-job' }));
    await fixture.whenStable();
    expect(TestBed.inject(Router).url).toBe('/jobs/new-job');
  });

  it('refuses a window longer than the environment allows, without calling the server', async () => {
    configure();
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(Investigate);
    fixture.detectChanges();
    ctl.expectOne('/api/environments').flush([{ code: 'UAT', displayName: 'UAT', enabled: true, maxWindowHours: 48, lastCollectedUntil: null }]);
    const cmp = fixture.componentInstance as unknown as { preset(h: number): void; submit(): void };

    cmp.preset(168);
    cmp.submit();
    fixture.detectChanges();

    ctl.expectNone('/api/jobs');
    expect(el().textContent).toContain('cannot be longer than 48 hours');
  });
});

describe('JobDetail', () => {
  const routeFor = (id: string) => ({ provide: ActivatedRoute, useValue: { snapshot: { paramMap: convertToParamMap({ id }) } } });

  afterEach(() => vi.useRealTimers());

  function detail(status: JobView['status']): JobDetailModel {
    return { job: job({ status }), events: [{ id: 1, stage: 'CREATED', message: 'Investigation requested', at: iso(-1) }] };
  }

  it('keeps refreshing every few seconds while the job is active, then stops', async () => {
    vi.useFakeTimers();
    configure([routeFor('job-1')]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(JobDetail);

    ctl.expectOne('/api/jobs/job-1').flush(detail('COLLECTING'));
    fixture.detectChanges();
    expect(el().textContent).toContain('updating every 5 s');

    vi.advanceTimersByTime(JOB_POLL_MS);
    ctl.expectOne('/api/jobs/job-1').flush(detail('COMPLETED'));
    fixture.detectChanges();
    expect(el().textContent).not.toContain('updating every 5 s');

    vi.advanceTimersByTime(JOB_POLL_MS * 3);
    ctl.expectNone('/api/jobs/job-1');
  });

  it('tells the user how to start the analysis when the evidence is ready', async () => {
    configure([routeFor('job-1')]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(JobDetail);

    ctl.expectOne('/api/jobs/job-1').flush({
      job: job({ status: 'READY_FOR_REVIEW', groupsFound: 4, linesRead: 1300, deployedShas: { backend: 'abcdef1234567890' },
        deployedShaSource: 'BRANCH_HEAD', redactionCounts: { EMAIL: 3 } }),
      events: [],
    });
    fixture.detectChanges();

    const text = el().textContent ?? '';
    expect(text).toContain('eo-runner analyze job-1');
    expect(text).toContain('abcdef1234');
    expect(text).toContain('may be newer than what runs');
    expect(text).toContain('email × 3');
    expect(text).toContain('View 4 incident groups');
  });

  it('shows the failure reason', async () => {
    configure([routeFor('job-1')]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(JobDetail);

    ctl.expectOne('/api/jobs/job-1').flush({
      job: job({ status: 'FAILED', errorCode: 'GRAFANA_UNAVAILABLE', errorMessage: 'Cannot reach Grafana (is the VPN up?)' }),
      events: [],
    });
    fixture.detectChanges();

    expect(el().textContent).toContain('GRAFANA_UNAVAILABLE: Cannot reach Grafana (is the VPN up?)');
  });
});

describe('IncidentList', () => {
  const routeWith = (query: Record<string, string>) => ({
    provide: ActivatedRoute, useValue: { queryParamMap: of(convertToParamMap(query)) },
  });

  it('lists incidents with open status by default and shows counts', async () => {
    configure([routeWith({})]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(IncidentList);

    const req = ctl.expectOne((r) => r.url === '/api/incidents');
    expect(req.request.params.get('status')).toBe('OPEN');
    req.flush({ items: [incident(), incident({ id: 'inc-2', title: 'Product has no price', severity: 'LOW' })], total: 2, page: 0, size: 25 });
    fixture.detectChanges();

    expect(el().querySelectorAll('tbody tr').length).toBe(2);
    expect(el().textContent).toContain('NullPointerException: order is null');
    expect(el().textContent).toContain('7×');
  });

  it('filters by investigation and shows that job’s own count', async () => {
    configure([routeWith({ jobId: 'job-9', status: '' })]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(IncidentList);

    const req = ctl.expectOne((r) => r.url === '/api/incidents');
    expect(req.request.params.get('jobId')).toBe('job-9');
    expect(req.request.params.has('status')).toBe(false);
    req.flush({ items: [incident({ jobOccurrenceCount: 3, occurrenceCount: 10 })], total: 1, page: 0, size: 25 });
    fixture.detectChanges();

    expect(el().textContent).toContain('3×');
    expect(el().textContent).toContain('10 total');
    expect(el().textContent).toContain('Showing groups from one investigation');
  });

  it('says so when nothing matches', async () => {
    configure([routeWith({})]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(IncidentList);

    ctl.expectOne((r) => r.url === '/api/incidents').flush({ items: [], total: 0, page: 0, size: 25 });
    fixture.detectChanges();

    expect(el().textContent).toContain('No incidents match these filters');
  });
});

describe('IncidentDetail', () => {
  const routeFor = (id: string) => ({ provide: ActivatedRoute, useValue: { snapshot: { paramMap: convertToParamMap({ id }) } } });

  const detail: IncidentDetailModel = {
    incident: incident({ category: 'BACKEND' }),
    occurrences: [{
      id: 'o1', jobId: 'job-1', occurredAt: iso(-2), traceId: 't1', excerpt: 'ERROR boom\njava.lang.NullPointerException',
      stack: [], callPath: ['OrderController.placeOrder', 'OrderService.placeOrder [failed]'], evidenceId: 'L1',
    }],
    history: [{ id: 1, fromStatus: null, toStatus: 'OPEN', reason: 'First seen in job job-1', actor: 'system', at: iso(-3) }],
    findings: [{
      id: 'f1', jobId: 'job-1', summary: 'Order is null on checkout', suggestedSeverity: 'CRITICAL', category: 'BACKEND',
      confidence: 'MEDIUM',
      rootCause: { description: 'No null check', confidence: 'MEDIUM', evidence: [{ id: 'L1' }, { id: 'S1', line: 88 }] },
      payload: { testCases: ['checkout with unknown order'] }, createdAt: iso(-1),
      fixes: [{ description: 'Guard against null', priority: 'HIGH', rationale: 'Avoids the NPE' }],
    }],
    jobs: [{ jobId: 'job-1', occurrenceCount: 7, firstSeen: iso(-3), lastSeen: iso(-2) }],
  };

  it('shows the analysis as a hypothesis with evidence, fixes and tests', async () => {
    configure([routeFor('inc-1')]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(IncidentDetail);

    ctl.expectOne('/api/incidents/inc-1').flush(detail);
    fixture.detectChanges();

    const text = el().textContent ?? '';
    expect(text).toContain('confidence: medium');
    expect(text).toContain('needs human review');
    expect(text).toContain('Claude suggests severity critical');
    expect(text).toContain('No null check');
    expect(text).toContain('Guard against null');
    expect(text).toContain('checkout with unknown order');
    expect(text).toContain('S1 line 88');
    expect(el().querySelector('a[href="#L1"]')).not.toBeNull();
    expect(el().querySelector('section[id="L1"]')).not.toBeNull();
    expect(text).toContain('OrderController.placeOrder → OrderService.placeOrder [failed]');
  });

  it('explains when there is no analysis yet', async () => {
    configure([routeFor('inc-1')]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(IncidentDetail);

    ctl.expectOne('/api/incidents/inc-1').flush({ ...detail, findings: [] });
    fixture.detectChanges();

    expect(el().textContent).toContain('No analysis yet');
  });

  it('requires a reason to ignore, and sends the status change otherwise', async () => {
    configure([routeFor('inc-1')]);
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(IncidentDetail);
    ctl.expectOne('/api/incidents/inc-1').flush(detail);
    fixture.detectChanges();
    const cmp = fixture.componentInstance as unknown as {
      statusForm: { patchValue(v: object): void };
      changeStatus(): void;
    };

    cmp.statusForm.patchValue({ status: 'IGNORED', reason: '  ' });
    cmp.changeStatus();
    fixture.detectChanges();
    ctl.expectNone((r) => r.method === 'PATCH');
    expect(el().textContent).toContain('Give a reason to ignore an incident');

    cmp.statusForm.patchValue({ status: 'IGNORED', reason: 'Known and accepted' });
    cmp.changeStatus();
    const patch = ctl.expectOne((r) => r.method === 'PATCH');
    expect(patch.request.url).toBe('/api/incidents/inc-1/status');
    expect(patch.request.body).toEqual({ status: 'IGNORED', reason: 'Known and accepted' });
  });

  it('hides status controls from viewers', async () => {
    configure([routeFor('inc-1')]);
    await signIn('VIEWER');
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(IncidentDetail);

    ctl.expectOne('/api/incidents/inc-1').flush(detail);
    fixture.detectChanges();

    expect(el().textContent).not.toContain('Set status');
  });
});

describe('Runners', () => {
  it('shows a new key once and lists runners with revoke', async () => {
    configure();
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(Runners);
    const runner = { id: 'r1', name: 'laptop', keyPrefix: 'eor_abcd1234', revokedAt: null, lastSeenAt: null, version: null, hostname: null, createdAt: iso(-1) };
    ctl.expectOne('/api/runners').flush([]);
    const cmp = fixture.componentInstance as unknown as { form: { setValue(v: object): void }; create(): void };

    cmp.form.setValue({ name: 'laptop' });
    cmp.create();
    const post = ctl.expectOne((r) => r.method === 'POST');
    expect(post.request.body).toEqual({ name: 'laptop' });
    post.flush({ runner, apiKey: 'eor_SECRETKEYVALUE' });
    ctl.expectOne((r) => r.method === 'GET' && r.url === '/api/runners').flush([runner]);
    fixture.detectChanges();

    expect(el().textContent).toContain('eor_SECRETKEYVALUE');
    expect(el().textContent).toContain('shown only once');
    expect(el().textContent).toContain('eor_abcd1234');
    expect(el().textContent).toContain('Revoke');
  });

  it('rejects names with spaces before calling the server', async () => {
    configure();
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture } = render(Runners);
    ctl.expectOne('/api/runners').flush([]);
    const cmp = fixture.componentInstance as unknown as { form: { setValue(v: object): void }; create(): void };

    cmp.form.setValue({ name: 'has space' });
    cmp.create();

    ctl.expectNone((r) => r.method === 'POST');
  });
});

describe('Users', () => {
  const guest = {
    id: 'g1', email: 'guest@example.test', role: 'VIEWER', enabled: true, mustChangePassword: false,
    lastLoginAt: null, createdAt: iso(-1),
  };

  it('adds a read-only guest, shows the password once and lists it as a viewer', async () => {
    configure();
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(Users);
    ctl.expectOne('/api/users').flush([]);
    const cmp = fixture.componentInstance as unknown as { form: { setValue(v: object): void }; create(): void };

    cmp.form.setValue({ email: 'guest@example.test', role: 'VIEWER', mustChangePassword: false });
    cmp.create();
    const post = ctl.expectOne((r) => r.method === 'POST');
    expect(post.request.body).toEqual({ email: 'guest@example.test', role: 'VIEWER', mustChangePassword: false });
    post.flush({ user: guest, password: 'GuestPassValue23' });
    ctl.expectOne((r) => r.method === 'GET' && r.url === '/api/users').flush([guest]);
    fixture.detectChanges();

    expect(el().textContent).toContain('GuestPassValue23');
    expect(el().textContent).toContain('shown only once');
    expect(el().textContent).toContain('viewer (read only)');
    expect(el().textContent).toContain('Reset password');
    expect(el().textContent).toContain('Disable');
  });

  it('hides everything about passwords when people use single sign-on', async () => {
    configure();
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture, el } = render(Users);
    ctl.expectOne('/api/users').flush([guest]);
    ctl.expectOne('/api/auth/options').flush({ ssoName: 'Keycloak' });
    fixture.detectChanges();

    expect(el().textContent).toContain('People sign in with Keycloak');
    expect(el().textContent).not.toContain('Reset password');
    expect(el().querySelector('mat-checkbox')).toBeNull();
    expect(el().textContent).toContain('Disable');
  });

  it('rejects an invalid email before calling the server', async () => {
    configure();
    await signIn();
    const ctl = TestBed.inject(HttpTestingController);
    const { fixture } = render(Users);
    ctl.expectOne('/api/users').flush([]);
    const cmp = fixture.componentInstance as unknown as { form: { setValue(v: object): void }; create(): void };

    cmp.form.setValue({ email: 'not-an-email', role: 'VIEWER', mustChangePassword: true });
    cmp.create();

    ctl.expectNone((r) => r.method === 'POST');
  });
});
