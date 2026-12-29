import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';
import { authInterceptor } from '../core/auth.interceptor';
import { AuthService } from '../core/auth.service';
import { Login } from './login';
import { SsoCallback } from './sso-callback';

const session = {
  token: 'session-token',
  expiresAt: new Date(Date.now() + 3_600_000).toISOString(),
  user: { id: 'u', email: 'new@example.test', role: 'VIEWER', mustChangePassword: false },
};

function setup(query: Record<string, string> = {}) {
  sessionStorage.clear();
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: '**', children: [] }]),
      provideHttpClient(withInterceptors([authInterceptor])),
      provideHttpClientTesting(),
      { provide: ActivatedRoute, useValue: { snapshot: { queryParamMap: convertToParamMap(query) } } },
    ],
  });
  return TestBed.inject(HttpTestingController);
}

function render<T>(component: Type<T>) {
  const fixture = TestBed.createComponent(component);
  fixture.detectChanges();
  return { fixture, el: () => fixture.nativeElement as HTMLElement };
}

describe('Login with single sign-on', () => {
  it('offers only the provider, not a password form', () => {
    const ctl = setup();
    const { fixture, el } = render(Login);
    ctl.expectOne('/api/auth/options').flush({ ssoName: 'Keycloak' });
    fixture.detectChanges();

    const link = el().querySelector('a[href="/api/auth/sso/start"]');
    expect(link?.textContent).toContain('Sign in with Keycloak');
    expect(el().querySelector('form')).toBeNull();
    expect(el().textContent).not.toContain('Forgot your password?');
  });

  it('shows the password form when single sign-on is off', () => {
    const ctl = setup();
    const { fixture, el } = render(Login);
    ctl.expectOne('/api/auth/options').flush({ ssoName: null });
    fixture.detectChanges();

    expect(el().querySelector('form')).not.toBeNull();
    expect(el().querySelector('a[href="/api/auth/sso/start"]')).toBeNull();
  });

  it('says so when the server cannot be reached', () => {
    const ctl = setup();
    const { fixture, el } = render(Login);
    ctl.expectOne('/api/auth/options').error(new ProgressEvent('error'), { status: 0 });
    fixture.detectChanges();

    expect(el().textContent).toContain('Cannot reach the server');
  });
});

describe('SsoCallback', () => {
  it('exchanges the code, stores the session and returns to the page asked for', async () => {
    const ctl = setup({ code: 'c1', state: 's1' });
    TestBed.inject(AuthService).rememberReturnUrl('/incidents/42');
    render(SsoCallback);

    const req = ctl.expectOne('/api/auth/sso/callback');
    expect(req.request.body).toEqual({ code: 'c1', state: 's1' });
    req.flush(session);
    await TestBed.tick();
    await new Promise((r) => setTimeout(r));

    expect(TestBed.inject(AuthService).isAuthenticated()).toBe(true);
    expect(TestBed.inject(AuthService).isAdmin()).toBe(false);
    expect(TestBed.inject(Router).url).toBe('/incidents/42');
  });

  it('never follows a link to another site', () => {
    setup();
    const auth = TestBed.inject(AuthService);
    auth.rememberReturnUrl('//evil.example');
    let target = '';
    auth.finishSso('c', 's').subscribe((url) => (target = url));
    TestBed.inject(HttpTestingController).expectOne('/api/auth/sso/callback').flush(session);

    expect(target).toBe('/dashboard');
  });

  it('explains a refused account and offers another try', () => {
    const ctl = setup({ code: 'c1', state: 's1' });
    const { fixture, el } = render(SsoCallback);
    ctl.expectOne('/api/auth/sso/callback').flush(
      { detail: 'Only verified @example.test accounts can sign in.' }, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();

    expect(el().textContent).toContain('Only verified @example.test accounts');
    expect(el().querySelector('a[href="/login"]')).not.toBeNull();
  });

  it('does not call the server when the provider sent no code', () => {
    const ctl = setup({ error: 'access_denied' });
    const { el } = render(SsoCallback);

    ctl.expectNone('/api/auth/sso/callback');
    expect(el().textContent).toContain('cancelled');
  });
});
