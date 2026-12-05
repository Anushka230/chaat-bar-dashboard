import { Component, computed, effect, inject, signal } from '@angular/core';
import { ChartComponent } from '../shared/chart.component';
import { KpiComponent, SegComponent } from '../shared/ui';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { PAL, money, money2, pct } from '../core/analytics';
import { donut, tipMoney, xClean, yMoney } from '../shared/charts';

interface Report {
  totals: { orders: number; tipped: number; tips: number; sales: number; net: number; avgPerOrder: number; avgWhenTipped: number; largest: number; tipRateOfNet: number; tippedShare: number };
  note: string;
  byDay: { day: string; orders: number; tipped: number; tips: number; sales: number }[];
  byMonth: { month: string; orders: number; tipped: number; tips: number; sales: number }[];
  byRate: { bucket: string; orders: number }[];
  byMethod: { group: 'card' | 'cash' | 'other'; method: string; payments: number; tipped: number; tips: number; avgWhenTipped: number; tendered: number }[];
}
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** Tip analytics for the selected date range. Tips come from the payments' own tip field and are reported apart from sales. */
@Component({
  selector: 'app-tips', imports: [ChartComponent, KpiComponent, SegComponent],
  template: `
  @if (error()) { <div class="card empty-state"><h3>We couldn't load tip analytics</h3><p class="sub">{{ error() }}</p><button class="btn primary" (click)="load()">Try again</button></div> }
  @else if (r(); as r) {
    <div class="grid">
      <div class="c3"><app-kpi label="Total tips" [value]="m2(r.totals.tips)" [note]="r.totals.tipped + ' of ' + r.totals.orders + ' orders tipped'" /></div>
      <div class="c3"><app-kpi label="Average tip per order" [value]="m2(r.totals.avgPerOrder)" note="across all paid orders" /></div>
      <div class="c3"><app-kpi label="Average tip when tipped" [value]="m2(r.totals.avgWhenTipped)" [note]="'largest ' + m2(r.totals.largest)" /></div>
      <div class="c3"><app-kpi label="Tip rate" [value]="pc(r.totals.tipRateOfNet)" [note]="'of the bill · ' + pc(r.totals.tippedShare, 0) + ' of orders tipped'" /></div>

      <div class="card c12 sales-note"><span class="ico" aria-hidden="true">ⓘ</span><div>Tips are <b>not part of sales</b>. Sales in this period are <b>{{ m2(r.totals.sales) }}</b> (bill + tax of paid orders); the <b>{{ m2(r.totals.tips) }}</b> of tips is reported separately and is never added to revenue.</div></div>

      <div class="card c8"><div class="head"><div><h3>Tips over time</h3><div class="sub">{{ gran() === 'day' ? 'Tips received each day' : 'Tips received each month' }}</div></div>
          <app-seg [options]="granOpts" [value]="gran()" (changed)="granPick.set($any($event))" /></div>
        @if (series().length) { <div class="chart tall"><app-chart [config]="timeCfg()" /></div> } @else { <p class="sub">No paid orders in this date range.</p> }</div>
      <div class="card c4"><h3>By payment method</h3><div class="sub">Share of tips</div>
        @if (r.totals.tips > 0) { <div class="chart tall"><app-chart [config]="methodCfg()" /></div> } @else { <p class="sub">No tips in this date range.</p> }</div>

      <div class="card c7"><h3>Payment-method breakdown</h3><div class="sub">Card and cash tips come from each payment's tip amount</div>
        <div style="overflow:auto"><table><thead><tr><th style="text-align:left">Method</th><th>Payments</th><th>Tipped</th><th>Tips</th><th>Avg when tipped</th><th>Tip rate</th></tr></thead>
          <tbody>@for (x of r.byMethod; track x.group) { <tr><td style="text-align:left"><b>{{ x.method }}</b></td><td>{{ x.payments }}</td><td>{{ x.tipped }}</td><td>{{ m2(x.tips) }}</td><td>{{ x.avgWhenTipped ? m2(x.avgWhenTipped) : '–' }}</td><td>{{ x.tendered > 0 ? pc(x.tips / x.tendered) : '–' }}</td></tr> }
            @empty { <tr><td colspan="6" class="sub" style="text-align:center;padding:18px">No payments in this date range.</td></tr> }
            @if (r.byMethod.length > 1) { <tr class="tot"><td style="text-align:left"><b>All methods</b></td><td>{{ sum(r, 'payments') }}</td><td>{{ sum(r, 'tipped') }}</td><td><b>{{ m2(r.totals.tips) }}</b></td><td>{{ r.totals.avgWhenTipped ? m2(r.totals.avgWhenTipped) : '–' }}</td><td></td></tr> }</tbody></table></div>
        <div class="sub" style="margin-top:8px">Tip rate = tips as a share of the amount paid with that method.@if (noCashTips()) { <br>No cash tips are recorded in this period. Cash tips only appear when the POS (or the online store) records them. }</div></div>
      <div class="card c5"><h3>How generous are tips?</h3><div class="sub">Tipped orders, by tip as a share of the bill · {{ untipped() }} orders had no tip</div>
        @if (r.totals.tipped) { <div class="chart"><app-chart [config]="rateCfg()" /></div> } @else { <p class="sub">No tips in this date range.</p> }</div>
    </div>
  } @else { <div class="card skeleton" style="height:260px"></div> }`,
  styles: [`
    .head{display:flex;justify-content:space-between;align-items:flex-start;gap:8px;flex-wrap:wrap}
    .sales-note{display:flex;gap:10px;align-items:flex-start;background:var(--bg);font-size:13px}.sales-note .ico{color:var(--brand2);font-size:16px}
    tr.tot td{border-top:2px solid var(--line);font-weight:600}
  `]
})
export class Tips {
  private api = inject(Api); private s = inject(Store);
  m2 = money2; pc = pct;
  r = signal<Report | null>(null); error = signal(''); granPick = signal<'day' | 'month' | ''>('');
  granOpts: [string, string][] = [['day', 'Daily'], ['month', 'Monthly']];
  /** Short ranges read best by day, long ones by month, until the owner picks. */
  gran = computed<'day' | 'month'>(() => this.granPick() || ((this.r()?.byDay.length ?? 0) <= 62 ? 'day' : 'month'));
  series = computed(() => { const r = this.r(); if (!r) return []; return this.gran() === 'day' ? r.byDay.map(x => ({ k: x.day, label: `${MONTHS[+x.day.slice(5, 7) - 1]} ${+x.day.slice(8)}`, tips: +x.tips })) : r.byMonth.map(x => ({ k: x.month, label: `${MONTHS[+x.month.slice(5) - 1]} ${x.month.slice(2, 4)}`, tips: +x.tips })); });
  timeCfg = computed<any>(() => { const sr = this.series(); return { type: 'bar', data: { labels: sr.map(x => x.label), datasets: [{ label: 'Tips', data: sr.map(x => x.tips), backgroundColor: PAL[3], borderRadius: 4 }] },
    options: { plugins: { legend: { display: false }, tooltip: tipMoney }, scales: { x: xClean({ ticks: { maxTicksLimit: 12, maxRotation: 0 } }), y: yMoney() } } }; });
  methodCfg = computed(() => { const m = this.r()!.byMethod.filter(x => +x.tips > 0); const col: Record<string, string> = { card: PAL[2], cash: PAL[1], other: PAL[3] };
    return donut(m.map(x => x.method), m.map(x => +x.tips), m.map(x => col[x.group]), money2); });
  rateCfg = computed<any>(() => { const b = this.r()!.byRate.filter(x => x.bucket !== 'No tip'); return { type: 'bar', data: { labels: b.map(x => x.bucket), datasets: [{ label: 'Orders', data: b.map(x => x.orders), backgroundColor: PAL[0], borderRadius: 4 }] },
    options: { indexAxis: 'y', plugins: { legend: { display: false } }, scales: { x: { grid: { display: false }, beginAtZero: true, ticks: { precision: 0 } }, y: { grid: { display: false } } } } }; });
  untipped = computed(() => { const t = this.r()?.totals; return t ? t.orders - t.tipped : 0; });
  noCashTips = computed(() => { const c = this.r()?.byMethod.find(x => x.group === 'cash'); return !!c && c.payments > 0 && +c.tips === 0; });
  sum(r: Report, k: 'payments' | 'tipped') { return r.byMethod.reduce((a, x) => a + x[k], 0); }
  constructor() { effect(() => { this.s.from(); this.s.to(); this.s.dataTick(); void this.load(); }); }
  async load() {
    this.error.set('');
    try { this.r.set(await this.api.get<Report>('/api/tips', { from: this.s.from(), to: this.s.to() })); }
    catch (e) { this.error.set(Api.message(e, 'Could not load tip analytics.')); }
  }
}
