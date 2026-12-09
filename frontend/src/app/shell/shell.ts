import { Component, inject } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { Icon } from '../shared/icon';
import { ThemeToggle } from '../shared/theme-toggle';

/**
 * The signed-in frame: a sidebar with the brand, navigation, the current user, the theme toggle and sign
 * out. Below 768px it becomes a top bar with scrolling navigation.
 */
@Component({
  selector: 'app-shell',
  imports: [RouterOutlet, RouterLink, RouterLinkActive, Icon, ThemeToggle],
  template: `
    <div class="layout">
      <aside class="sidebar">
        <a routerLink="/dashboard" class="brand">
          <span class="brand-name gradient-text">EO Sentinel</span>
          <span class="brand-sub">Log monitoring</span>
        </a>
        <nav class="nav" aria-label="Main">
          <a routerLink="/dashboard" routerLinkActive="active" ariaCurrentWhenActive="page">
            <app-icon name="dashboard" /> Dashboard
          </a>
          <a routerLink="/incidents" routerLinkActive="active" ariaCurrentWhenActive="page">
            <app-icon name="incidents" /> Incidents
          </a>
          <a routerLink="/jobs" routerLinkActive="active" ariaCurrentWhenActive="page">
            <app-icon name="investigations" /> Investigations
          </a>
          @if (auth.isAdmin()) {
            <a routerLink="/runners" routerLinkActive="active" ariaCurrentWhenActive="page">
              <app-icon name="runners" /> Runners
            </a>
            <a routerLink="/users" routerLinkActive="active" ariaCurrentWhenActive="page">
              <app-icon name="users" /> Users
            </a>
          }
        </nav>
        <div class="foot">
          <div class="user">
            <span class="user-email">{{ auth.user()?.email }}</span>
            <span class="user-role">{{ roleLabel() }}</span>
          </div>
          <app-theme-toggle />
          <button type="button" class="signout" (click)="auth.logout()" aria-label="Sign out" title="Sign out">
            <app-icon name="signout" /> <span class="signout-label">Sign out</span>
          </button>
        </div>
      </aside>
      <main class="content">
        <div class="mx-auto max-w-6xl">
          <router-outlet />
        </div>
      </main>
    </div>
  `,
  styles: `
    .layout { display: flex; min-height: 100vh; }
    .sidebar {
      position: sticky; top: 0; height: 100vh; width: 240px; flex: none;
      display: flex; flex-direction: column;
      background: var(--card); border-right: 1px solid var(--border);
    }
    .brand {
      display: flex; flex-direction: column; gap: 2px; padding: 20px 20px 18px;
      text-decoration: none; border-bottom: 1px solid var(--border);
    }
    .brand-name { font-size: 1.35rem; font-weight: 700; letter-spacing: -0.01em; width: fit-content; }
    .brand-sub { font-size: 0.75rem; color: var(--muted-fg); }
    .nav { display: flex; flex-direction: column; gap: 4px; padding: 16px 12px; flex: 1; }
    .nav a, .signout {
      display: flex; align-items: center; gap: 10px; padding: 10px 12px; border-radius: 10px;
      color: var(--fg); text-decoration: none; font-size: 0.95rem;
    }
    .nav a:hover, .signout:hover { background: var(--hover); }
    .nav a.active { background: var(--violet-tint); color: var(--accent-text); font-weight: 600; }
    .foot { display: flex; flex-direction: column; gap: 2px; padding: 12px; border-top: 1px solid var(--border); }
    .user { display: flex; flex-direction: column; padding: 6px 12px 8px; min-width: 0; }
    .user-email { font-size: 0.85rem; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .user-role { font-size: 0.75rem; color: var(--muted-fg); text-transform: capitalize; }
    .signout {
      width: 100%; border: 0; background: transparent; cursor: pointer; font: inherit; font-size: 0.9rem;
      color: var(--muted-fg); text-align: left;
    }
    .signout:hover { color: var(--fg); }
    .content { flex: 1; min-width: 0; padding: 28px 32px; }

    @media (max-width: 767px) {
      .layout { flex-direction: column; }
      .sidebar {
        position: static; height: auto; width: auto; flex-direction: row; flex-wrap: wrap; align-items: center;
        border-right: 0; border-bottom: 1px solid var(--border);
      }
      .brand { border-bottom: 0; padding: 12px 16px; flex: 1; }
      .brand-name { white-space: nowrap; font-size: 1.2rem; }
      .brand-sub { display: none; }
      .foot { flex-direction: row; border-top: 0; padding: 8px; gap: 4px; }
      .signout { width: auto; padding: 9px; }
      .signout-label { display: none; }
      .user { display: none; }
      .foot app-theme-toggle { width: auto; }
      .nav { order: 3; flex: 1 1 100%; flex-direction: row; overflow-x: auto; padding: 0 8px 8px; }
      .nav a { white-space: nowrap; }
      .content { padding: 20px 16px; }
    }
  `,
})
export class Shell {
  protected readonly auth = inject(AuthService);
  protected roleLabel(): string {
    return this.auth.isAdmin() ? 'admin' : 'viewer';
  }
}
