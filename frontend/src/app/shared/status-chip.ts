import { Component, computed, input } from '@angular/core';

const TONES: Record<string, string> = {
  // job states
  PENDING: 'chip-neutral',
  CLAIMED: 'chip-info',
  COLLECTING: 'chip-info',
  ANALYSING: 'chip-info',
  READY_FOR_REVIEW: 'chip-warn',
  COMPLETED: 'chip-good',
  FAILED: 'chip-bad',
  CANCELLED: 'chip-neutral',
  // incident states
  OPEN: 'chip-warn',
  ACKNOWLEDGED: 'chip-info',
  RESOLVED: 'chip-good',
  IGNORED: 'chip-neutral',
  SUPPRESSED: 'chip-neutral',
  // severities
  CRITICAL: 'chip-bad',
  HIGH: 'chip-bad',
  MEDIUM: 'chip-warn',
  LOW: 'chip-info',
};

/** A small coloured label for a job status, incident status or severity. The text always names the value. */
@Component({
  selector: 'app-chip',
  template: `<span class="chip" [class]="'chip ' + tone()">{{ label() }}</span>`,
})
export class StatusChip {
  readonly value = input.required<string>();
  readonly label = computed(() => this.value().replaceAll('_', ' ').toLowerCase());
  readonly tone = computed(() => TONES[this.value()] ?? 'chip-neutral');
}
