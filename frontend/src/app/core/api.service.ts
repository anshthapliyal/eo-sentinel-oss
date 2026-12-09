import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import {
  CreatedRunner,
  EnvironmentView,
  IncidentDetail,
  IncidentStatus,
  IncidentSummary,
  JobDetail,
  JobView,
  Page,
  Role,
  RunnerView,
  UserSummary,
  UserWithPassword,
} from './models';

export interface IncidentQuery {
  environment?: string;
  status?: string;
  severity?: string;
  jobId?: string;
  q?: string;
  page?: number;
  size?: number;
}

/** Typed calls to the EO Sentinel backend. */
@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);

  environments(): Observable<EnvironmentView[]> {
    return this.http.get<EnvironmentView[]>('/api/environments');
  }

  jobs(environment?: string, limit = 25): Observable<JobView[]> {
    let params = new HttpParams().set('limit', limit);
    if (environment) {
      params = params.set('environment', environment);
    }
    return this.http.get<JobView[]>('/api/jobs', { params });
  }

  job(id: string): Observable<JobDetail> {
    return this.http.get<JobDetail>(`/api/jobs/${id}`);
  }

  createJob(environment: string, windowStart: Date, windowEnd: Date): Observable<JobView> {
    return this.http.post<JobView>('/api/jobs', {
      environment,
      windowStart: windowStart.toISOString(),
      windowEnd: windowEnd.toISOString(),
    });
  }

  cancelJob(id: string): Observable<JobView> {
    return this.http.post<JobView>(`/api/jobs/${id}/cancel`, {});
  }

  incidents(query: IncidentQuery): Observable<Page<IncidentSummary>> {
    let params = new HttpParams();
    for (const [key, value] of Object.entries(query)) {
      if (value !== undefined && value !== null && value !== '') {
        params = params.set(key, String(value));
      }
    }
    return this.http.get<Page<IncidentSummary>>('/api/incidents', { params });
  }

  incident(id: string): Observable<IncidentDetail> {
    return this.http.get<IncidentDetail>(`/api/incidents/${id}`);
  }

  setIncidentStatus(id: string, status: IncidentStatus, reason: string): Observable<IncidentSummary> {
    return this.http.patch<IncidentSummary>(`/api/incidents/${id}/status`, { status, reason });
  }

  runners(): Observable<RunnerView[]> {
    return this.http.get<RunnerView[]>('/api/runners');
  }

  createRunner(name: string): Observable<CreatedRunner> {
    return this.http.post<CreatedRunner>('/api/runners', { name });
  }

  revokeRunner(id: string): Observable<RunnerView> {
    return this.http.post<RunnerView>(`/api/runners/${id}/revoke`, {});
  }

  users(): Observable<UserSummary[]> {
    return this.http.get<UserSummary[]>('/api/users');
  }

  createUser(email: string, role: Role, mustChangePassword: boolean): Observable<UserWithPassword> {
    return this.http.post<UserWithPassword>('/api/users', { email, role, mustChangePassword });
  }

  setUserEnabled(id: string, enabled: boolean): Observable<UserSummary> {
    return this.http.post<UserSummary>(`/api/users/${id}/${enabled ? 'enable' : 'disable'}`, {});
  }

  resetUserPassword(id: string, mustChangePassword: boolean): Observable<UserWithPassword> {
    return this.http.post<UserWithPassword>(`/api/users/${id}/reset-password`, { mustChangePassword });
  }
}
