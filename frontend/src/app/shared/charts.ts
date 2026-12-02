import { ChartConfiguration } from 'chart.js';
import { Bucket, Dataset, Gran, ItemRow, PAL, bucketLabel, compact, money, money2, num, pct } from '../core/analytics';
import { grad } from './chart.component';

const cssVar = (n: string) => getComputedStyle(document.documentElement).getPropertyValue(n).trim();
export const yMoney = (): any => ({ ticks: { callback: (v: number) => compact(v) }, grid: { color: cssVar('--line') }, border: { display: false }, beginAtZero: true });
export const yNum = (extra: any = {}): any => ({ ...yMoney(), ticks: { callback: (v: number) => num(v) }, ...extra });
export const xClean = (extra: any = {}): any => ({ grid: { display: false }, border: { display: false }, ...extra });
export const y2 = (cb: (v: number) => string = num): any => ({ position: 'right', grid: { display: false }, border: { display: false }, beginAtZero: true, ticks: { callback: cb } });
export const tipMoney: any = { callbacks: { label: (c: any) => ` ${c.dataset.label}: ${money2(c.parsed.y ?? c.parsed)}` } };
const MAXTICKS = { maxTicksLimit: 12, maxRotation: 0 };
export const labels = (s: Bucket[], g: Gran) => s.map(b => bucketLabel(b.k, g));

export function donut(lbls: string[], data: number[], colors: string[] = PAL, fmt: (v: number, d?: number) => string = money): ChartConfiguration {
  return {
    type: 'doughnut',
    data: { labels: lbls, datasets: [{ data, backgroundColor: colors, borderWidth: 2, borderColor: cssVar('--card'), hoverOffset: 6 }] },
    options: <any>{ cutout: '64%', plugins: { legend: { position: 'right' }, tooltip: { callbacks: { label: (c: any) => { const t = c.dataset.data.reduce((a: number, b: number) => a + b, 0); return ` ${c.label}: ${fmt(c.parsed, 2)} (${pct(c.parsed / t)})`; } } } } }
  };
}

export function topItems(items: ItemRow[], n: number, metric: 'rev' | 'qty'): ChartConfiguration {
  const it = [...items].sort((a, b) => b[metric] - a[metric]).slice(0, n);
  return {
    type: 'bar',
    data: { labels: it.map(x => x.name), datasets: [{ label: metric === 'rev' ? 'Revenue' : 'Units sold', data: it.map(x => x[metric]), backgroundColor: PAL[0], borderRadius: 5, barThickness: n > 10 ? 14 : 20 }] },
    options: { indexAxis: 'y', plugins: { legend: { display: false }, tooltip: { callbacks: { label: (c: any) => metric === 'rev' ? ' ' + money2(c.parsed.x) : ' ' + num(c.parsed.x) + ' units' } } },
      scales: { x: { ...yMoney(), ticks: { callback: (v: any) => metric === 'rev' ? compact(v) : num(v) } }, y: { grid: { display: false }, border: { display: false } } } as any }
  };
}

export function categories(items: ItemRow[]): ChartConfiguration {
  const m: Record<string, number> = {}; for (const x of items) m[x.cat] = (m[x.cat] || 0) + x.rev;
  const e = Object.entries(m).sort((a, b) => b[1] - a[1]);
  return donut(e.map(x => x[0]), e.map(x => x[1]), [...PAL, '#868e96']);
}

/** Revenue/orders area curve with a moving-average overlay. Gaps (no records) are null, not zero. */
export function trend(s: Bucket[], g: Gran): ChartConfiguration {
  const vals = s.map(b => b.has ? b.a.gross : null), win = g === 'day' ? 7 : 4;
  const ma = vals.map((_, i) => { const w = vals.slice(Math.max(0, i - win + 1), i + 1).filter((x): x is number => x !== null); return vals[i] === null || !w.length ? null : w.reduce((a, b) => a + b, 0) / w.length; });
  return {
    type: 'line',
    data: { labels: labels(s, g), datasets: [
      { label: 'Total collected', data: vals, borderColor: PAL[0], borderWidth: 2.2, tension: .35, pointRadius: g === 'day' ? 0 : 2.5, pointHoverRadius: 5, fill: true, backgroundColor: (c: any) => grad(c.chart.ctx, PAL[0], 340), spanGaps: false },
      { label: (g === 'day' ? '7-day' : '4-period') + ' average', data: ma, borderColor: PAL[1], borderWidth: 2, borderDash: [6, 4], tension: .4, pointRadius: 0, spanGaps: false }] },
    options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { position: 'bottom' }, tooltip: tipMoney }, scales: { x: xClean({ ticks: MAXTICKS }), y: yMoney() } }
  };
}

export function sparkline(data: number[], color: string): ChartConfiguration {
  return { type: 'line', data: { labels: data.map((_, i) => i), datasets: [{ data, borderColor: color, borderWidth: 2, pointRadius: 0, tension: .4, fill: true, backgroundColor: (c: any) => grad(c.chart.ctx, color, 50) }] },
    options: { responsive: true, plugins: { legend: { display: false }, tooltip: { enabled: false } }, scales: { x: { display: false }, y: { display: false } }, events: [] } };
}

