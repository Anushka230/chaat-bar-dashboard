import { Injectable, computed, signal } from '@angular/core';
import { Dataset, Gran, addDays, diffDays, rollup } from './analytics';

export type Preset = '30d' | '90d' | '12m' | 'ytd' | 'all' | '';
export const PRESETS: [Preset, string][] = [['30d', '30 days'], ['90d', '90 days'], ['ytd', 'This year'], ['12m', '12 months'], ['all', 'All time']];

/** Global dashboard state: loaded dataset, date range, view options and live-update bookkeeping. */
@Injectable({ providedIn: 'root' })
export class Store {
  readonly ds = signal<Dataset | null>(null);
  /** Base URL of the Spring Boot API ('' = same origin, e.g. behind the nginx proxy). */
  readonly apiBase = signal('');
  readonly from = signal('');
  readonly to = signal('');
  readonly preset = signal<Preset>('all');
  readonly gran = signal<Gran>('week');
  readonly itemMetric = signal<'rev' | 'qty'>('rev');
  readonly theme = signal<'light' | 'dark'>((localStorage.getItem('cb-theme') as 'light' | 'dark') || 'light');

  /** True while the server-sent event stream is connected (the "Live" indicator). */
  readonly live = signal(false);
  /** Bumped on server events so pages that list server data (orders, uploads, invoices) can refetch. */
  readonly dataTick = signal(0);
  readonly uploadsTick = signal(0);
  readonly invoicesTick = signal(0);
  readonly loadError = signal('');
  readonly loading = signal(true);

  readonly isEmpty = computed(() => !!this.ds()?.empty);
  readonly cur = computed(() => { const d = this.ds(); return d && !d.empty ? rollup(d, this.from(), this.to()) : null; });
  readonly prevRange = computed<[string, string]>(() => {
    if (!this.from()) return ['', ''];
    const len = diffDays(this.from(), this.to()) + 1, pt = addDays(this.from(), -1);
    return [addDays(pt, -(len - 1)), pt];
  });
  readonly prev = computed(() => { const d = this.ds(); const [f, t] = this.prevRange(); return d && !d.empty ? rollup(d, f, t) : null; });
  readonly hasSales = computed(() => (this.cur()?.n ?? 0) > 0);

  load(ds: Dataset) {
    // keep a custom date range across live refreshes; presets re-anchor to the newest day
    const keep = this.from() && !this.preset() ? [this.from(), this.to()] : null;
    this.ds.set(ds); this.loading.set(false); this.loadError.set('');
    if (ds.empty) return;
    if (keep) { this.from.set(keep[0]); this.to.set(keep[1]); } else this.applyPreset(this.preset() || 'all');
  }
  applyPreset(p: Preset) {
    const ds = this.ds(); if (!ds || ds.empty) return;
    const first = ds.meta.first, end = ds.meta.last;
    let f = first;
    if (p === '30d') f = addDays(end, -29); else if (p === '90d') f = addDays(end, -89);
    else if (p === '12m') f = addDays(end, -364); else if (p === 'ytd') f = end.slice(0, 4) + '-01-01';
    this.preset.set(p); this.from.set(f < first ? first : f); this.to.set(end);
  }
  setRange(f: string, t: string) { if (!f || !t) return; if (f > t) [f, t] = [t, f]; this.preset.set(''); this.from.set(f); this.to.set(t); }
  toggleTheme() {
    const t = this.theme() === 'dark' ? 'light' : 'dark';
    this.theme.set(t); localStorage.setItem('cb-theme', t);
  }
  reset() { this.ds.set(null); this.live.set(false); this.loading.set(true); }
}
