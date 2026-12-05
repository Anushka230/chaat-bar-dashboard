import { Component, computed, inject } from '@angular/core';
import { ChartComponent } from '../shared/chart.component';
import { KpiComponent } from '../shared/ui';
import { Store } from '../core/store';
import { DOW, PAL, dowOf, hourAgg, inRange, money, pct } from '../core/analytics';
import { donut, xClean, y2, yMoney } from '../shared/charts';

const FULL = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
/** 17 -> "5 PM" */
const clock = (h: number) => (h % 12 || 12) + (h < 12 ? ' AM' : ' PM');
const PARTS: [string, number, number][] = [['Lunch 11–4', 11, 16], ['Early eve 4–7', 16, 19], ['Dinner 7–9', 19, 21], ['Late 9+', 21, 24]];

@Component({
  selector: 'app-hours', imports: [ChartComponent, KpiComponent],
  template: `<div class="grid">
    <div class="c3"><app-kpi label="Busiest time slot" [value]="peakSlotLabel()" [note]="peakSlotNote()" /></div>
    <div class="c3"><app-kpi label="Busiest weekday" [value]="busyDayLabel()" [note]="busyDayNote()" /></div>
    <div class="c3"><app-kpi label="Busiest hour overall" [value]="peakHourLabel()" [note]="peakHourNote()" /></div>
    <div class="c3"><app-kpi label="Evening rush (5–9 PM)" [value]="eveShare()" note="of revenue in the selected period" /></div>

    <div class="card c12">
      <div class="head"><div><h3>When you are busiest</h3><div class="sub">Average orders per trading day, by weekday and hour · based on {{ tdays() }} trading days</div></div>
        <div class="legend-bar" aria-hidden="true"><span>Quiet</span><i [style.background]="gradient()"></i><span>Busy · {{ max().toFixed(0) }} orders</span></div></div>
      <div class="heatwrap"><div class="heat" role="table" aria-label="Average orders per trading day by weekday and hour" [style.grid-template-columns]="'74px repeat(' + hs.length + ',minmax(44px,1fr)) 64px'">
        <div class="h"></div>@for (x of hs; track x) { <div class="h">{{ clock(x) }}</div> }<div class="h tot">Day total</div>
        @for (name of dow; track name; let d = $index) {
          <div class="h day" [title]="full[d] + ': ' + dcount()[d] + ' trading days'">{{ name }}<small>{{ dcount()[d] }} days</small></div>
          @for (hr of hs; track hr) {
            <div class="cell" [class.peak]="isPeak(d, hr)" [class.dark]="level(avg(d, hr)) > .55" [style.background]="color(avg(d, hr))"
                 [attr.aria-label]="full[d] + ' ' + clock(hr) + ': ' + avg(d, hr).toFixed(1) + ' orders per trading day'" [title]="full[d] + ' ' + clock(hr) + ' · ' + avg(d, hr).toFixed(1) + ' orders per trading day'">{{ cellText(avg(d, hr)) }}</div> }
          <div class="cell tot">{{ dayTotal(d) ? dayTotal(d).toFixed(0) : '–' }}</div>
        }
        <div class="h day">All days</div>
        @for (hr of hs; track hr) { <div class="cell tot">{{ hourAvg(hr) ? hourAvg(hr).toFixed(1) : '–' }}</div> }<div class="cell tot"></div>
      </div></div>
    </div>

    <div class="card c8"><h3>Orders &amp; revenue by hour</h3><div class="sub">Bars show revenue, the line shows orders · selected period</div><div class="chart tall"><app-chart [config]="curveCfg()" /></div></div>
    <div class="card c4"><h3>Day-part split</h3><div class="sub">Share of revenue by part of the day</div><div class="chart tall"><app-chart [config]="partsCfg()" /></div></div>

    <div class="card c12"><h3>What this means for scheduling</h3><div class="sub">Worked out from the hours above</div>
      <ul class="insights">@for (i of insights(); track i) { <li><em>{{ i.e }}</em><span [innerHTML]="i.t"></span></li> }</ul></div>
  </div>`,
  styles: [`
    .head{display:flex;justify-content:space-between;align-items:flex-start;gap:12px;flex-wrap:wrap}
    .legend-bar{display:flex;align-items:center;gap:8px;font-size:11.5px;color:var(--mut)}.legend-bar i{display:block;width:120px;height:10px;border-radius:5px;border:1px solid var(--line)}
    .heatwrap{overflow-x:auto;padding-bottom:4px}.heat{min-width:780px}
    .heat .h{font-size:11.5px;font-weight:500;padding:6px 0}.heat .h.day{text-align:left;color:var(--ink);font-weight:600;display:flex;flex-direction:column;justify-content:center;line-height:1.15;padding-left:2px}
    .heat .h.day small{font-weight:400;color:var(--mut);font-size:10px}.heat .h.tot{color:var(--ink)}
    .heat .cell{font-size:12px;font-weight:500;color:var(--ink);min-height:34px;display:flex;align-items:center;justify-content:center}
    .heat .cell.dark{color:#fff}.heat .cell.tot{background:var(--bg);font-weight:600;color:var(--ink)}
    .heat .cell.peak{box-shadow:inset 0 0 0 2px var(--ink);font-weight:700}
  `]
})
export class Hours {
  s = inject(Store); dow = DOW; full = FULL; clock = clock;
  hs = [11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23];
  private h = computed(() => hourAgg(this.s.ds()!, this.s.from(), this.s.to()));
  dcount = computed(() => { const ds = this.s.ds()!, c = Array(7).fill(0); for (const d in ds.daily) if (inRange(d, this.s.from(), this.s.to()) && ds.daily[d].n) c[dowOf(d)]++; return c as number[]; });
  tdays = computed(() => this.dcount().reduce((a, b) => a + b, 0));
  avg = (d: number, hr: number) => this.dcount()[d] ? this.h().grid[d][hr] / this.dcount()[d] : 0;
  hourAvg = (hr: number) => this.tdays() ? this.h().tot[hr] / this.tdays() : 0;
  dayTotal = (d: number) => this.hs.reduce((s, hr) => s + this.avg(d, hr), 0);
  max = computed(() => { let m = 0; for (let d = 0; d < 7; d++) for (const hr of this.hs) m = Math.max(m, this.avg(d, hr)); return m; });
  level = (x: number) => this.max() ? x / this.max() : 0;
  color = (x: number) => `rgba(232,89,12,${(x < .05 ? .05 : .1 + this.level(x) * .9).toFixed(2)})`;
  gradient = computed(() => `linear-gradient(90deg, rgba(232,89,12,.08), rgba(232,89,12,1))`);
  cellText = (x: number) => x >= 0.5 ? x.toFixed(0) : x > 0 ? '<1' : '–';
  private slots = computed(() => { const o: { d: number; hr: number; v: number }[] = []; for (let d = 0; d < 7; d++) for (const hr of this.hs) o.push({ d, hr, v: this.avg(d, hr) }); return o.sort((a, b) => b.v - a.v); });
  isPeak = (d: number, hr: number) => { const p = this.slots()[0]; return !!p && p.v > 0 && p.d === d && p.hr === hr; };

