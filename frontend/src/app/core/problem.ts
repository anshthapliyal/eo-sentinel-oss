import { HttpErrorResponse } from '@angular/common/http';

/** Turns an API error (RFC 9457 Problem Details from the backend, or a network failure) into text for people. */
export function problemMessage(err: unknown): string {
  if (!(err instanceof HttpErrorResponse)) {
    return 'Something went wrong. Please try again.';
  }
  if (err.status === 0) {
    return 'Cannot reach the server. Check your connection and try again.';
  }
  const body = err.error as { detail?: string; errors?: string[] } | null;
  const detail = body?.detail;
  const errors = body?.errors;
  if (errors?.length) {
    return `${detail ?? 'Request failed'}: ${errors.join('; ')}`;
  }
  if (detail) {
    return detail;
  }
  if (err.status === 403) {
    return 'You do not have permission to do that.';
  }
  return `The server answered ${err.status}. Please try again.`;
}
