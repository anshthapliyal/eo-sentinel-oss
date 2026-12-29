import { Component, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { AuthService } from '../core/auth.service';
import { problemMessage } from '../core/problem';

/** The single sign-on provider sends the browser back here with a one-time code, which the server exchanges. */
@Component({
  selector: 'app-sso-callback',
  imports: [RouterLink, MatCardModule, MatButtonModule],
  template: `
    <div class="auth-page">
      <mat-card class="auth-card">
        <mat-card-header>
          <mat-card-title><span class="brand-wordmark gradient-text">EO Sentinel</span></mat-card-title>
        </mat-card-header>
        <mat-card-content class="pt-4">
          @if (error(); as message) {
            <p class="text-sm" style="color: var(--mat-sys-error)" role="alert">{{ message }}</p>
            <a mat-flat-button class="btn-gradient" routerLink="/login">Back to sign-in</a>
          } @else {
            <p class="muted" role="status">Signing you in…</p>
          }
        </mat-card-content>
      </mat-card>
    </div>
  `,
})
export class SsoCallback {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  protected readonly error = signal<string | null>(null);

  constructor() {
    const params = inject(ActivatedRoute).snapshot.queryParamMap;
    const code = params.get('code');
    const state = params.get('state');
    if (!code || !state) {
      this.error.set('The sign-in was cancelled or did not finish. Try again.');
      return;
    }
    this.auth.finishSso(code, state).subscribe({
      // replaceUrl drops the used code from the history
      next: (returnUrl) => void this.router.navigateByUrl(returnUrl, { replaceUrl: true }),
      error: (e: unknown) => this.error.set(problemMessage(e)),
    });
  }
}