  peakSlotLabel = computed(() => { const p = this.slots()[0]; return p && p.v > 0 ? `${DOW[p.d]} ${clock(p.hr)}` : '–'; });
  peakSlotNote = computed(() => { const p = this.slots()[0]; return p && p.v > 0 ? `${p.v.toFixed(1)} orders per trading day` : 'no orders in this period'; });
  private dayRank = computed(() => [0, 1, 2, 3, 4, 5, 6].filter(d => this.dcount()[d]).map(d => ({ d, v: this.dayTotal(d) })).sort((a, b) => b.v - a.v));
  busyDayLabel = computed(() => { const b = this.dayRank()[0]; return b ? FULL[b.d] : '–'; });
  busyDayNote = computed(() => { const b = this.dayRank()[0]; return b ? `${b.v.toFixed(0)} orders per trading day` : ''; });
  private peakHour = computed(() => this.hs.reduce((b, hr) => this.h().tot[hr] > this.h().tot[b] ? hr : b, this.hs[0]));
  peakHourLabel = computed(() => this.h().tot[this.peakHour()] ? clock(this.peakHour()) : '–');
  peakHourNote = computed(() => this.h().tot[this.peakHour()] ? `${this.hourAvg(this.peakHour()).toFixed(1)} orders per trading day, ${money(this.h().rev[this.peakHour()])} in total` : '');
  private totalRev = computed(() => this.hs.reduce((s, hr) => s + this.h().rev[hr], 0));
  eveShare = computed(() => this.totalRev() ? pct(this.h().rev.slice(17, 21).reduce((a, b) => a + b, 0) / this.totalRev(), 0) : '–');

