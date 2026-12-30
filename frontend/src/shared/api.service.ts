import { Injectable } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';

export interface CohortPatient {
  id: string;
  patientId: string;
  hisPid?: string;
  mrn?: string;
  name?: string;
  gender?: string;
  bed?: string;
  dept?: string;
  icuAdmissionTime?: string;
  icuDischargeTime?: string;
  cohortSource?: string;
  enrolledAt?: string;
  status?: string;
  sepsisIcdCodes?: string[];
  demographics?: Record<string, unknown>;
}

export interface LabPoint {
  id: string;
  itemCode?: string;
  itemName?: string;
  result?: string;
  value?: number | null;
  unit?: string;
  flag?: string;
  eventTime?: string;
  sourceCollection?: string;
  sourceId?: string;
}

export interface AbxRecord {
  id: string;
  drugName?: string;
  drugCode?: string;
  dose?: number;
  unit?: string;
  startTime?: string;
  grade?: string;
  matchMethod?: string;
  hoursFromT0?: number | null;
  status?: string;
  sourceCollection?: string;
  sourceId?: string;
}

export interface SepsisEpisode {
  id: string;
  t0?: string;
  confirmationStatus?: string;
  septicShock?: boolean;
  qsofa?: number;
  sofa?: number;
  peakLactate?: number;
  source?: string;
}

export interface BundleRecord {
  id: string;
  window?: string;
  state?: string;
  deadline?: string;
  items?: Record<string, { code: string; name: string; result: boolean | null; time?: string; detail?: string }>;
  failReasons?: string[];
}

export interface OutcomeRecord {
  id: string;
  icuLosHours?: number;
  hospitalLosHours?: number;
  dischargeType?: string;
  icuDeath?: boolean;
  hospitalDeath?: boolean;
}

@Injectable({ providedIn: 'root' })
export class ApiService {
  private base = '/api';

  constructor(private http: HttpClient) {}

  cohortStats(): Observable<Record<string, number>> {
    return this.http.get<Record<string, number>>(`${this.base}/cohort/stats`);
  }

  cohortDepartments(): Observable<string[]> {
    return this.http.get<string[]>(`${this.base}/cohort/departments`);
  }

  cohortList(keyword?: string, source?: string, page = 0, size = 20, departments?: string[]): Observable<{
    total: number; page: number; size: number; items: CohortPatient[];
  }> {
    let params = new HttpParams().set('page', page).set('size', size);
    if (keyword) params = params.set('keyword', keyword);
    if (source) params = params.set('source', source);
    for (const department of departments || []) params = params.append('departments', department);
    return this.http.get<{ total: number; page: number; size: number; items: CohortPatient[] }>(
      `${this.base}/cohort`, { params });
  }

  etlStats(): Observable<Record<string, number>> {
    return this.http.get<Record<string, number>>(`${this.base}/etl/stats`);
  }

  runEtl(): Observable<{
    cohort: { patients: number; icdChannel: number };
    details: { patients: number; episodes: number; labPatients: number; abxPatients: number; outcomes: number };
  }> {
    return this.http.post<{
      cohort: { patients: number; icdChannel: number };
      details: { patients: number; episodes: number; labPatients: number; abxPatients: number; outcomes: number };
    }>(`${this.base}/etl/run`, {});
  }

  patientSummary(id: string): Observable<Record<string, unknown>> {
    return this.http.get<Record<string, unknown>>(`${this.base}/patients/${id}/summary`);
  }

  labs(patientId: string): Observable<LabPoint[]> {
    return this.http.get<LabPoint[]>(`${this.base}/patients/${patientId}/labs`);
  }

  abx(patientId: string): Observable<AbxRecord[]> {
    return this.http.get<AbxRecord[]>(`${this.base}/patients/${patientId}/abx`);
  }

  bundles(patientId: string): Observable<BundleRecord[]> {
    return this.http.get<BundleRecord[]>(`${this.base}/patients/${patientId}/bundle`);
  }

  episodes(patientId: string): Observable<SepsisEpisode[]> {
    return this.http.get<SepsisEpisode[]>(`${this.base}/patients/${patientId}/episodes`);
  }

  outcomes(patientId: string): Observable<OutcomeRecord[]> {
    return this.http.get<OutcomeRecord[]>(`${this.base}/patients/${patientId}/outcome`);
  }
}
