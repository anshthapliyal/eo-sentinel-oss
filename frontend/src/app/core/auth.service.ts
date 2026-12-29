import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, map, tap } from 'rxjs';
import { LoginResponse, SignInOptions, UserView } from './models';

const STORAGE_KEY = 'eo-sentinel.session';
const RETURN_KEY = 'eo-sentinel.return-url';

/** Only same-site paths are followed, so a crafted link cannot redirect elsewhere. */
export function safeReturnUrl(url: string | null): string {
  return url && url.startsWith('/') && !url.startsWith('//') ? url : '/dashboard';
}

interface Session {
  token: string;
  expiresAt: string;
  user: UserView;
}

/**
 * Holds the signed-in session. The JWT lives in sessionStorage so it ends with the tab; storage can be
 * unavailable (private windows), in which case the session simply lasts until a reload.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);

  private readonly session = signal<Session | null>(this.load());

  readonly user = computed(() => this.session()?.user ?? null);
  readonly token = computed(() => this.session()?.token ?? null);
  readonly isAuthenticated = computed(() => {
    const s = this.session();
    return !!s && new Date(s.expiresAt).getTime() > Date.now();
  });
  readonly isAdmin = computed(() => this.user()?.role === 'ADMIN');
  readonly mustChangePassword = computed(() => this.user()?.mustChangePassword === true);

  login(email: string, password: string): Observable<LoginResponse> {
    return this.http
      .post<LoginResponse>('/api/auth/login', { email, password })
      .pipe(tap((r) => this.store(r)));
  }

  signInOptions(): Observable<SignInOptions> {
    return this.http.get<SignInOptions>('/api/auth/options');
  }

  /** Keeps the page someone asked for while the browser is away at the single sign-on provider. */
  rememberReturnUrl(url: string | null): void {
    try {
      sessionStorage.setItem(RETURN_KEY, safeReturnUrl(url));
    } catch {
      // storage unavailable: they land on the dashboard
    }
  }

  /** Completes a single sign-on and emits the page to open next. */
  finishSso(code: string, state: string): Observable<string> {
    return this.http.post<LoginResponse>('/api/auth/sso/callback', { code, state }).pipe(
      tap((r) => this.store(r)),
      map(() => this.takeReturnUrl()),
    );
  }

  private takeReturnUrl(): string {
    try {
      const url = sessionStorage.getItem(RETURN_KEY);
      sessionStorage.removeItem(RETURN_KEY);
      return safeReturnUrl(url);
    } catch {
      return safeReturnUrl(null);
    }
  }

  changePassword(currentPassword: string, newPassword: string): Observable<LoginResponse> {
    return this.http
      .post<LoginResponse>('/api/auth/change-password', { currentPassword, newPassword })
      .pipe(tap((r) => this.store(r)));
  }

  /** Asks for a reset link. The answer is always the same, whether or not the address has an account. */
  forgotPassword(email: string): Observable<{ message: string }> {
    return this.http.post<{ message: string }>('/api/auth/forgot-password', { email });
  }

  /** Sets a new password using the single-use token from the emailed link. */
  resetPassword(token: string, newPassword: string): Observable<void> {
    return this.http.post<void>('/api/auth/reset-password', { token, newPassword });
  }

  /** Revokes the token on the server (best effort) and clears the local session. */
  logout(): void {
    const hadToken = this.token() !== null;
    if (hadToken) {
      this.http.post('/api/auth/logout', {}).subscribe({ error: () => undefined });
    }
    this.clear();
    void this.router.navigate(['/login']);
  }

  /** Drops the local session without calling the server (used when the server already said 401). */
  clear(): void {
    this.session.set(null);
    try {
      sessionStorage.removeItem(STORAGE_KEY);
    } catch {
      // storage unavailable: nothing to remove
    }
  }

  private store(r: LoginResponse): void {
    const s: Session = { token: r.token, expiresAt: r.expiresAt, user: r.user };
    this.session.set(s);
    try {
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify(s));
    } catch {
      // storage unavailable: keep the session in memory only
    }
  }

  private load(): Session | null {
    try {
      const raw = sessionStorage.getItem(STORAGE_KEY);
      if (!raw) {
        return null;
      }
      const s = JSON.parse(raw) as Session;
      return new Date(s.expiresAt).getTime() > Date.now() ? s : null;
    } catch {
      return null;
    }
  }
}
