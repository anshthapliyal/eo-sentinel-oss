import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { ForgotPassword } from './forgot-password';
import { Login } from './login';
import { ResetPassword } from './reset-password';

function setup(query: Record<string, string> = {}) {
  sessionStorage.clear();
  TestBed.configureTestingModule({
    providers: [
      provideRouter([{ path: '**', children: [] }]),
      provideHttpClient(),
      provideHttpClientTesting(),
      {
        provide: ActivatedRoute,
        useValue: { snapshot: { queryParamMap: convertToParamMap(query) } },
      },
    ],
  });
  return TestBed.inject(HttpTestingController);
}

function render<T>(component: Type<T>) {
  const fixture = TestBed.createComponent(component);
  fixture.detectChanges();
  return { fixture, el: () => fixture.nativeElement as HTMLElement };
}

type Cmp = { form: { setValue(v: object): void }; submit(): void };

describe('Login', () => {
  it('links to the forgot-password page', () => {
    const ctl = setup();
    const { fixture, el } = render(Login);
    ctl.expectOne('/api/auth/options').flush({ ssoName: null });
    fixture.detectChanges();

    const link = el().querySelector('a[href="/forgot-password"]');
    expect(link?.textContent).toContain('Forgot your password?');
  });
});

describe('ForgotPassword', () => {
  it('asks for a link and shows the same confirmation whatever the address', () => {
    const ctl = setup();
    const { fixture, el } = render(ForgotPassword);
    const cmp = fixture.componentInstance as unknown as Cmp;

    cmp.form.setValue({ email: ' ravi@example.test ' });
    cmp.submit();
    const req = ctl.expectOne('/api/auth/forgot-password');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ email: 'ravi@example.test' });
    req.flush({ message: 'If an account exists for that email, a reset link has been sent.' });
    fixture.detectChanges();

    expect(el().textContent).toContain('If an account exists for');
    expect(el().textContent).toContain('expires in 30 minutes');
    expect(el().querySelector('form')).toBeNull();
  });

  it('does not call the server for an invalid address', () => {
    const ctl = setup();
    const { fixture } = render(ForgotPassword);
    const cmp = fixture.componentInstance as unknown as Cmp;

    cmp.form.setValue({ email: 'not-an-email' });
    cmp.submit();

    ctl.expectNone('/api/auth/forgot-password');
  });

  it('shows an error when the server cannot be reached', () => {
    const ctl = setup();
    const { fixture, el } = render(ForgotPassword);
    const cmp = fixture.componentInstance as unknown as Cmp;

    cmp.form.setValue({ email: 'ravi@example.test' });
    cmp.submit();
    ctl.expectOne('/api/auth/forgot-password').error(new ProgressEvent('error'), { status: 0 });
    fixture.detectChanges();

    expect(el().textContent).toContain('Cannot reach the server');
  });
});

describe('ResetPassword', () => {
  it('asks for the emailed link when there is no token', () => {
    setup();
    const { el } = render(ResetPassword);

    expect(el().textContent).toContain('needs the link from your reset email');
    expect(el().querySelector('form')).toBeNull();
  });

  it('refuses mismatched or short passwords without calling the server', () => {
    const ctl = setup({ token: 'abc' });
    const { fixture } = render(ResetPassword);
    const cmp = fixture.componentInstance as unknown as { form: { setValue(v: object): void }; submit(): void };

    cmp.form.setValue({ next: 'a-long-enough-password', confirm: 'something else entirely' });
    cmp.submit();
    cmp.form.setValue({ next: 'short', confirm: 'short' });
    cmp.submit();

    ctl.expectNone('/api/auth/reset-password');
  });

  it('sends the token and new password, then offers sign-in', () => {
    const ctl = setup({ token: 'tok-123_-x' });
    const { fixture, el } = render(ResetPassword);
    const cmp = fixture.componentInstance as unknown as { form: { setValue(v: object): void }; submit(): void };

    cmp.form.setValue({ next: 'a-long-enough-password', confirm: 'a-long-enough-password' });
    cmp.submit();
    const req = ctl.expectOne('/api/auth/reset-password');
    expect(req.request.body).toEqual({ token: 'tok-123_-x', newPassword: 'a-long-enough-password' });
    req.flush(null, { status: 204, statusText: 'No Content' });
    fixture.detectChanges();

    expect(el().textContent).toContain('Your password was changed');
    expect(el().querySelector('a[href="/login"]')).not.toBeNull();
  });

  it('explains an expired or used link and offers a new one', () => {
    const ctl = setup({ token: 'old' });
    const { fixture, el } = render(ResetPassword);
    const cmp = fixture.componentInstance as unknown as { form: { setValue(v: object): void }; submit(): void };

    cmp.form.setValue({ next: 'a-long-enough-password', confirm: 'a-long-enough-password' });
    cmp.submit();
    ctl.expectOne('/api/auth/reset-password').flush(
      { detail: 'This reset link is invalid or has expired. Ask for a new one.' },
      { status: 400, statusText: 'Bad Request' },
    );
    fixture.detectChanges();

    expect(el().textContent).toContain('invalid or has expired');
    expect(el().querySelector('a[href="/forgot-password"]')).not.toBeNull();
  });
});
