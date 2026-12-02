import { HttpClient } from '@angular/common/http';
import { Injectable, effect, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { Dataset } from './analytics';
import { Api } from './api';
import { Auth } from './auth';
import { Store } from './store';
import { Toasts } from '../shared/toast';

interface AppConfig { apiBase?: string }

/**
 * Loads the dashboard from the API (computed from the database on every request) and keeps it fresh: a Server-Sent Events
 * stream tells the browser when an import, upload or POS order changes the numbers, and the dashboard refetches by itself.
 * There is deliberately no bundled copy of any data.
 */
@Injectable({ providedIn: 'root' })
export class DataService {
  private http = inject(HttpClient); private store = inject(Store); private auth = inject(Auth); private api = inject(Api); private toasts = inject(Toasts);
  private abort?: AbortController; private reloadTimer?: ReturnType<typeof setTimeout>; private retry = 0;

  constructor() {
    effect(() => { if (this.auth.loggedIn()) { void this.reload(); this.connect(); } else this.disconnect(); });
    document.addEventListener('visibilitychange', () => { if (!document.hidden && this.auth.loggedIn()) void this.reload(); });
  }

  /** Runs before the app starts: runtime config (apiBase) only; data loads once the owner is signed in. */
  async init(): Promise<void> {
    try { const cfg = await firstValueFrom(this.http.get<AppConfig>('config.json')); this.store.apiBase.set((cfg.apiBase ?? '').replace(/\/$/, '')); } catch { /* same origin */ }
  }

  async reload(): Promise<void> {
    try { this.store.load(await this.api.get<Dataset>('/api/dashboard')); }
    catch (e) { this.store.loading.set(false); this.store.loadError.set(Api.message(e, 'Could not load the dashboard.')); }
  }

  private scheduleReload() { clearTimeout(this.reloadTimer); this.reloadTimer = setTimeout(() => { void this.reload(); this.store.dataTick.update(n => n + 1); }, 600); }

  private disconnect() { this.abort?.abort(); this.abort = undefined; this.store.live.set(false); }

  /** fetch()-based SSE reader (EventSource cannot send the Authorization header). Reconnects with back-off. */
  private connect() {
    if (this.abort) return;
    const ctl = this.abort = new AbortController();
    void (async () => {
      while (!ctl.signal.aborted) {
        try {
          const res = await fetch(this.api.endpoint('/api/events'), { headers: { Authorization: `Bearer ${this.auth.token()}`, Accept: 'text/event-stream' }, signal: ctl.signal });
          if (res.status === 401) { this.auth.logout(); return; }
          if (!res.ok || !res.body) throw new Error('stream unavailable');
          this.store.live.set(true); this.retry = 0;
          const reader = res.body.pipeThrough(new TextDecoderStream()).getReader(); let buf = '';
          for (;;) {
            const { value, done } = await reader.read(); if (done) break;
            buf += value; let i: number;
            while ((i = buf.indexOf('\n\n')) >= 0) { this.handle(buf.slice(0, i)); buf = buf.slice(i + 2); }
          }
        } catch { /* fall through to reconnect */ }
        this.store.live.set(false);
        if (ctl.signal.aborted) return;
        await new Promise(r => setTimeout(r, Math.min(30000, 1500 * 2 ** Math.min(this.retry++, 5))));
      }
    })();
  }

  private handle(block: string) {
    const ev = /^event:\s*(.+)$/m.exec(block)?.[1];
    if (ev === 'data-changed') { this.scheduleReload(); this.toasts.info('Dashboard updated with new data'); }
    else if (ev === 'upload-updated') this.store.uploadsTick.update(n => n + 1);
    else if (ev === 'invoices-changed') this.store.invoicesTick.update(n => n + 1);
  }
}
