import { Component, inject, signal } from '@angular/core';
import { AbstractControl, FormBuilder, ReactiveFormsModule, ValidationErrors, Validators } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { AuthService } from '../core/auth.service';
import { problemMessage } from '../core/problem';
import { ThemeToggle } from '../shared/theme-toggle';

/** The two password fields must match. */
export function passwordsMatch(group: AbstractControl): ValidationErrors | null {
  const next = group.get('next')?.value;
  const confirm = group.get('confirm')?.value;
  return next && confirm && next !== confirm ? { mismatch: true } : null;
}

@Component({
  selector: 'app-reset-password',
  imports: [ReactiveFormsModule, RouterLink, MatCardModule, MatFormFieldModule, MatInputModule, MatButtonModule, ThemeToggle],
  template: `
    <div class="auth-page">
      <app-theme-toggle class="auth-theme" [compact]="true" />
      <mat-card class="auth-card">
        <mat-card-header>
          <mat-card-title>Choose a new password</mat-card-title>
        </mat-card-header>
        <mat-card-content class="pt-4">
          @if (!token) {
            <p role="alert" style="color: var(--mat-sys-error)">
              This page needs the link from your reset email. <a routerLink="/forgot-password">Ask for a new link</a>.
            </p>
          } @else if (done()) {
            <p role="status">Your password was changed. You can sign in with it now.</p>
            <a mat-flat-button routerLink="/login">Go to sign in</a>
          } @else {
            <form [formGroup]="form" (ngSubmit)="submit()" class="flex flex-col gap-2">
              <mat-form-field>
                <mat-label>New password (at least 12 characters)</mat-label>
                <input matInput type="password" formControlName="next" autocomplete="new-password" />
                @if (form.controls.next.touched && form.controls.next.invalid) {
                  <mat-error>Use at least 12 characters</mat-error>
                }
              </mat-form-field>
              <mat-form-field>
                <mat-label>Repeat the new password</mat-label>
                <input matInput type="password" formControlName="confirm" autocomplete="new-password" />
                @if (form.touched && form.hasError('mismatch')) {
                  <mat-error>The passwords do not match</mat-error>
                }
              </mat-form-field>
              @if (error()) {
                <p class="text-sm" style="color: var(--mat-sys-error)" role="alert">
                  {{ error() }}
                  @if (linkProblem()) { <a routerLink="/forgot-password">Ask for a new link</a> }
                </p>
              }
              <button mat-flat-button class="btn-gradient" type="submit" [disabled]="busy()">
                {{ busy() ? 'Saving…' : 'Change password' }}
              </button>
            </form>
          }
        </mat-card-content>
      </mat-card>
    </div>
  `,
})
export class ResetPassword {
  private readonly fb = inject(FormBuilder);
  private readonly auth = inject(AuthService);

  protected readonly token = inject(ActivatedRoute).snapshot.queryParamMap.get('token');
  protected readonly busy = signal(false);
  protected readonly done = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly linkProblem = signal(false);
  protected readonly form = this.fb.nonNullable.group(
    {
      next: ['', [Validators.required, Validators.minLength(12)]],
      confirm: ['', Validators.required],
    },
    { validators: passwordsMatch },
  );

  protected submit(): void {
    if (this.form.invalid || !this.token) {
      this.form.markAllAsTouched();
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.linkProblem.set(false);
    this.auth.resetPassword(this.token, this.form.getRawValue().next).subscribe({
      next: () => {
        this.busy.set(false);
        this.done.set(true);
      },
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(problemMessage(e));
        this.linkProblem.set((e as { status?: number }).status === 400);
      },
    });
  }
}
