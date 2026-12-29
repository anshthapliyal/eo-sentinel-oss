import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { ApiService } from '../core/api.service';
import { AuthService } from '../core/auth.service';
import { Role, UserSummary, UserWithPassword } from '../core/models';
import { problemMessage } from '../core/problem';

/**
 * Administrators add people and manage their access. A viewer can read everything and change nothing, which
 * suits a guest. The server generates each password and returns it once.
 */
@Component({
  selector: 'app-users',
  imports: [
    DatePipe, ReactiveFormsModule, MatButtonModule, MatCheckboxModule, MatFormFieldModule, MatInputModule,
    MatSelectModule,
  ],
  template: `
    <h1 class="text-2xl font-semibold mb-1">Users</h1>
    <p class="muted mb-4">
      Viewers can read the dashboard, incidents and investigations but cannot change anything, which suits a
      guest. Administrators can also start investigations, change incident status and manage runners and users.
    </p>

    @if (ssoName(); as sso) {
      <p class="muted mb-4">
        People sign in with {{ sso }} and become viewers the first time, so add someone here only to make them an
        administrator before they first sign in. Disable an account to keep that person out.
      </p>
    }

    @if (issued(); as c) {
      <section class="panel panel-accent p-4 mb-4" role="status">
        <p class="font-semibold mt-0">
          {{ c.kind === 'created' ? 'Password for' : 'New password for' }} {{ c.result.user.email }} — copy it now, it
          is shown only once.
        </p>
        <pre class="code">{{ c.result.password }}</pre>
        <p class="muted text-sm">
          Share it with them privately.
          @if (c.result.user.mustChangePassword) {
            They will choose their own password the first time they sign in.
          } @else {
            They keep this password until you reset it.
          }
        </p>
        <button mat-stroked-button type="button" (click)="copy(c.result.password)">
          {{ copied() ? 'Copied' : 'Copy password' }}
        </button>
        <button mat-button type="button" (click)="issued.set(null)">I have saved it</button>
      </section>
    }

    <form [formGroup]="form" (ngSubmit)="create()" class="panel p-4 mb-4">
      <h2 class="text-lg font-semibold mt-0 mb-3">Add a user</h2>
      <div class="flex flex-wrap gap-3 items-start">
        <mat-form-field class="w-72">
          <mat-label>Email (used to sign in)</mat-label>
          <input matInput type="email" formControlName="email" placeholder="e.g. guest@example.com" />
          @if (form.controls.email.touched && form.controls.email.invalid) {
            <mat-error>Enter an email address</mat-error>
          }
        </mat-form-field>
        <mat-form-field class="w-48">
          <mat-label>Role</mat-label>
          <mat-select formControlName="role">
            <mat-option value="VIEWER">Viewer (read only)</mat-option>
            <mat-option value="ADMIN">Administrator</mat-option>
          </mat-select>
        </mat-form-field>
        <button mat-flat-button type="submit" class="mt-2" [disabled]="busy()">Add user</button>
      </div>
      @if (!ssoName()) {
        <mat-checkbox formControlName="mustChangePassword">
          Ask them to choose their own password at first sign-in
        </mat-checkbox>
        <p class="muted text-sm mt-1 mb-0">
          For a guest login that several people share, untick this, or the first person to sign in would replace
          the password for everyone.
        </p>
      }
    </form>
    @if (error()) {
      <p role="alert" style="color: var(--mat-sys-error)">{{ error() }}</p>
    }

    @if (users().length === 0 && !loading()) {
      <p class="muted">No users.</p>
    } @else {
      <table class="data">
        <thead>
          <tr><th>Email</th><th>Role</th><th>Status</th><th>Last sign-in</th><th></th></tr>
        </thead>
        <tbody>
          @for (u of users(); track u.id) {
            <tr>
              <td>
                {{ u.email }}
                @if (u.id === auth.user()?.id) { <span class="muted text-sm">(you)</span> }
              </td>
              <td>
                <span class="chip" [class]="u.role === 'ADMIN' ? 'chip chip-info' : 'chip chip-neutral'">
                  {{ u.role === 'ADMIN' ? 'administrator' : 'viewer (read only)' }}
                </span>
              </td>
              <td>
                @if (!u.enabled) { <span class="chip chip-bad">disabled</span> }
                @else if (u.mustChangePassword && !ssoName()) { <span class="chip chip-warn">password not set yet</span> }
                @else { <span class="chip chip-good">active</span> }
              </td>
              <td>{{ u.lastLoginAt ? (u.lastLoginAt | date: 'short') : 'never' }}</td>
              <td class="whitespace-nowrap">
                @if (u.id !== auth.user()?.id) {
                  @if (!ssoName()) {
                    <button mat-button type="button" (click)="resetPassword(u)">Reset password</button>
                  }
                  <button mat-button type="button" (click)="toggle(u)">{{ u.enabled ? 'Disable' : 'Enable' }}</button>
                }
              </td>
            </tr>
          }
        </tbody>
      </table>
    }
  `,
})
export class Users {
  protected readonly auth = inject(AuthService);
  private readonly api = inject(ApiService);
  private readonly fb = inject(FormBuilder);

