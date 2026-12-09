import { Component, computed, inject, input } from '@angular/core';
import { ThemeService } from '../core/theme.service';
import { Icon } from './icon';

/** Switches between light and dark mode. `compact` shows the icon only (the label stays for screen readers). */
@Component({
  selector: 'app-theme-toggle',
  imports: [Icon],
  template: `
    <button type="button" class="theme-toggle" [class.compact]="compact()" (click)="theme.toggle()"
      [attr.aria-label]="label()" [attr.title]="label()">
      <app-icon [name]="theme.theme() === 'dark' ? 'sun' : 'moon'" />
      @if (!compact()) { <span>{{ label() }}</span> }
    </button>
  `,
  styles: `
    .theme-toggle {
      display: flex; align-items: center; gap: 10px; width: 100%;
      padding: 10px 12px; border: 0; border-radius: 10px; cursor: pointer;
      background: transparent; color: var(--muted-fg); font: inherit; font-size: 0.9rem; text-align: left;
    }
    .theme-toggle:hover { background: var(--hover); color: var(--fg); }
    /* In the phone top bar the icon is enough; the button keeps its accessible name. */
    @media (max-width: 767px) {
      .theme-toggle span { display: none; }
      .theme-toggle { width: auto; padding: 9px; }
    }
    .theme-toggle.compact {
      width: auto; padding: 9px; border: 1px solid var(--border); border-radius: 999px;
      background: var(--card); box-shadow: var(--shadow-card);
    }
  `,
})
export class ThemeToggle {
  protected readonly theme = inject(ThemeService);
  readonly compact = input(false);
  protected readonly label = computed(() => (this.theme.theme() === 'dark' ? 'Light mode' : 'Dark mode'));
}
