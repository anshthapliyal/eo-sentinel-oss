import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { ApiService } from '../core/api.service';
import { AuthService } from '../core/auth.service';
import { JobView } from '../core/models';
import { problemMessage } from '../core/problem';
import { StatusChip } from '../shared/status-chip';

@Component({
  selector: 'app-job-list',
  imports: [RouterLink, DatePipe, MatButtonModule, StatusChip],
  template: `
    <div class="flex items-center justify-between mb-4">
      <h1 class="text-2xl font-semibold">Investigations</h1>
      @if (auth.isAdmin()) {
        <a mat-flat-button routerLink="/investigate">New investigation</a>
      }
    </div>
    @if (error()) {
      <p role="alert" style="color: var(--mat-sys-error)">{{ error() }}</p>
    }
    @if (loading()) {
      <p class="muted">Loading…</p>
    } @else if (jobs().length === 0) {
      <p class="muted">No investigations yet.</p>
    } @else {
      <table class="data">
        <thead>
          <tr>
            <th>Created</th><th>Window</th><th>Environment</th><th>Status</th>
            <th>Lines</th><th>Groups</th><th></th>
          </tr>
        </thead>
        <tbody>
          @for (j of jobs(); track j.id) {
            <tr>
              <td>{{ j.createdAt | date: 'short' }}</td>
              <td>{{ j.windowStart | date: 'short' }} to {{ j.windowEnd | date: 'short' }}</td>
              <td>{{ j.environment }}</td>
              <td><app-chip [value]="j.status" /></td>
              <td>{{ j.linesRead ?? '–' }}</td>
              <td>{{ j.groupsFound ?? '–' }}</td>
              <td><a [routerLink]="['/jobs', j.id]">Open</a></td>
            </tr>
          }
        </tbody>
      </table>
    }
  `,
})
export class JobList {
  protected readonly auth = inject(AuthService);
  private readonly api = inject(ApiService);

  protected readonly jobs = signal<JobView[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  constructor() {
    this.api.jobs(undefined, 50).subscribe({
      next: (jobs) => {
        this.jobs.set(jobs);
        this.loading.set(false);
      },
      error: (e: unknown) => {
        this.error.set(problemMessage(e));
        this.loading.set(false);
      },
    });
  }
}
