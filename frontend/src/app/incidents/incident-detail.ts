import { DatePipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { ApiService } from '../core/api.service';
import { AuthService } from '../core/auth.service';
import { EvidenceRef, IncidentDetail as IncidentDetailModel, IncidentStatus } from '../core/models';
import { problemMessage } from '../core/problem';
import { StatusChip } from '../shared/status-chip';

@Component({
  selector: 'app-incident-detail',
  imports: [
    DatePipe, RouterLink, ReactiveFormsModule, MatButtonModule, MatFormFieldModule, MatInputModule,
    MatSelectModule, StatusChip,
  ],
  template: `
    <a routerLink="/incidents" class="text-sm">← Incidents</a>
    @if (error() && !detail()) {
      <p role="alert" style="color: var(--mat-sys-error)" class="mt-4">{{ error() }}</p>
    }
    @if (detail(); as d) {
      <div class="flex flex-wrap items-center gap-2 mt-2">
        <app-chip [value]="d.incident.severity" />
        <app-chip [value]="d.incident.status" />
        <span class="chip chip-neutral">{{ d.incident.category.toLowerCase() }}</span>
      </div>
      <h1 class="text-2xl font-semibold mt-2 mb-1" style="overflow-wrap: anywhere">{{ d.incident.title }}</h1>
      <p class="muted">
        {{ d.incident.environment }} · seen {{ d.incident.occurrenceCount }}× between
        {{ d.incident.firstSeen | date: 'medium' }} and {{ d.incident.lastSeen | date: 'medium' }}
      </p>
      <dl class="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 mt-3 mb-0">
        @if (d.incident.exceptionType) {
          <dt class="muted">Exception</dt><dd class="m-0"><code>{{ d.incident.exceptionType }}</code></dd>
        }
        @if (d.incident.logger) {
          <dt class="muted">Logger</dt><dd class="m-0"><code>{{ d.incident.logger }}</code></dd>
        }
        @if (d.incident.appFrame) {
          <dt class="muted">First app frame</dt><dd class="m-0"><code>{{ d.incident.appFrame }}</code></dd>
        }
        @if (d.incident.endpoint) {
          <dt class="muted">Endpoint</dt><dd class="m-0"><code>{{ d.incident.endpoint }}</code></dd>
        }
      </dl>

      <h2 class="text-xl font-semibold mt-8 mb-2">Analysis</h2>
      @if (d.findings.length === 0) {
        <p class="muted">
          No analysis yet. Claude’s findings appear here after the investigation is analysed
          (<code>eo-runner analyze &lt;jobId&gt;</code>). Everything it writes is a hypothesis for a person to review.
        </p>
      }
      @for (f of d.findings; track f.id) {
        <section class="panel p-4 mb-4">
          <div class="flex flex-wrap items-center gap-2 mb-2">
            <span class="chip" [class]="'chip ' + confidenceTone(f.confidence)">
              confidence: {{ f.confidence.toLowerCase().replaceAll('_', ' ') }}
            </span>
            @if (f.suggestedSeverity && f.suggestedSeverity !== d.incident.severity) {
              <span class="chip chip-info">Claude suggests severity {{ f.suggestedSeverity.toLowerCase() }}</span>
            }
            <span class="muted text-sm">{{ f.createdAt | date: 'medium' }} · a hypothesis, needs human review</span>
          </div>
          <p class="mt-0">{{ f.summary }}</p>
          <h3 class="font-semibold mt-3 mb-1">Likely root cause</h3>
          <p class="mt-0">{{ f.rootCause.description }}</p>
          @if (f.rootCause.confidenceRationale) {
            <p class="muted text-sm mt-0">{{ f.rootCause.confidenceRationale }}</p>
          }
          @if (f.rootCause.evidence?.length) {
            <p class="mb-1">
              Evidence:
              @for (e of f.rootCause.evidence; track $index) {
                @if (isLog(e)) {
                  <a [href]="'#' + e.id" (click)="focus(e.id, $event)" class="mr-2">{{ e.id }}</a>
                } @else {
                  <span class="chip chip-neutral mr-2" title="Source file in the runner workspace">
                    {{ e.id }}{{ e.line ? ' line ' + e.line : '' }}
                  </span>
                }
              }
            </p>
          }
          @if (f.fixes.length) {
            <h3 class="font-semibold mt-3 mb-1">Suggested fixes</h3>
            <ul class="mt-0">
              @for (fix of f.fixes; track $index) {
                <li>
                  <span class="chip" [class]="'chip ' + priorityTone(fix.priority)">{{ fix.priority.toLowerCase() }}</span>
                  {{ fix.description }}
                  @if (fix.rationale) { <span class="muted"> — {{ fix.rationale }}</span> }
                </li>
              }
            </ul>
          }
          @if (f.payload.testCases?.length) {
            <h3 class="font-semibold mt-3 mb-1">Tests that would catch it</h3>
            <ul class="mt-0">
              @for (t of f.payload.testCases; track $index) { <li>{{ t }}</li> }
            </ul>
          }
        </section>
      }

      <h2 class="text-xl font-semibold mt-8 mb-2">Occurrences</h2>
      <p class="muted text-sm mt-0">Representative examples, with personal data masked.</p>
      @for (o of d.occurrences; track o.id) {
        <section class="mb-4" [id]="o.evidenceId ?? ''">
          <div class="text-sm muted mb-1">
            @if (o.evidenceId) { <strong>{{ o.evidenceId }}</strong> · }
            {{ o.occurredAt | date: 'medium' }}
            @if (o.traceId) { · trace <code>{{ o.traceId }}</code> }
          </div>
          @if (o.callPath.length) {
            <div class="text-sm mb-1">Call path: {{ o.callPath.join(' → ') }}</div>
          }
          <pre class="code">{{ o.excerpt }}</pre>
        </section>
      }

      <h2 class="text-xl font-semibold mt-8 mb-2">Status</h2>
      @if (auth.isAdmin()) {
        <form [formGroup]="statusForm" (ngSubmit)="changeStatus()" class="flex flex-wrap gap-3 items-start">
          <mat-form-field class="w-48">
            <mat-label>Set status</mat-label>
            <mat-select formControlName="status">
              @for (s of settable; track s) { <mat-option [value]="s">{{ s.toLowerCase() }}</mat-option> }
            </mat-select>
          </mat-form-field>
          <mat-form-field class="w-80">
            <mat-label>Reason {{ statusForm.controls.status.value === 'IGNORED' ? '(required)' : '(optional)' }}</mat-label>
            <input matInput formControlName="reason" />
          </mat-form-field>
          <button mat-flat-button type="submit" class="mt-1" [disabled]="busy()">Update</button>
        </form>
        @if (statusError()) {
          <p role="alert" style="color: var(--mat-sys-error)">{{ statusError() }}</p>
        }
      }
      <ol class="mt-2 p-0 list-none flex flex-col gap-1">
        @for (h of d.history; track h.id) {
          <li class="text-sm">
            <span class="muted">{{ h.at | date: 'medium' }}</span> · {{ h.actor }}:
            {{ (h.fromStatus ?? 'new').toLowerCase() }} → {{ h.toStatus.toLowerCase() }}
            @if (h.reason) { — {{ h.reason }} }
          </li>
        }
      </ol>

      @if (d.jobs.length) {
        <h2 class="text-xl font-semibold mt-8 mb-2">Seen in investigations</h2>
        <ul class="mt-0">
          @for (j of d.jobs; track j.jobId) {
            <li>
              <a [routerLink]="['/jobs', j.jobId]">{{ j.lastSeen | date: 'medium' }}</a>
              — {{ j.occurrenceCount }}×
            </li>
          }
        </ul>
      }
    }
  `,
})
export class IncidentDetail {
  protected readonly auth = inject(AuthService);
  private readonly api = inject(ApiService);
  private readonly fb = inject(FormBuilder);
  private readonly id = inject(ActivatedRoute).snapshot.paramMap.get('id') ?? '';

  protected readonly settable: IncidentStatus[] = ['OPEN', 'ACKNOWLEDGED', 'RESOLVED', 'IGNORED'];
  protected readonly detail = signal<IncidentDetailModel | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly statusError = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly statusForm = this.fb.nonNullable.group({
    status: 'ACKNOWLEDGED' as IncidentStatus,
    reason: '',
  });
  protected readonly current = computed(() => this.detail()?.incident.status);

  constructor() {
    this.load();
  }

  protected isLog(e: EvidenceRef): boolean {
    return e.id.startsWith('L');
  }

  protected focus(id: string, event: Event): void {
    event.preventDefault();
    document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }

  protected confidenceTone(confidence: string): string {
    return confidence === 'HIGH' ? 'chip-good' : confidence === 'MEDIUM' ? 'chip-info' : 'chip-warn';
  }

  protected priorityTone(priority: string): string {
    return priority === 'HIGH' ? 'chip-bad' : priority === 'MEDIUM' ? 'chip-warn' : 'chip-info';
  }

  protected changeStatus(): void {
    const { status, reason } = this.statusForm.getRawValue();
    if (status === 'IGNORED' && !reason.trim()) {
      this.statusError.set('Give a reason to ignore an incident.');
      return;
    }
    this.busy.set(true);
    this.statusError.set(null);
    this.api.setIncidentStatus(this.id, status, reason.trim()).subscribe({
      next: () => {
        this.busy.set(false);
        this.statusForm.patchValue({ reason: '' });
        this.load();
      },
      error: (e: unknown) => {
        this.busy.set(false);
        this.statusError.set(problemMessage(e));
      },
    });
  }

  private load(): void {
    this.api.incident(this.id).subscribe({
      next: (d) => {
        this.detail.set(d);
        this.error.set(null);
      },
      error: (e: unknown) => this.error.set(problemMessage(e)),
    });
  }
}
