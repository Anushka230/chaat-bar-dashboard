import { Component, computed, inject } from '@angular/core';
import { ChartComponent } from '../shared/chart.component';
import { Store } from '../core/store';
import { DOW, PAL, dowOf, hLabel, hourAgg, inRange } from '../core/analytics';
import { donut, xClean, y2, yMoney } from '../shared/charts';

@Component({
  selector: 'app-hours', imports: [ChartComponent],
  template: `<div class="grid">
    <div class="card c12"><h3>Busyness heatmap</h3><div class="sub">Average orders per trading day, by weekday and hour — darker is busier</div>
      <div class="heat" [style.grid-template-columns]="'46px repeat(' + hs.length + ',1fr)'">
        <div class="h"></div>@for (x of hs; track x) { <div class="h">{{ lbl(x) }}</div> }
        @for (name of dow; track name; let d = $index) {
          <div class="h" style="text-align:left">{{ name }}</div>
          @for (hr of hs; track hr) { <div class="cell" [style.background]="color(avg(d, hr))" [title]="name + ' ' + lbl(hr) + ': ' + avg(d, hr).toFixed(1) + ' orders/day'">{{ avg(d, hr) >= 0.5 ? avg(d, hr).toFixed(0) : '' }}</div> }
        }
      </div></div>
    <div class="card c8"><h3>Orders &amp; revenue by hour</h3><div class="sub">Whole period</div><div class="chart tall"><app-chart [config]="curveCfg()" /></div></div>
    <div class="card c4"><h3>Day-part split</h3><div class="sub">Share of revenue</div><div class="chart tall"><app-chart [config]="partsCfg()" /></div></div>
  </div>`
})
export class Hours {
  s = inject(Store); dow = DOW; lbl = hLabel;
  hs = [11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23];
  private h = computed(() => hourAgg(this.s.ds()!, this.s.from(), this.s.to()));
  private dcount = computed(() => { const ds = this.s.ds()!, c = Array(7).fill(0); for (const d in ds.daily) if (inRange(d, this.s.from(), this.s.to()) && ds.daily[d].n) c[dowOf(d)]++; return c as number[]; });
  avg = (d: number, hr: number) => this.dcount()[d] ? this.h().grid[d][hr] / this.dcount()[d] : 0;
  private max = computed(() => { let m = 0; for (let d = 0; d < 7; d++) for (const hr of this.hs) m = Math.max(m, this.avg(d, hr)); return m; });
  color = (x: number) => `rgba(232,89,12,${(.06 + (this.max() ? x / this.max() : 0) * .94).toFixed(2)})`;
  curveCfg = computed<any>(() => { const h = this.h(); return { data: { labels: this.hs.map(hLabel), datasets: [
    { type: 'bar', label: 'Revenue', data: this.hs.map(x => h.rev[x]), backgroundColor: PAL[0] + '99', borderRadius: 5, yAxisID: 'y' },
    { type: 'line', label: 'Orders', data: this.hs.map(x => h.tot[x]), borderColor: PAL[2], tension: .4, pointRadius: 3, borderWidth: 2.4, yAxisID: 'y1' }] },
    options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { position: 'bottom' } }, scales: { x: xClean(), y: yMoney(), y1: y2() } } }; });
  partsCfg = computed(() => { const h = this.h(), P: [string, number, number][] = [['Lunch (11a–4p)', 11, 16], ['Early evening (4–7p)', 16, 19], ['Dinner (7–9p)', 19, 21], ['Late (9p+)', 21, 24]];
    return donut(P.map(p => p[0]), P.map(([, a, b]) => h.rev.slice(a, b).reduce((x, y) => x + y, 0)), [PAL[3], PAL[0], PAL[5], PAL[4]]); });
}