  insights = computed(() => {
    const out: { e: string; t: string }[] = [], top = this.slots().filter(x => x.v > 0).slice(0, 3), rank = this.dayRank();
    if (!top.length) return [{ e: 'ℹ️', t: 'There are no orders in this period yet.' }];
    out.push({ e: '🔥', t: `<b>${top.map(x => `${FULL[x.d]} ${clock(x.hr)}`).join(', ')}</b> are your three busiest slots (${top.map(x => x.v.toFixed(0)).join(', ')} orders per trading day). Have full staff and prep ready.` });
    const maxDays = Math.max(...this.dcount()), rare = [0, 1, 2, 3, 4, 5, 6].filter(d => maxDays && this.dcount()[d] < maxDays * .5);
    const common = rank.filter(r => !rare.includes(r.d));
    const wk = this.dayTotal(4) + this.dayTotal(5) + this.dayTotal(6), all = [0, 1, 2, 3, 4, 5, 6].reduce((s, d) => s + this.dayTotal(d), 0);
    if (all) out.push({ e: '📅', t: `<b>Friday to Sunday</b> bring ${pct(wk / all, 0)} of orders per trading day${common.length > 1 ? `; <b>${FULL[common[common.length - 1].d]}</b> is the quietest regular day (${common[common.length - 1].v.toFixed(0)} orders)` : ''}.` });
    if (rare.length) out.push({ e: '🚪', t: `<b>${rare.map(d => FULL[d]).join(' and ')}</b> ${rare.length > 1 ? 'were' : 'was'} open on only ${rare.map(d => this.dcount()[d]).join(' and ')} day${rare.length > 1 || this.dcount()[rare[0]] !== 1 ? 's' : ''} in this period, so ${rare.length > 1 ? 'their averages are' : 'its average is'} based on very little data.` });
    const lunch = PARTS[0], lr = this.h().rev.slice(lunch[1], lunch[2]).reduce((a, b) => a + b, 0), tot = this.totalRev();
    if (tot) out.push({ e: '🍽️', t: `<b>Lunch (11 AM–4 PM)</b> brings ${pct(lr / tot, 0)} of revenue, against ${pct(this.h().rev.slice(17, 21).reduce((a, b) => a + b, 0) / tot, 0)} for the 5–9 PM rush. A lunch offer could lift the quieter weekday afternoons.` });
    return out;
  });

  curveCfg = computed<any>(() => { const h = this.h(); return { data: { labels: this.hs.map(clock), datasets: [
    { type: 'bar', label: 'Revenue', data: this.hs.map(x => h.rev[x]), backgroundColor: PAL[0] + '99', borderRadius: 5, yAxisID: 'y' },
    { type: 'line', label: 'Orders', data: this.hs.map(x => h.tot[x]), borderColor: PAL[2], tension: .4, pointRadius: 3, borderWidth: 2.4, yAxisID: 'y1' }] },
    options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { position: 'bottom' } }, scales: { x: xClean(), y: yMoney(), y1: y2() } } }; });
  partsCfg = computed(() => { const h = this.h(), vals = PARTS.map(([, a, b]) => h.rev.slice(a, b).reduce((x, y) => x + y, 0)), t = vals.reduce((a, b) => a + b, 0) || 1;
    return donut(PARTS.map((p, i) => `${p[0]} · ${pct(vals[i] / t, 0)}`), vals, [PAL[3], PAL[0], PAL[5], PAL[4]]); });
}
