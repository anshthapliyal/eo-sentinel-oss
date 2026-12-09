import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { ApiService } from '../core/api.service';
import { CreatedRunner, RunnerView } from '../core/models';
import { problemMessage } from '../core/problem';

@Component({
  selector: 'app-runners',
  imports: [DatePipe, ReactiveFormsModule, MatButtonModule, MatFormFieldModule, MatInputModule],
  template: `
    <h1 class="text-2xl font-semibold mb-1">Runners</h1>
    <p class="muted mb-4">
      A runner is the program on the laptop with VPN access that collects logs. Each one signs in with its own
      key, which you can revoke at any time.
    </p>

    @if (created(); as c) {
      <section class="panel panel-accent p-4 mb-4" role="status">
        <p class="font-semibold mt-0">Key for “{{ c.runner.name }}” — copy it now, it is shown only once.</p>
        <pre class="code">{{ c.apiKey }}</pre>
        <p class="muted text-sm">
          Put it in <code>runner-secrets.properties</code> as <code>runner.backend.api-key=…</code> on the runner machine.
        </p>
        <button mat-stroked-button type="button" (click)="copy(c.apiKey)">{{ copied() ? 'Copied' : 'Copy key' }}</button>
        <button mat-button type="button" (click)="created.set(null)">I have saved it</button>
      </section>
    }

    <form [formGroup]="form" (ngSubmit)="create()" class="flex flex-wrap gap-3 items-start">
      <mat-form-field class="w-72">
        <mat-label>New runner name</mat-label>
        <input matInput formControlName="name" placeholder="e.g. dev-laptop" />
        @if (form.controls.name.touched && form.controls.name.invalid) {
          <mat-error>Letters, digits, dot, dash and underscore only</mat-error>
        }
      </mat-form-field>
      <button mat-flat-button type="submit" class="mt-2" [disabled]="busy()">Create runner</button>
    </form>
    @if (error()) {
      <p role="alert" style="color: var(--mat-sys-error)">{{ error() }}</p>
    }

    @if (runners().length === 0 && !loading()) {
      <p class="muted">No runners yet.</p>
    } @else {
      <table class="data mt-4">
        <thead>
          <tr><th>Name</th><th>Key</th><th>Last seen</th><th>Version</th><th>Host</th><th>Status</th><th></th></tr>
        </thead>
        <tbody>
          @for (r of runners(); track r.id) {
            <tr>
              <td>{{ r.name }}</td>
              <td><code>{{ r.keyPrefix }}…</code></td>
              <td>{{ r.lastSeenAt ? (r.lastSeenAt | date: 'short') : 'never' }}</td>
              <td>{{ r.version ?? '–' }}</td>
              <td>{{ r.hostname ?? '–' }}</td>
              <td>
                @if (r.revokedAt) { <span class="chip chip-bad">revoked</span> }
                @else { <span class="chip chip-good">active</span> }
              </td>
              <td>
                @if (!r.revokedAt) {
                  <button mat-button type="button" (click)="revoke(r)">Revoke</button>
                }
              </td>
            </tr>
          }
        </tbody>
      </table>
    }
  `,
})
export class Runners {
  private readonly api = inject(ApiService);
  private readonly fb = inject(FormBuilder);

  protected readonly runners = signal<RunnerView[]>([]);
  protected readonly created = signal<CreatedRunner | null>(null);
  protected readonly copied = signal(false);
  protected readonly loading = signal(true);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = this.fb.nonNullable.group({
    name: ['', [Validators.required, Validators.pattern(/^[A-Za-z0-9._-]+$/)]],
  });

  constructor() {
    this.load();
  }

  protected create(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.api.createRunner(this.form.getRawValue().name).subscribe({
      next: (c) => {
        this.created.set(c);
        this.copied.set(false);
        this.form.reset();
        this.busy.set(false);
        this.load();
      },
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(problemMessage(e));
      },
    });
  }

  protected revoke(r: RunnerView): void {
    if (!confirm(`Revoke runner "${r.name}"? Its key stops working immediately.`)) {
      return;
    }
    this.api.revokeRunner(r.id).subscribe({
      next: () => this.load(),
      error: (e: unknown) => this.error.set(problemMessage(e)),
    });
  }

  protected copy(key: string): void {
    void navigator.clipboard?.writeText(key).then(() => this.copied.set(true));
  }

  private load(): void {
    this.api.runners().subscribe({
      next: (r) => {
        this.runners.set(r);
        this.loading.set(false);
      },
      error: (e: unknown) => {
        this.error.set(problemMessage(e));
        this.loading.set(false);
      },
    });
  }
}
