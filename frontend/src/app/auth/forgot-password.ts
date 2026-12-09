import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { AuthService } from '../core/auth.service';
import { problemMessage } from '../core/problem';
import { ThemeToggle } from '../shared/theme-toggle';

@Component({
  selector: 'app-forgot-password',
  imports: [ReactiveFormsModule, RouterLink, MatCardModule, MatFormFieldModule, MatInputModule, MatButtonModule, ThemeToggle],
  template: `
    <div class="auth-page">
      <app-theme-toggle class="auth-theme" [compact]="true" />
      <mat-card class="auth-card">
        <mat-card-header>
          <mat-card-title>Forgot your password?</mat-card-title>
          <mat-card-subtitle>We will email you a link to choose a new one.</mat-card-subtitle>
        </mat-card-header>
        <mat-card-content class="pt-4">
          @if (sent()) {
            <p role="status">
              If an account exists for <strong>{{ form.controls.email.value }}</strong>, a reset link is on its way.
              It works once and expires in 30 minutes.
            </p>
            <p class="muted text-sm">Nothing arrived? Check your spam folder, or ask an administrator.</p>
          } @else {
            <form [formGroup]="form" (ngSubmit)="submit()" class="flex flex-col gap-2">
              <mat-form-field>
                <mat-label>Email</mat-label>
                <input matInput type="email" formControlName="email" autocomplete="username" />
                @if (form.controls.email.touched && form.controls.email.invalid) {
                  <mat-error>Enter a valid email address</mat-error>
                }
              </mat-form-field>
              @if (error()) {
                <p class="text-sm" style="color: var(--mat-sys-error)" role="alert">{{ error() }}</p>
              }
              <button mat-flat-button class="btn-gradient" type="submit" [disabled]="busy()">
                {{ busy() ? 'Sending…' : 'Send reset link' }}
              </button>
            </form>
          }
          <p class="mt-4 mb-0 text-sm"><a routerLink="/login">Back to sign in</a></p>
        </mat-card-content>
      </mat-card>
    </div>
  `,
})
export class ForgotPassword {
  private readonly fb = inject(FormBuilder);
  private readonly auth = inject(AuthService);

  protected readonly busy = signal(false);
  protected readonly sent = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = this.fb.nonNullable.group({
    email: ['', [Validators.required, Validators.email]],
  });

  protected submit(): void {
    // A pasted address often carries a stray space; trim it before checking, not after.
    this.form.controls.email.setValue(this.form.controls.email.value.trim());
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.auth.forgotPassword(this.form.getRawValue().email.trim()).subscribe({
      next: () => {
        this.busy.set(false);
        this.sent.set(true);
      },
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(problemMessage(e));
      },
    });
  }
}
