import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatSelectModule } from '@angular/material/select';
import { ApiService } from '../core/api.service';
import { IncidentSummary } from '../core/models';
import { problemMessage } from '../core/problem';
import { StatusChip } from '../shared/status-chip';

@Component({
  selector: 'app-incident-list',
  imports: [
    DatePipe, RouterLink, ReactiveFormsModule, MatButtonModule, MatFormFieldModule, MatInputModule,
    MatPaginatorModule, MatSelectModule, StatusChip,
  ],
  template: `
    <h1 class="text-2xl font-semibold mb-1">Incidents</h1>
    @if (jobId()) {
      <p class="muted mb-2">
        Showing groups from one investigation.
        <a [routerLink]="[]" [queryParams]="{ jobId: null }" queryParamsHandling="merge">Show all</a>
      </p>
    }

    <form [formGroup]="filters" (ngSubmit)="search()" class="flex flex-wrap gap-3 items-start mt-2">
      <mat-form-field class="w-44">
        <mat-label>Status</mat-label>
        <mat-select formControlName="status" (selectionChange)="search()">
          <mat-option value="">Any (except suppressed)</mat-option>
          @for (s of statuses; track s) { <mat-option [value]="s">{{ s.toLowerCase() }}</mat-option> }
        </mat-select>
      </mat-form-field>
      <mat-form-field class="w-40">
        <mat-label>Severity</mat-label>
        <mat-select formControlName="severity" (selectionChange)="search()">
          <mat-option value="">Any</mat-option>
          @for (s of severities; track s) { <mat-option [value]="s">{{ s.toLowerCase() }}</mat-option> }
        </mat-select>
      </mat-form-field>
      <mat-form-field class="w-64">
        <mat-label>Search</mat-label>
        <input matInput formControlName="q" placeholder="title, exception or endpoint" />
      </mat-form-field>
      <button mat-stroked-button type="submit" class="mt-2">Search</button>
    </form>

    @if (error()) {
      <p role="alert" style="color: var(--mat-sys-error)">{{ error() }}</p>
    }
    @if (loading()) {
      <p class="muted">Loading…</p>
    } @else if (items().length === 0) {
      <p class="muted">No incidents match these filters.</p>
    } @else {
      <table class="data">
        <thead>
          <tr>
            <th>Severity</th><th>Incident</th><th>Status</th><th>Seen</th><th>Last seen</th>
          </tr>
        </thead>
        <tbody>
          @for (i of items(); track i.id) {
            <tr>
              <td><app-chip [value]="i.severity" /></td>
              <td>
                <a [routerLink]="['/incidents', i.id]" class="font-medium">{{ i.title }}</a>
                <div class="muted text-sm">
                  {{ i.environment }}
                  @if (i.appFrame) { · {{ i.appFrame }} }
                  @if (i.endpoint) { · {{ i.endpoint }} }
                </div>
              </td>
              <td><app-chip [value]="i.status" /></td>
              <td>
                {{ i.jobOccurrenceCount ?? i.occurrenceCount }}×
                @if (i.jobOccurrenceCount !== null) {
                  <span class="muted text-sm">({{ i.occurrenceCount }} total)</span>
                }
              </td>
              <td>{{ i.lastSeen | date: 'short' }}</td>
            </tr>
          }
        </tbody>
      </table>
      <mat-paginator
        [length]="total()" [pageSize]="size()" [pageIndex]="page()" [pageSizeOptions]="[10, 25, 50]"
        (page)="pageChange($event)" aria-label="Incident pages" />
    }
  `,
})
export class IncidentList {
  private readonly api = inject(ApiService);
  private readonly fb = inject(FormBuilder);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  protected readonly statuses = ['OPEN', 'ACKNOWLEDGED', 'RESOLVED', 'IGNORED', 'SUPPRESSED'];
  protected readonly severities = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'];

  protected readonly items = signal<IncidentSummary[]>([]);
  protected readonly total = signal(0);
  protected readonly page = signal(0);
  protected readonly size = signal(25);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly jobId = signal<string | null>(null);

  protected readonly filters = this.fb.nonNullable.group({ status: 'OPEN', severity: '', q: '' });

  constructor() {
    this.route.queryParamMap.subscribe((params) => {
      this.jobId.set(params.get('jobId'));
      const status = params.get('status');
      this.filters.patchValue({
        status: status === null ? 'OPEN' : status,
        severity: params.get('severity') ?? '',
        q: params.get('q') ?? '',
      }, { emitEvent: false });
      this.page.set(0);
      this.load();
    });
  }

  protected search(): void {
    const { status, severity, q } = this.filters.getRawValue();
    void this.router.navigate([], {
      queryParams: { status, severity: severity || null, q: q || null },
      queryParamsHandling: 'merge',
    });
  }

  protected pageChange(e: PageEvent): void {
    this.page.set(e.pageIndex);
    this.size.set(e.pageSize);
    this.load();
  }

  private load(): void {
    this.loading.set(true);
    const { status, severity, q } = this.filters.getRawValue();
    this.api
      .incidents({
        status, severity, q,
        jobId: this.jobId() ?? undefined,
        page: this.page(),
        size: this.size(),
      })
      .subscribe({
        next: (p) => {
          this.items.set(p.items);
          this.total.set(p.total);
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
