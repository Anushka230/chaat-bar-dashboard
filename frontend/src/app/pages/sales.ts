import { Component, computed, inject } from '@angular/core';
import { ChartComponent, grad } from '../shared/chart.component';
import { KpiComponent, SegComponent, TableComponent, Col } from '../shared/ui';
import { Store } from '../core/store';
import { DOW, Gran, PAL, TYPES, aov, bucketLabel, dowOf, inRange, money, money2, nice, num, series } from '../core/analytics';
import { labels, tipMoney, xClean, y2, yMoney } from '../shared/charts';

interface Row { d: string; n: number; net: number; tax: number; gross: number; tip: number; cx: number }

@Component({
  selector: 'app-sales', imports: [ChartComponent, KpiComponent, SegComponent, TableComponent],
  template: `@let c = s.cur()!;
  <div class="grid">
    <app-kpi label="Total collected" [value]="m(c.gross)" />
    <app-kpi label="Trading days" [value]="n(c.days)" [note]="c.days ? m(c.gross / c.days) + ' per trading day' : ''" />
    <app-kpi label="Orders per day" [value]="c.days ? (c.n / c.days).toFixed(1) : '0'" [note]="'AOV ' + m2(aovOf(c))" />
    <div class="card c12"><div class="head"><div><h3>Revenue &amp; orders</h3><div class="sub">Bars: total collected · Line: paid orders</div></div>
      <app-seg [options]="grans" [value]="s.gran()" (changed)="s.gran.set($any($event))" /></div><div class="chart tall"><app-chart [config]="comboCfg()" /></div></div>
    <div class="card c6"><h3>Average revenue by weekday</h3><div class="sub">Per trading day</div><div class="chart"><app-chart [config]="dowCfg()" /></div></div>
    <div class="card c6"><h3>Order channels over time</h3><div class="sub">Monthly revenue by channel</div><div class="chart"><app-chart [config]="chanCfg()" /></div></div>
    <div class="card c12"><h3>Average order value trend</h3><div class="sub">Revenue ÷ paid orders</div><div class="chart"><app-chart [config]="aovCfg()" /></div></div>
    <div class="card c12"><h3>Daily sales</h3><div class="sub">Click a column to sort</div><app-table [cols]="cols" [rows]="rows()" file="daily_sales" /></div>
  </div>`
})
export class Sales {
  s = inject(Store);
  grans: [string, string][] = [['day', 'Daily'], ['week', 'Weekly'], ['month', 'Monthly'], ['year', 'Yearly']];
  m = money; m2 = money2; n = num; aovOf = aov;
  private ser = computed(() => series(this.s.ds()!, this.s.from(), this.s.to(), this.s.gran() as Gran));
  rows = computed<Row[]>(() => { const ds = this.s.ds()!; return Object.keys(ds.daily).filter(d => inRange(d, this.s.from(), this.s.to())).map(d => ({ d, n: ds.daily[d].n, net: ds.daily[d].net, tax: ds.daily[d].tax, gross: ds.daily[d].gross, tip: ds.daily[d].tip, cx: ds.daily[d].cx || 0 })); });
  cols: Col<Row>[] = [
    { h: 'Date', get: r => r.d, fmt: (v: string) => `${nice(v)} <span class="pill">${DOW[dowOf(v)]}</span>` },
    { h: 'Orders', get: r => r.n, fmt: num }, { h: 'Net sales', get: r => r.net, fmt: money2 }, { h: 'Tax', get: r => r.tax, fmt: money2 },
    { h: 'Total', get: r => r.gross, fmt: money2 }, { h: 'AOV', get: r => r.n ? r.gross / r.n : 0, fmt: money2 },
    { h: 'Tips', get: r => r.tip, fmt: money2 }, { h: 'Cancelled', get: r => r.cx, fmt: num }];
  comboCfg = computed<any>(() => { const s = this.ser(), g = this.s.gran() as Gran; return { data: { labels: labels(s, g), datasets: [
    { type: 'bar', label: 'Total collected', data: s.map(b => b.has ? b.a.gross : null), backgroundColor: PAL[0] + 'cc', borderRadius: 4, yAxisID: 'y', order: 2 },
    { type: 'line', label: 'Paid orders', data: s.map(b => b.has ? b.a.n : null), borderColor: PAL[2], tension: .35, pointRadius: 0, borderWidth: 2.2, yAxisID: 'y1', order: 1 }] },
    options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { position: 'bottom' } }, scales: { x: xClean({ ticks: { maxTicksLimit: 14, maxRotation: 0 } }), y: yMoney(), y1: y2() } } }; });
  dowCfg = computed<any>(() => {
    const dw = Array(7).fill(0), dc = Array(7).fill(0); this.rows().filter(r => r.n).forEach(r => { dw[dowOf(r.d)] += r.gross; dc[dowOf(r.d)]++; });
    const avg = dw.map((x, i) => dc[i] ? x / dc[i] : 0), mx = Math.max(...avg);
    return { type: 'bar', data: { labels: DOW, datasets: [{ label: 'Avg revenue / day', data: avg, backgroundColor: avg.map(x => x === mx ? PAL[0] : PAL[0] + '66'), borderRadius: 6 }] }, options: { plugins: { legend: { display: false }, tooltip: tipMoney }, scales: { x: xClean(), y: yMoney() } } };
  });
  chanCfg = computed<any>(() => { const ms = series(this.s.ds()!, this.s.from(), this.s.to(), 'month'); const col = [PAL[0], PAL[2], PAL[1]];
    return { type: 'line', data: { labels: labels(ms, 'month'), datasets: TYPES.map((t, i) => ({ label: t, data: ms.map(b => b.has ? b.a.t[t][1] : null), borderColor: col[i], backgroundColor: col[i] + '33', fill: true, tension: .35, pointRadius: 2, borderWidth: 2 })) },
      options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { position: 'bottom' }, tooltip: tipMoney }, scales: { x: xClean(), y: { ...yMoney(), stacked: true } } } }; });
  aovCfg = computed<any>(() => { const s = this.ser(), g = this.s.gran() as Gran; return { type: 'line', data: { labels: labels(s, g), datasets: [{ label: 'Avg order value', data: s.map(b => b.has && b.a.n ? aov(b.a) : null), borderColor: PAL[3], tension: .4, pointRadius: 0, borderWidth: 2.4, fill: true, backgroundColor: (c: any) => grad(c.chart.ctx, PAL[3]) }] },
    options: { plugins: { legend: { display: false }, tooltip: tipMoney }, scales: { x: xClean({ ticks: { maxTicksLimit: 12, maxRotation: 0 } }), y: { ...yMoney(), beginAtZero: false, ticks: { callback: (v: number) => '$' + v.toFixed(0) } } } } }; });
}
void bucketLabel;
