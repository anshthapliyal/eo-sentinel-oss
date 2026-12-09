import { Component, OnInit, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { ApiService } from '../core/api.service';
import { EnvironmentView } from '../core/models';
import { problemMessage } from '../core/problem';

/** datetime-local wants "YYYY-MM-DDTHH:mm" in local time. */
export function toLocalInput(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

@Component({
  selector: 'app-investigate',
  imports: [ReactiveFormsModule, MatFormFieldModule, MatInputModule, MatButtonModule],
  template: `
    <h1 class="text-2xl font-semibold mb-1">Investigate {{ environment() }}</h1>
    <p class="muted mb-4">
      Choose the period of logs to read. A runner picks the job up, collects and sanitises the logs, and the
      incidents appear here.
    </p>

    <div class="flex flex-wrap gap-2 mb-4" role="group" aria-label="Quick windows">
      @for (p of presets; track p.hours) {
        <button mat-stroked-button type="button" (click)="preset(p.hours)">{{ p.label }}</button>
      }
    </div>

    <form [formGroup]="form" (ngSubmit)="submit()" class="flex flex-col gap-2 max-w-md">
      <mat-form-field>
        <mat-label>From</mat-label>
        <input matInput type="datetime-local" formControlName="from" />
      </mat-form-field>
      <mat-form-field>
        <mat-label>To</mat-label>
        <input matInput type="datetime-local" formControlName="to" />
      </mat-form-field>
      @if (maxHours()) {
        <p class="muted text-sm">At most {{ maxHours() }} hours in one investigation. Times are your local time.</p>
      }
      @if (error()) {
        <p role="alert" style="color: var(--mat-sys-error)">{{ error() }}</p>
      }
      <div>
        <button mat-flat-button type="submit" [disabled]="busy()">
          {{ busy() ? 'Starting…' : 'Start investigation' }}
        </button>
      </div>
    </form>
  `,
})
export class Investigate implements OnInit {
  private readonly api = inject(ApiService);
  private readonly fb = inject(FormBuilder);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly presets = [
    { label: 'Last 24 hours', hours: 24 },
    { label: 'Last 48 hours', hours: 48 },
    { label: 'Last 7 days', hours: 168 },
  ];
  protected readonly environment = signal('UAT');
  protected readonly maxHours = signal<number | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = this.fb.nonNullable.group({
    from: ['', Validators.required],
    to: ['', Validators.required],
  });

  ngOnInit(): void {
    const requested = this.route.snapshot.queryParamMap.get('environment');
    if (requested) {
      this.environment.set(requested);
    }
    this.preset(24);
    this.api.environments().subscribe({
      next: (envs: EnvironmentView[]) => {
        const env = envs.find((e) => e.code === this.environment());
        this.maxHours.set(env?.maxWindowHours ?? null);
      },
      error: () => undefined,
    });
  }

  protected preset(hours: number): void {
    const end = new Date();
    end.setSeconds(0, 0);
    const start = new Date(end.getTime() - hours * 3_600_000);
    this.form.setValue({ from: toLocalInput(start), to: toLocalInput(end) });
  }

  protected submit(): void {
    const { from, to } = this.form.getRawValue();
    const start = new Date(from);
    const end = new Date(to);
    if (!from || !to || isNaN(start.getTime()) || isNaN(end.getTime())) {
      this.error.set('Enter both a start and an end time.');
      return;
    }
    if (end <= start) {
      this.error.set('The end must be after the start.');
      return;
    }
    const max = this.maxHours();
    if (max && (end.getTime() - start.getTime()) / 3_600_000 > max) {
      this.error.set(`The period cannot be longer than ${max} hours.`);
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.api.createJob(this.environment(), start, end).subscribe({
      next: (job) => void this.router.navigate(['/jobs', job.id]),
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(problemMessage(e));
      },
    });
  }
}
