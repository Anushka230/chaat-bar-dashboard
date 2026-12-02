import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { Dataset, Doc } from './analytics';
import { Store } from './store';

interface AppConfig { apiBase?: string }
export interface ServerStatus { ready: boolean; summary: string; posOrders: number; documents: number; uploadsEnabled: boolean; webhookEnabled: boolean }
export interface UploadResult { kind: 'workbook' | 'pdf'; name: string; message?: string; document?: Doc }

/**
 * Loads the dataset from the Spring Boot API (apiBase from /config.json, editable without a rebuild).
 * If the API is unreachable, falls back to the bundled snapshot (/dataset.json) that the backend exported,
 * so the deployed site keeps working (read-only).
 */
@Injectable({ providedIn: 'root' })
export class DataService {
  private http = inject(HttpClient);
  private store = inject(Store);
  error = '';

  async init(): Promise<void> {
    try {
      const cfg = await firstValueFrom(this.http.get<AppConfig>('config.json'));
      this.store.apiBase.set((cfg.apiBase ?? '').replace(/\/$/, ''));
    } catch { /* optional */ }
    await this.reload();
  }

  async reload(): Promise<void> {
    try {
      this.store.load(await firstValueFrom(this.http.get<Dataset>(`${this.store.apiBase()}/api/dataset`)), 'api');
    } catch {
      try { this.store.load(await firstValueFrom(this.http.get<Dataset>('dataset.json')), 'snapshot'); }
      catch { this.error = 'Could not load dashboard data.'; }
    }
  }

  status() { return firstValueFrom(this.http.get<ServerStatus>(`${this.store.apiBase()}/api/status`)); }

  /** Upload an .xlsx workbook or a .pdf invoice. Errors carry the server's message. */
  async upload(file: File, adminKey: string): Promise<UploadResult> {
    const body = new FormData(); body.append('file', file);
    try {
      const r = await firstValueFrom(this.http.post<UploadResult>(`${this.store.apiBase()}/api/uploads`, body, { headers: { 'X-Admin-Key': adminKey } }));
      await this.reload();
      return r;
    } catch (e: any) { throw new Error(this.message(e)); }
  }

  async deleteDocument(id: string, adminKey: string) {
    try { await firstValueFrom(this.http.delete(`${this.store.apiBase()}/api/documents/${id}`, { headers: { 'X-Admin-Key': adminKey } })); await this.reload(); }
    catch (e: any) { throw new Error(this.message(e)); }
  }

  private message(e: any): string {
    if (e?.status === 0) return 'Cannot reach the API. Is it deployed and is apiBase set?';
    if (e?.status === 401) return 'Wrong admin key.';
    if (e?.status === 403) return 'Uploads are disabled on the server (ADMIN_KEY is not set).';
    if (e?.status === 413) return 'File is too large (limit 40 MB).';
    return e?.error?.message || e?.error?.detail || 'Upload failed.';
  }
}
