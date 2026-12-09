import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { AuthService } from '../core/auth.service';
import { problemMessage } from '../core/problem';
import { ThemeToggle } from '../shared/theme-toggle';

@Component({
  selector: 'app-change-password',
  imports: [ReactiveFormsModule, MatCardModule, MatFormFieldModule, MatInputModule, MatButtonModule, ThemeToggle],
  template: `
    <div class="auth-page">
      <app-theme-toggle class="auth-theme" [compact]="true" />
      <mat-card class="auth-card">
        <mat-card-header>
          <mat-card-title>Choose a new password</mat-card-title>
          @if (auth.mustChangePassword()) {
            <mat-card-subtitle>You must change your password before continuing.</mat-card-subtitle>
          }
        </mat-card-header>
        <mat-card-content class="pt-4">
          <form [formGroup]="form" (ngSubmit)="submit()" class="flex flex-col gap-2">
            <mat-form-field>
              <mat-label>Current password</mat-label>
              <input matInput type="password" formControlName="current" autocomplete="current-password" />
            </mat-form-field>
            <mat-form-field>
              <mat-label>New password (at least 12 characters)</mat-label>
              <input matInput type="password" formControlName="next" autocomplete="new-password" />
              @if (form.controls.next.touched && form.controls.next.invalid) {
                <mat-error>Use at least 12 characters</mat-error>
              }
            </mat-form-field>
            @if (error()) {
              <p class="text-sm" style="color: var(--mat-sys-error)" role="alert">{{ error() }}</p>
            }
            <button mat-flat-button class="btn-gradient" type="submit" [disabled]="busy()">Change password</button>
          </form>
        </mat-card-content>
      </mat-card>
    </div>
  `,
})
export class ChangePassword {
  protected readonly auth = inject(AuthService);
  private readonly fb = inject(FormBuilder);
  private readonly router = inject(Router);

  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = this.fb.nonNullable.group({
    current: ['', Validators.required],
    next: ['', [Validators.required, Validators.minLength(12)]],
  });

  protected submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    const { current, next } = this.form.getRawValue();
    this.auth.changePassword(current, next).subscribe({
      next: () => void this.router.navigateByUrl('/dashboard'),
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(problemMessage(e));
      },
    });
  }
}
