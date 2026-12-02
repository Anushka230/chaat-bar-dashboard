export type Channel = 'Counter' | 'Dine-in' | 'Carry-out';
export const TYPES: Channel[] = ['Counter', 'Dine-in', 'Carry-out'];
export const DOW = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
export const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
export const PAL = ['#e8590c', '#2f7d5b', '#3b82c4', '#d9a400', '#8e5bd0', '#d6336c', '#12a5a0'];

export interface Day {
  n: number; net: number; tax: number; gross: number; disc: number; tip: number;
  cash: number; card: number; oth: number; cx?: number; open?: number;
  t: Record<Channel, [number, number]>;
}
export interface Dataset {
  meta: { business: string; source: string; first: string; last: string; tax_rates: Record<string, number>; rows: Record<string, number> };
  daily: Record<string, Day>;
  hourly: [string, number, number, number][];
  items: [string, string][];
  isales: [string, number, number, number][];
  pairs: [string, string, number][];
  basket: { avg_items: number; dist: Record<string, number> };
  voids: { cancelled: number; reasons: Record<string, number>; void_lines: number; void_line_value: number };
  menu: { name: string; cat: string; price: number; hot: boolean; off: boolean }[];
  sources?: { workbookOrders: number; posOrders: number; documents: number };
  docs?: Doc[];
  imports?: ImportEvent[];
}
export interface Doc { id: string; filename: string; uploadedAt: string; vendor: string; number: string; date: string; subtotal: number; tax: number; total: number; confidence: 'high' | 'medium' | 'low'; lines: { desc: string; qty: number; amount: number }[]; preview: string }
export interface ImportEvent { at: string; kind: string; name: string; status: string; message: string }
export interface Roll { n: number; net: number; tax: number; gross: number; disc: number; tip: number; cash: number; card: number; oth: number; cx: number; open: number; days: number; t: Record<Channel, [number, number]> }
export interface Bucket { k: string; a: Roll; has: number }
export interface ItemRow { i: number; name: string; cat: string; qty: number; rev: number; cum?: number; abc?: string }

/* ---------- dates (UTC, ISO strings) ---------- */
export const pd = (s: string) => { const [y, m, d] = s.split('-').map(Number); return new Date(Date.UTC(y, m - 1, d)); };
export const fd = (d: Date) => d.toISOString().slice(0, 10);
export const addDays = (s: string, n: number) => fd(new Date(pd(s).getTime() + n * 864e5));
export const diffDays = (a: string, b: string) => Math.round((pd(b).getTime() - pd(a).getTime()) / 864e5);
export const nice = (s: string) => { const d = pd(s); return `${MONTHS[d.getUTCMonth()]} ${d.getUTCDate()}, ${d.getUTCFullYear()}`; };
export const dowOf = (s: string) => (pd(s).getUTCDay() + 6) % 7;
export const inRange = (s: string, f: string, t: string) => s >= f && s <= t;
export const hLabel = (h: number) => h === 0 ? '12a' : h < 12 ? h + 'a' : h === 12 ? '12p' : (h - 12) + 'p';

/* ---------- formatting ---------- */
export const money = (v: number, d = 0) => (v < 0 ? '-' : '') + '$' + Math.abs(v).toLocaleString('en-US', { minimumFractionDigits: d, maximumFractionDigits: d });
export const money2 = (v: number) => money(v, 2);
export const num = (v: number) => Math.round(v).toLocaleString('en-US');
export const pct = (v: number, d = 1) => (v * 100).toFixed(d) + '%';
export const compact = (v: number) => Math.abs(v) >= 1000 ? '$' + (v / 1000).toFixed(Math.abs(v) >= 10000 ? 0 : 1) + 'k' : '$' + Math.round(v);

/* ---------- aggregation ---------- */
export const zero = (): Roll => ({ n: 0, net: 0, tax: 0, gross: 0, disc: 0, tip: 0, cash: 0, card: 0, oth: 0, cx: 0, open: 0, days: 0, t: { Counter: [0, 0], 'Dine-in': [0, 0], 'Carry-out': [0, 0] } });
const NUM_KEYS = ['n', 'net', 'tax', 'gross', 'disc', 'tip', 'cash', 'card', 'oth', 'cx', 'open'] as const;
export function addDay(a: Roll, d: Day): Roll {
  for (const k of NUM_KEYS) a[k] += (d as any)[k] || 0;
  for (const t of TYPES) { a.t[t][0] += d.t[t][0]; a.t[t][1] += d.t[t][1]; }
  if (d.n > 0) a.days++;
  return a;
}
export const sortedDays = (ds: Dataset) => Object.keys(ds.daily).sort();
export function rollup(ds: Dataset, f: string, t: string): Roll {
  const a = zero();
  for (const k in ds.daily) if (inRange(k, f, t)) addDay(a, ds.daily[k]);
  return a;
}
export const aov = (a: Roll) => a.n ? a.gross / a.n : 0;
export const cancelRate = (a: Roll) => (a.n + a.cx) ? a.cx / (a.n + a.cx) : 0;

export type Gran = 'day' | 'week' | 'month';
const weekStart = (s: string) => addDays(s, -dowOf(s));
const bucketKey = (s: string, g: Gran) => g === 'day' ? s : g === 'week' ? weekStart(s) : s.slice(0, 7);
export function bucketLabel(k: string, g: Gran) {
  if (g === 'month') { const [y, m] = k.split('-'); return `${MONTHS[+m - 1]} ’${y.slice(2)}`; }
  const d = pd(k); return `${MONTHS[d.getUTCMonth()]} ${d.getUTCDate()}`;
}
/** Continuous buckets. `has` is the number of recorded days; buckets with has===0 are data gaps (rendered as null, not 0). */
export function series(ds: Dataset, f: string, t: string, g: Gran): Bucket[] {
  const map = new Map<string, Bucket>(); const keys: string[] = [];
  for (let d = f; d <= t; d = addDays(d, 1)) { const k = bucketKey(d, g); if (!map.has(k)) { map.set(k, { k, a: zero(), has: 0 }); keys.push(k); } }
  for (const d in ds.daily) if (inRange(d, f, t)) { const b = map.get(bucketKey(d, g))!; addDay(b.a, ds.daily[d]); b.has++; }
  return keys.map(k => map.get(k)!);
}
export function itemAgg(ds: Dataset, f: string, t: string): ItemRow[] {
  const m = new Map<number, ItemRow>();
  for (const [d, i, q, r] of ds.isales) if (inRange(d, f, t)) {
    const o = m.get(i) ?? { i, name: ds.items[i][0], cat: ds.items[i][1], qty: 0, rev: 0 };
    o.qty += q; o.rev += r; m.set(i, o);
  }
  return [...m.values()];
}
export function hourAgg(ds: Dataset, f: string, t: string) {
  const grid = Array.from({ length: 7 }, () => Array(24).fill(0) as number[]), tot = Array(24).fill(0) as number[], rev = Array(24).fill(0) as number[];
  for (const [d, h, n, g] of ds.hourly) if (inRange(d, f, t)) { grid[dowOf(d)][h] += n; tot[h] += n; rev[h] += g; }
  return { grid, tot, rev };
}
export function dataGaps(ds: Dataset): [string, string][] {
  const out: [string, string][] = []; let run: [string, string] | null = null;
  const first = ds.meta.first, last = ds.meta.last;
  for (let d = first; d <= last; d = addDays(d, 1)) {
    if (!ds.daily[d]) { if (!run) run = [d, d]; else run[1] = d; }
    else if (run) { if (diffDays(run[0], run[1]) >= 13) out.push(run); run = null; }
  }
  return out;
}
