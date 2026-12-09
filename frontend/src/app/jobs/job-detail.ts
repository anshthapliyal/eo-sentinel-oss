import { DatePipe, KeyValuePipe } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { ApiService } from '../core/api.service';
import { AuthService } from '../core/auth.service';
import { JobDetail as JobDetailModel, isActive } from '../core/models';
import { problemMessage } from '../core/problem';
import { StatusChip } from '../shared/status-chip';

/** The job page refreshes this often while a runner is working on the job. */
export const JOB_POLL_MS = 5000;

@Component({
  selector: 'app-job-detail',
  imports: [DatePipe, KeyValuePipe, RouterLink, MatButtonModule, MatProgressBarModule, StatusChip],
  template: `
    <a routerLink="/jobs" class="text-sm">← Investigations</a>
    @if (error() && !detail()) {
      <p role="alert" style="color: var(--mat-sys-error)" class="mt-4">{{ error() }}</p>
    }
    @if (detail(); as d) {
      <div class="flex flex-wrap items-center gap-3 mt-2 mb-1">
        <h1 class="text-2xl font-semibold">{{ d.job.environment }} investigation</h1>
        <app-chip [value]="d.job.status" />
        @if (active()) {
          <span class="muted text-sm">updating every 5 s</span>
        }
      </div>
      <p class="muted mb-3">
        {{ d.job.windowStart | date: 'medium' }} to {{ d.job.windowEnd | date: 'medium' }}
        · {{ d.job.type.toLowerCase() }} · attempt {{ d.job.attempt }} of {{ d.job.maxAttempts }}
        @if (d.job.runnerName) { · runner {{ d.job.runnerName }} }
      </p>
      @if (active()) {
        <mat-progress-bar mode="indeterminate" aria-label="Investigation in progress" />
      }

      @if (d.job.errorMessage) {
        <p role="alert" class="mt-3" style="color: var(--mat-sys-error)">
          {{ d.job.errorCode }}: {{ d.job.errorMessage }}
        </p>
      }

      @switch (d.job.status) {
        @case ('PENDING') {
          <p class="mt-3">Waiting for a runner to pick this up. The runner must be running on the laptop with VPN access.</p>
        }
        @case ('READY_FOR_REVIEW') {
          <div class="mt-3">
            <p>
              Evidence is collected and grouped. A running runner daemon analyses it with Claude Code on its own,
              and retries a failed analysis about every 30 minutes. To analyse it now, run this on the runner machine:
            </p>
            <pre class="code mt-1">eo-runner analyze {{ d.job.id }}</pre>
            <p class="muted text-sm mt-1">
              Or open the workspace folder in Claude Code and finish with
              <code>eo-runner submit {{ d.job.id }}</code>.
            </p>
          </div>
        }
        @case ('COMPLETED') {
          <p class="mt-3">Finished.</p>
        }
      }

      <div class="flex flex-wrap gap-2 mt-4">
        @if (d.job.groupsFound !== null && d.job.groupsFound > 0) {
          <a mat-flat-button routerLink="/incidents" [queryParams]="{ jobId: d.job.id, status: '' }">
            View {{ d.job.groupsFound }} incident groups
          </a>
        }
        @if (auth.isAdmin() && (d.job.status === 'PENDING' || d.job.status === 'READY_FOR_REVIEW')) {
          <button mat-stroked-button type="button" (click)="cancel()">Cancel investigation</button>
        }
      </div>

      <div class="grid gap-6 md:grid-cols-2 mt-6">
        <section class="panel p-5">
          <h2 class="text-lg font-semibold mb-3">Progress</h2>
          @if (d.events.length === 0) {
            <p class="muted">No events yet.</p>
          }
          <ol class="m-0 p-0 list-none flex flex-col gap-2">
            @for (e of d.events; track e.id) {
              <li class="border-l-2 pl-3" style="border-color: var(--brand-violet)">
                <div class="text-sm muted">{{ e.at | date: 'mediumTime' }} · {{ e.stage.toLowerCase().replaceAll('_', ' ') }}</div>
                <div>{{ e.message }}</div>
              </li>
            }
          </ol>
        </section>

        <section class="panel p-5 self-start">
          <h2 class="text-lg font-semibold mb-3">Evidence</h2>
          <dl class="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 m-0">
            <dt class="muted">Log lines read</dt><dd class="m-0">{{ d.job.linesRead ?? '–' }}</dd>
            <dt class="muted">Incident groups</dt><dd class="m-0">{{ d.job.groupsFound ?? '–' }}</dd>
            <dt class="muted">Lines not stitched</dt><dd class="m-0">{{ d.job.stitchingFailures ?? '–' }}</dd>
            <dt class="muted">Source commits</dt>
            <dd class="m-0">
              @for (s of d.job.deployedShas | keyvalue; track s.key) {
                <div><code>{{ s.key }}</code> {{ s.value.substring(0, 10) }}</div>
              } @empty { – }
              @if (d.job.deployedShaSource) {
                <div class="muted text-sm">found by: {{ shaSource(d.job.deployedShaSource) }}</div>
              }
            </dd>
            <dt class="muted">Data masked</dt>
            <dd class="m-0">
              @for (r of d.job.redactionCounts | keyvalue; track r.key) {
                <span class="chip chip-neutral mr-1">{{ r.key.toLowerCase().replaceAll('_', ' ') }} × {{ r.value }}</span>
              } @empty { none }
            </dd>
          </dl>
        </section>
      </div>
    }
  `,
})
export class JobDetail {
  protected readonly auth = inject(AuthService);
  private readonly api = inject(ApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly detail = signal<JobDetailModel | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly active = computed(() => {
    const d = this.detail();
    return d ? isActive(d.job.status) : false;
  });

  private timer: ReturnType<typeof setTimeout> | null = null;
  private readonly id = this.route.snapshot.paramMap.get('id') ?? '';

  constructor() {
    this.destroyRef.onDestroy(() => this.stop());
    this.refresh();
  }

  protected shaSource(source: string): string {
    switch (source) {
      case 'ACTUATOR_INFO':
        return 'the deployed app (exact)';
      case 'BRANCH_HEAD':
        return 'the head of the configured branch (may be newer than what runs)';
      case 'LOCAL_HEAD':
        return 'the runner’s local checkout (may differ from what runs)';
      default:
        return source.toLowerCase().replaceAll('_', ' ');
    }
  }

  protected cancel(): void {
    this.api.cancelJob(this.id).subscribe({
      next: () => this.refresh(),
      error: (e: unknown) => this.error.set(problemMessage(e)),
    });
  }

  private refresh(): void {
    this.stop();
    this.api.job(this.id).subscribe({
      next: (d) => {
        this.detail.set(d);
        this.error.set(null);
        if (isActive(d.job.status)) {
          this.timer = setTimeout(() => this.refresh(), JOB_POLL_MS);
        }
      },
      error: (e: unknown) => {
        this.error.set(problemMessage(e));
        // Keep trying while we already have a job on screen: a brief outage should not freeze the page.
        if (this.detail()) {
          this.timer = setTimeout(() => this.refresh(), JOB_POLL_MS * 2);
        }
      },
    });
  }

  private stop(): void {
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
  }
}
