import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { AuthService, safeReturnUrl } from '../core/auth.service';
import { SignInOptions } from '../core/models';
import { problemMessage } from '../core/problem';
import { ThemeToggle } from '../shared/theme-toggle';

@Component({
  selector: 'app-login',
  imports: [ReactiveFormsModule, RouterLink, MatCardModule, MatFormFieldModule, MatInputModule, MatButtonModule, ThemeToggle],
  template: `
    <div class="auth-page">
      <app-theme-toggle class="auth-theme" [compact]="true" />
      <mat-card class="auth-card">
        <mat-card-header>
          <mat-card-title><span class="brand-wordmark gradient-text">EO Sentinel</span></mat-card-title>
          <mat-card-subtitle>Sign in to continue</mat-card-subtitle>
        </mat-card-header>
        <mat-card-content class="pt-4">
          @if (expired) {
            <p class="muted text-sm" role="status">Your session ended. Please sign in again.</p>
          }
          @if (options(); as o) {
            @if (o.ssoName) {
              <a mat-flat-button class="btn-gradient w-full mt-4" href="/api/auth/sso/start" (click)="rememberPage()">
                Sign in with {{ o.ssoName }}
              </a>
              <p class="muted mt-4 mb-0 text-sm">New here? You get read-only access.</p>
            } @else {
              <form [formGroup]="form" (ngSubmit)="submit()" class="flex flex-col gap-2">
                <mat-form-field>
                  <mat-label>Email</mat-label>
                  <input matInput type="email" formControlName="email" autocomplete="username" />
                  @if (form.controls.email.touched && form.controls.email.invalid) {
                    <mat-error>Enter your email address</mat-error>
                  }
                </mat-form-field>
                <mat-form-field>
                  <mat-label>Password</mat-label>
                  <input matInput type="password" formControlName="password" autocomplete="current-password" />
                  @if (form.controls.password.touched && form.controls.password.invalid) {
                    <mat-error>Enter your password</mat-error>
                  }
                </mat-form-field>
                @if (error()) {
                  <p class="text-sm" style="color: var(--mat-sys-error)" role="alert">{{ error() }}</p>
                }
                <button mat-flat-button class="btn-gradient" type="submit" [disabled]="busy()">
                  {{ busy() ? 'Signing in…' : 'Sign in' }}
                </button>
              </form>
              <p class="mt-4 mb-0 text-sm"><a routerLink="/forgot-password">Forgot your password?</a></p>
            }
          } @else if (error()) {
            <p class="text-sm" style="color: var(--mat-sys-error)" role="alert">{{ error() }}</p>
          }
        </mat-card-content>
      </mat-card>
    </div>
  `,
})
export class Login {
  private readonly fb = inject(FormBuilder);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly expired = this.route.snapshot.queryParamMap.has('expired');
  /** Null until the server says how people sign in here. */
  protected readonly options = signal<SignInOptions | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = this.fb.nonNullable.group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', Validators.required],
  });

  constructor() {
    this.auth.signInOptions().subscribe({
      next: (o) => this.options.set(o),
      error: (e: unknown) => this.error.set(problemMessage(e)),
    });
  }

  protected rememberPage(): void {
    this.auth.rememberReturnUrl(this.route.snapshot.queryParamMap.get('returnUrl'));
  }

  protected submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    const { email, password } = this.form.getRawValue();
    this.auth.login(email, password).subscribe({
      next: (r) => {
        const returnUrl = this.route.snapshot.queryParamMap.get('returnUrl');
        const target = r.user.mustChangePassword ? '/change-password' : safeReturnUrl(returnUrl);
        void this.router.navigateByUrl(target);
      },
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(problemMessage(e));
      },
    });
  }
}
