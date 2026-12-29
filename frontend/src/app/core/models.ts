/** Shapes returned by the EO Sentinel backend API (see backend controllers). */

export type Role = 'ADMIN' | 'VIEWER';

export interface UserView {
  id: string;
  email: string;
  role: Role;
  mustChangePassword: boolean;
}

export interface LoginResponse {
  token: string;
  expiresAt: string;
  user: UserView;
}

/** How people sign in: the single sign-on provider's name, or null when passwords are used. */
export interface SignInOptions {
  ssoName: string | null;
}

export interface EnvironmentView {
  code: string;
  displayName: string;
  enabled: boolean;
  maxWindowHours: number;
  /** End of the newest window collected successfully, or null when nothing was collected yet. */
  lastCollectedUntil: string | null;
}

export type JobStatus =
  | 'PENDING'
  | 'CLAIMED'
  | 'COLLECTING'
  | 'READY_FOR_REVIEW'
  | 'ANALYSING'
  | 'COMPLETED'
  | 'FAILED'
  | 'CANCELLED';

export interface JobView {
  id: string;
  environment: string;
  type: 'MANUAL' | 'DAILY';
  windowStart: string;
  windowEnd: string;
  status: JobStatus;
  attempt: number;
  maxAttempts: number;
  runnerId: string | null;
  runnerName: string | null;
  deployedShas: Record<string, string>;
  deployedShaSource: string | null;
  linesRead: number | null;
  groupsFound: number | null;
  stitchingFailures: number | null;
  redactionCounts: Record<string, number>;
  errorCode: string | null;
  errorMessage: string | null;
  createdAt: string;
  startedAt: string | null;
  completedAt: string | null;
}

export interface JobEvent {
  id: number;
  stage: string;
  message: string;
  at: string;
}

export interface JobDetail {
  job: JobView;
  events: JobEvent[];
}

export type Severity = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW';
export type IncidentStatus = 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED' | 'IGNORED' | 'SUPPRESSED';

export interface IncidentSummary {
  id: string;
  environment: string;
  fingerprint: string;
  title: string;
  level: string;
  severity: Severity;
  status: IncidentStatus;
  category: string;
  exceptionType: string | null;
  logger: string | null;
  appFrame: string | null;
  endpoint: string | null;
  firstSeen: string;
  lastSeen: string;
  occurrenceCount: number;
  /** Only present when the list was filtered by job. */
  jobOccurrenceCount: number | null;
}

export interface Page<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
}

export interface OccurrenceView {
  id: string;
  jobId: string;
  occurredAt: string;
  traceId: string | null;
  excerpt: string;
  stack: string[];
  callPath: string[];
  evidenceId: string | null;
}

export interface HistoryEntry {
  id: number;
  fromStatus: string | null;
  toStatus: string;
  reason: string | null;
  actor: string;
  at: string;
}

export interface FixView {
  description: string;
  priority: string;
  rationale: string | null;
}

export interface EvidenceRef {
  id: string;
  line?: number;
  note?: string;
}

export interface RootCause {
  description: string;
  confidence: 'HIGH' | 'MEDIUM' | 'LOW' | 'INSUFFICIENT_EVIDENCE';
  confidenceRationale?: string;
  evidence?: EvidenceRef[];
}

export interface FindingView {
  id: string;
  jobId: string;
  summary: string;
  suggestedSeverity: Severity | null;
  category: string | null;
  confidence: string;
  rootCause: RootCause;
  payload: { testCases?: string[] };
  createdAt: string;
  fixes: FixView[];
}

export interface JobStat {
  jobId: string;
  occurrenceCount: number;
  firstSeen: string;
  lastSeen: string;
}

export interface IncidentDetail {
  incident: IncidentSummary;
  occurrences: OccurrenceView[];
  history: HistoryEntry[];
  findings: FindingView[];
  jobs: JobStat[];
}

export interface RunnerView {
  id: string;
  name: string;
  keyPrefix: string;
  revokedAt: string | null;
  lastSeenAt: string | null;
  version: string | null;
  hostname: string | null;
  createdAt: string;
}

export interface CreatedRunner {
  runner: RunnerView;
  /** Shown once; the backend keeps only a hash. */
  apiKey: string;
}

export interface UserSummary {
  id: string;
  email: string;
  role: Role;
  enabled: boolean;
  mustChangePassword: boolean;
  lastLoginAt: string | null;
  createdAt: string;
}

export interface UserWithPassword {
  user: UserSummary;
  /** Shown once to the administrator; the backend keeps only a hash. */
  password: string;
}

export const ACTIVE_JOB_STATUSES: JobStatus[] = ['PENDING', 'CLAIMED', 'COLLECTING', 'ANALYSING'];

export function isActive(status: JobStatus): boolean {
  return ACTIVE_JOB_STATUSES.includes(status);
}
