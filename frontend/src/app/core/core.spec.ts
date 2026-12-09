import { HttpErrorResponse, provideHttpClient, withInterceptors, HttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { adminGuard, authGuard } from './guards';
import { AuthService } from './auth.service';
import { authInterceptor } from './auth.interceptor';
import { LoginResponse } from './models';
import { problemMessage } from './problem';

const future = () => new Date(Date.now() + 3_600_000).toISOString();

function loginResponse(role: 'ADMIN' | 'VIEWER' = 'ADMIN', mustChange = false): LoginResponse {
  return {
    token: 'tok-123',
    expiresAt: future(),
    user: { id: 'u1', email: 'a@example.test', role, mustChangePassword: mustChange },
  };
}

function setup() {
  sessionStorage.clear();
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: 'login', children: [] }, { path: 'change-password', children: [] }, { path: '**', children: [] }]),
      provideHttpClient(withInterceptors([authInterceptor])),
      provideHttpClientTesting(),
    ],
  });
  return {
    auth: TestBed.inject(AuthService),
    http: TestBed.inject(HttpClient),
    ctl: TestBed.inject(HttpTestingController),
    router: TestBed.inject(Router),
  };
}

describe('AuthService', () => {
  it('stores the session on login and exposes the user', () => {
    const { auth, ctl } = setup();

    auth.login('a@example.test', 'pw').subscribe();
    const req = ctl.expectOne('/api/auth/login');
    expect(req.request.headers.has('Authorization')).toBe(false);
    req.flush(loginResponse('VIEWER'));

    expect(auth.isAuthenticated()).toBe(true);
    expect(auth.token()).toBe('tok-123');
    expect(auth.isAdmin()).toBe(false);
    expect(sessionStorage.getItem('eo-sentinel.session')).toContain('tok-123');
  });

  it('restores a saved session that has not expired and ignores one that has', () => {
    sessionStorage.setItem('eo-sentinel.session', JSON.stringify(loginResponse()));
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    expect(TestBed.inject(AuthService).isAuthenticated()).toBe(true);

    TestBed.resetTestingModule();
    sessionStorage.setItem(
      'eo-sentinel.session',
      JSON.stringify({ ...loginResponse(), expiresAt: new Date(Date.now() - 1000).toISOString() }),
    );
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    expect(TestBed.inject(AuthService).isAuthenticated()).toBe(false);
  });

  it('logout revokes the token on the server and clears the session', () => {
    const { auth, ctl } = setup();
    auth.login('a@example.test', 'pw').subscribe();
    ctl.expectOne('/api/auth/login').flush(loginResponse());

    auth.logout();

    const req = ctl.expectOne('/api/auth/logout');
    expect(req.request.headers.get('Authorization')).toBe('Bearer tok-123');
    req.flush({});
    expect(auth.isAuthenticated()).toBe(false);
    expect(sessionStorage.getItem('eo-sentinel.session')).toBeNull();
  });
});

describe('authInterceptor', () => {
  it('adds the bearer token to API calls but not to other URLs', () => {
    const { auth, http, ctl } = setup();
    auth.login('a@example.test', 'pw').subscribe();
    ctl.expectOne('/api/auth/login').flush(loginResponse());

    http.get('/api/jobs').subscribe();
    http.get('/somewhere/else').subscribe();

    expect(ctl.expectOne('/api/jobs').request.headers.get('Authorization')).toBe('Bearer tok-123');
    expect(ctl.expectOne('/somewhere/else').request.headers.has('Authorization')).toBe(false);
  });

  it('ends the session and goes to login when the server answers 401', async () => {
    const { auth, http, ctl, router } = setup();
    auth.login('a@example.test', 'pw').subscribe();
    ctl.expectOne('/api/auth/login').flush(loginResponse());

    http.get('/api/jobs').subscribe({ error: () => undefined });
    ctl.expectOne('/api/jobs').flush({}, { status: 401, statusText: 'Unauthorized' });
    await new Promise((resolve) => setTimeout(resolve, 0));

    expect(auth.isAuthenticated()).toBe(false);
    expect(router.url).toContain('/login');
  });

  it('does not treat a wrong password (401 from login) as an expired session', () => {
    const { auth, http, ctl } = setup();
    let failed = false;

    http.post('/api/auth/login', {}).subscribe({ error: () => (failed = true) });
    ctl.expectOne('/api/auth/login').flush({ detail: 'Invalid email or password' }, { status: 401, statusText: 'x' });

    expect(failed).toBe(true);
    expect(auth.isAuthenticated()).toBe(false);
  });
});

describe('guards', () => {
  function run(guard: typeof authGuard, url: string) {
    return TestBed.runInInjectionContext(() => guard({} as never, { url } as never));
  }

  it('sends signed-out users to login with a return url', () => {
    const { router } = setup();
    const result = run(authGuard, '/incidents');
    expect(router.serializeUrl(result as never)).toBe('/login?returnUrl=%2Fincidents');
  });

  it('lets signed-in users through', () => {
    const { auth, ctl } = setup();
    auth.login('a', 'b').subscribe();
    ctl.expectOne('/api/auth/login').flush(loginResponse());
    expect(run(authGuard, '/incidents')).toBe(true);
  });

  it('sends a user who must change their password to that page first', () => {
    const { auth, ctl, router } = setup();
    auth.login('a', 'b').subscribe();
    ctl.expectOne('/api/auth/login').flush(loginResponse('ADMIN', true));
    expect(router.serializeUrl(run(authGuard, '/incidents') as never)).toBe('/change-password');
    expect(run(authGuard, '/change-password')).toBe(true);
  });

  it('keeps viewers out of admin pages', () => {
    const { auth, ctl, router } = setup();
    auth.login('a', 'b').subscribe();
    ctl.expectOne('/api/auth/login').flush(loginResponse('VIEWER'));
    expect(router.serializeUrl(run(adminGuard, '/runners') as never)).toBe('/dashboard');
  });
});

describe('problemMessage', () => {
  it('prefers the server detail and lists validation errors', () => {
    const detail = new HttpErrorResponse({ status: 409, error: { detail: 'Job is busy' } });
    const errors = new HttpErrorResponse({
      status: 422,
      error: { detail: 'Result failed validation', errors: ['a is required', 'b is wrong'] },
    });
    expect(problemMessage(detail)).toBe('Job is busy');
    expect(problemMessage(errors)).toBe('Result failed validation: a is required; b is wrong');
  });

  it('explains network failures and permission errors in plain words', () => {
    expect(problemMessage(new HttpErrorResponse({ status: 0 }))).toContain('Cannot reach the server');
    expect(problemMessage(new HttpErrorResponse({ status: 403, error: null }))).toContain('permission');
    expect(problemMessage(new Error('boom'))).toContain('Something went wrong');
  });
});