  protected readonly users = signal<UserSummary[]>([]);
  /** The single sign-on provider, or null when people sign in with a password. */
  protected readonly ssoName = signal<string | null>(null);
  protected readonly issued = signal<{ kind: 'created' | 'reset'; result: UserWithPassword } | null>(null);
  protected readonly copied = signal(false);
  protected readonly loading = signal(true);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = this.fb.nonNullable.group({
    email: ['', [Validators.required, Validators.email]],
    role: ['VIEWER' as Role, Validators.required],
    mustChangePassword: [true],
  });

  constructor() {
    this.load();
    this.auth.signInOptions().subscribe({ next: (o) => this.ssoName.set(o.ssoName), error: () => undefined });
  }

  protected create(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const { email, role, mustChangePassword } = this.form.getRawValue();
    this.busy.set(true);
    this.error.set(null);
    this.api.createUser(email.trim(), role, mustChangePassword).subscribe({
      next: (result) => {
        if (!this.ssoName()) {
          this.show('created', result);
        }
        this.form.reset({ email: '', role: 'VIEWER', mustChangePassword: true });
        this.busy.set(false);
        this.load();
      },
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(problemMessage(e));
      },
    });
  }

  protected resetPassword(u: UserSummary): void {
    if (!confirm(`Give ${u.email} a new password? Their current password stops working and they are signed out.`)) {
      return;
    }
    // Keep the current setting: a shared guest stays without a forced change, others choose their own again.
    this.api.resetUserPassword(u.id, u.mustChangePassword || u.role === 'ADMIN').subscribe({
      next: (result) => {
        this.show('reset', result);
        this.load();
      },
      error: (e: unknown) => this.error.set(problemMessage(e)),
    });
  }

  protected toggle(u: UserSummary): void {
    if (u.enabled && !confirm(`Disable ${u.email}? They are signed out and cannot sign in until enabled again.`)) {
      return;
    }
    this.api.setUserEnabled(u.id, !u.enabled).subscribe({
      next: () => this.load(),
      error: (e: unknown) => this.error.set(problemMessage(e)),
    });
  }

  protected copy(text: string): void {
    void navigator.clipboard?.writeText(text).then(() => this.copied.set(true));
  }

  private show(kind: 'created' | 'reset', result: UserWithPassword): void {
    this.issued.set({ kind, result });
    this.copied.set(false);
  }

  private load(): void {
    this.api.users().subscribe({
      next: (u) => {
        this.users.set(u);
        this.loading.set(false);
      },
      error: (e: unknown) => {
        this.error.set(problemMessage(e));
        this.loading.set(false);
      },
    });
  }
}
