import { DatePipe } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { forkJoin } from 'rxjs';
import { ApiService } from '../core/api.service';
import { AuthService } from '../core/auth.service';
import { EnvironmentView, JobView } from '../core/models';
import { problemMessage } from '../core/problem';
import { StatusChip } from '../shared/status-chip';

/** Data older than this is shown as stale rather than healthy. */
export const STALE_AFTER_HOURS = 26;

interface Counts {
  open: number;
  high: number;
  critical: number;
}

@Component({
  selector: 'app-dashboard',
  imports: [RouterLink, DatePipe, MatButtonModule, MatCardModule, StatusChip],
  template: `
    <h1 class="text-2xl font-semibold mb-1">Dashboard</h1>
    <p class="muted mt-0 mb-5">Log health and recent investigations for the monitored application.</p>
    @if (error()) {
      <p role="alert" style="color: var(--mat-sys-error)">{{ error() }}</p>
    }

    <div class="grid gap-4 md:grid-cols-2">
      @for (env of envs(); track env.code) {
        <mat-card [class.card-good]="freshness(env) === 'current'" [class.card-bad]="freshness(env) === 'stale'"
          [class.card-warn]="freshness(env) === 'never'">
          <mat-card-header>
            <mat-card-title>{{ env.displayName }}</mat-card-title>
            <mat-card-subtitle>Log collection</mat-card-subtitle>
          </mat-card-header>
          <mat-card-content class="pt-3">
            @switch (freshness(env)) {
              @case ('never') {
                <p><span class="chip chip-warn">no data yet</span></p>
                <p class="muted text-sm mt-2">Nothing has been collected for this environment.</p>
              }
              @case ('stale') {
                <p><span class="chip chip-bad">data stale</span></p>
                <p class="muted text-sm mt-2">
                  Last collected up to {{ env.lastCollectedUntil | date: 'medium' }}, more than
                  {{ staleHours }} hours ago.
                </p>
              }
              @default {
                <p><span class="chip chip-good">data current</span></p>
                <p class="muted text-sm mt-2">Collected up to {{ env.lastCollectedUntil | date: 'medium' }}.</p>
              }
            }
          </mat-card-content>
          @if (auth.isAdmin()) {
            <mat-card-actions>
              <a mat-flat-button routerLink="/investigate" [queryParams]="{ environment: env.code }">
                Investigate {{ env.displayName }}
              </a>
            </mat-card-actions>
          }
        </mat-card>
      }

      <mat-card [class.card-bad]="(counts()?.critical ?? 0) + (counts()?.high ?? 0) > 0"
        [class.card-good]="counts()?.open === 0">
        <mat-card-header>
          <mat-card-title>Incidents</mat-card-title>
          <mat-card-subtitle>Open, across environments</mat-card-subtitle>
        </mat-card-header>
        <mat-card-content class="pt-3">
          @if (counts(); as c) {
            <p class="text-3xl font-semibold">{{ c.open }}</p>
            <p class="muted text-sm">
              {{ c.critical }} critical, {{ c.high }} high
            </p>
          } @else if (!loading()) {
            <p class="muted">No data</p>
          }
        </mat-card-content>
        <mat-card-actions>
          <a mat-button routerLink="/incidents">View incidents</a>
        </mat-card-actions>
      </mat-card>
    </div>

    <h2 class="text-lg font-semibold mt-8 mb-2">Recent investigations</h2>
    @if (loading() && jobs().length === 0) {
      <p class="muted">Loading…</p>
    } @else if (jobs().length === 0) {
      <p class="muted">No investigations yet.</p>
    } @else {
      <table class="data">
        <thead>
          <tr><th>Window</th><th>Environment</th><th>Status</th><th>Groups</th><th></th></tr>
        </thead>
        <tbody>
          @for (j of jobs(); track j.id) {
            <tr>
              <td>{{ j.windowStart | date: 'short' }} to {{ j.windowEnd | date: 'short' }}</td>
              <td>{{ j.environment }}</td>
              <td><app-chip [value]="j.status" /></td>
              <td>{{ j.groupsFound ?? '–' }}</td>
              <td><a [routerLink]="['/jobs', j.id]">Open</a></td>
            </tr>
          }
        </tbody>
      </table>
    }
  `,
})
export class Dashboard {
  protected readonly api = inject(ApiService);
  protected readonly auth = inject(AuthService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly staleHours = STALE_AFTER_HOURS;
  protected readonly envs = signal<EnvironmentView[]>([]);
  protected readonly jobs = signal<JobView[]>([]);
  protected readonly counts = signal<Counts | null>(null);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly hasData = computed(() => this.envs().length > 0);

  constructor() {
    this.load();
    const timer = setInterval(() => this.load(), 60_000);
    this.destroyRef.onDestroy(() => clearInterval(timer));
  }

  protected freshness(env: EnvironmentView): 'never' | 'stale' | 'current' {
    if (!env.lastCollectedUntil) {
      return 'never';
    }
    const ageHours = (Date.now() - new Date(env.lastCollectedUntil).getTime()) / 3_600_000;
    return ageHours > STALE_AFTER_HOURS ? 'stale' : 'current';
  }

  private load(): void {
    forkJoin({
      envs: this.api.environments(),
      jobs: this.api.jobs(undefined, 6),
      open: this.api.incidents({ status: 'OPEN', size: 1 }),
      high: this.api.incidents({ status: 'OPEN', severity: 'HIGH', size: 1 }),
      critical: this.api.incidents({ status: 'OPEN', severity: 'CRITICAL', size: 1 }),
    }).subscribe({
      next: (r) => {
        this.envs.set(r.envs);
        this.jobs.set(r.jobs);
        this.counts.set({ open: r.open.total, high: r.high.total, critical: r.critical.total });
        this.error.set(null);
        this.loading.set(false);
      },
      error: (e: unknown) => {
        this.error.set(problemMessage(e));
        this.loading.set(false);
      },
    });
  }
}
