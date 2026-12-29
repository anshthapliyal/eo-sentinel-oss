import { Routes } from '@angular/router';
import { adminGuard, authGuard } from './core/guards';
import { Shell } from './shell/shell';

export const routes: Routes = [
  {
    path: 'login',
    loadComponent: () => import('./auth/login').then((m) => m.Login),
  },
  {
    path: 'auth/callback',
    loadComponent: () => import('./auth/sso-callback').then((m) => m.SsoCallback),
  },
  {
    path: 'forgot-password',
    loadComponent: () => import('./auth/forgot-password').then((m) => m.ForgotPassword),
  },
  {
    path: 'reset-password',
    loadComponent: () => import('./auth/reset-password').then((m) => m.ResetPassword),
  },
  {
    path: 'change-password',
    canActivate: [authGuard],
    loadComponent: () => import('./auth/change-password').then((m) => m.ChangePassword),
  },
  {
    path: '',
    component: Shell,
    canActivate: [authGuard],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'dashboard' },
      {
        path: 'dashboard',
        loadComponent: () => import('./dashboard/dashboard').then((m) => m.Dashboard),
      },
      {
        path: 'investigate',
        canActivate: [adminGuard],
        loadComponent: () => import('./jobs/investigate').then((m) => m.Investigate),
      },
      { path: 'jobs', loadComponent: () => import('./jobs/job-list').then((m) => m.JobList) },
      { path: 'jobs/:id', loadComponent: () => import('./jobs/job-detail').then((m) => m.JobDetail) },
      {
        path: 'incidents',
        loadComponent: () => import('./incidents/incident-list').then((m) => m.IncidentList),
      },
      {
        path: 'incidents/:id',
        loadComponent: () => import('./incidents/incident-detail').then((m) => m.IncidentDetail),
      },
      {
        path: 'runners',
        canActivate: [adminGuard],
        loadComponent: () => import('./runners/runners').then((m) => m.Runners),
      },
      {
        path: 'users',
        canActivate: [adminGuard],
        loadComponent: () => import('./users/users').then((m) => m.Users),
      },
    ],
  },
  { path: '**', redirectTo: '' },
];
