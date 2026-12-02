import { Component, computed, inject } from '@angular/core';
import { ChartComponent } from '../shared/chart.component';
import { KpiComponent } from '../shared/ui';
import { Store } from '../core/store';
import { PAL, dataGaps, diffDays, money, nice, num, pct, series } from '../core/analytics';
import { donut, labels, xClean, yNum } from '../shared/charts';

@Component({
  selector: 'app-data', imports: [ChartComponent, KpiComponent],
  template: `@let c = s.cur()!; @let ds = s.ds()!;
  <div class="grid">
    <app-kpi label="Cancelled orders" [value]="n(c.cx)" [note]="pc(c.n + c.cx ? c.cx / (c.n + c.cx) : 0) + ' of all orders'" />
    <app-kpi label="Open (unsettled) tickets" [value]="n(c.open)" note="Never paid or cancelled" />
    <app-kpi label="Voided item lines" [value]="n(ds.voids.void_lines)" [note]="m(ds.voids.void_line_value) + ' of items (all time)'" />
    <div class="card c6"><h3>Cancellation reasons</h3><div class="sub">Reason recorded by staff (all time)</div><div class="chart"><app-chart [config]="whyCfg()" /></div></div>
    <div class="card c6"><h3>Cancelled &amp; open tickets by month</h3><div class="sub">Both indicate process leakage worth reviewing</div><div class="chart"><app-chart [config]="leakCfg()" /></div></div>
    <div class="card c12"><h3>Data coverage &amp; notes</h3><div class="sub">Read before drawing conclusions</div>
      <ul class="insights">
        <li><em>📆</em><span>Records run <b>{{ nice(ds.meta.first) }}</b> to <b>{{ nice(ds.meta.last) }}</b> ({{ n(days()) }} trading days). Calculated live from the database{{ s.live() ? ' (receiving live updates)' : '' }}.</span></li>
        @for (g of gaps(); track g[0]) { <li><em>⚠️</em><span><b>No data</b> between {{ nice(g[0]) }} and {{ nice(g[1]) }} ({{ diff(g) + 1 }} days). Charts show this as a gap, not as zero sales.</span></li> }
        <li><em>💵</em><span><b>Total collected</b> = bill + sales tax (from the payment records of <i>Paid</i> orders). <b>Net sales</b> = bill before tax. Tax rates in use: {{ taxes() }}.</span></li>
        <li><em>🧾</em><span><b>Open tickets</b> are orders left in “New” status — never paid and never cancelled. They are excluded from revenue.</span></li>
        <li><em>🏷️</em><span>Category names (Chaat, Mains, Snacks, Sandwiches, Coolers, Desserts, Drinks &amp; Extras) are inferred from the items in each category code; the workbook holds only numeric codes.</span></li>
        <li><em>📄</em><span>Records in the database: {{ rows() }}. Historical orders came from Excel imports; live orders arrive through the POS connection.</span></li>
      </ul></div>
  </div>`
})
export class DataPage {
  s = inject(Store); n = num; m = money; pc = pct; nice = nice;
  gaps = computed(() => dataGaps(this.s.ds()!));
  diff = (g: [string, string]) => diffDays(g[0], g[1]);
  days = computed(() => Object.keys(this.s.ds()!.daily).length);
  taxes = computed(() => Object.entries(this.s.ds()!.meta.tax_rates).map(([k, v]) => `${k}% (${num(v)} orders)`).join(', '));
  rows = computed(() => Object.entries(this.s.ds()!.meta.rows).map(([k, v]) => `${k.replace(/^Tbl/i, '')} ${num(v)}`).join(' · '));
  whyCfg = computed(() => { const r = Object.entries(this.s.ds()!.voids.reasons).sort((a, b) => b[1] - a[1]); return donut(r.map(x => x[0]), r.map(x => x[1]), PAL, v => num(v)); });
  leakCfg = computed<any>(() => { const ds = this.s.ds()!, all = series(ds, ds.meta.first, ds.meta.last, 'month'); return { type: 'bar', data: { labels: labels(all, 'month'), datasets: [
    { label: 'Cancelled', data: all.map(b => b.has ? b.a.cx : null), backgroundColor: PAL[5], borderRadius: 3 }, { label: 'Open tickets', data: all.map(b => b.has ? b.a.open : null), backgroundColor: PAL[3], borderRadius: 3 }] },
    options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { position: 'bottom' } }, scales: { x: xClean(), y: yNum() } } }; });
}
