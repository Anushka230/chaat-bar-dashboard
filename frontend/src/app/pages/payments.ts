import { Component, computed, inject } from '@angular/core';
import { ChartComponent, grad } from '../shared/chart.component';
import { KpiComponent } from '../shared/ui';
import { Store } from '../core/store';
import { PAL, money, pct, series } from '../core/analytics';
import { donut, labels, tipMoney, xClean, y2, yMoney } from '../shared/charts';

@Component({
  selector: 'app-payments', imports: [ChartComponent, KpiComponent],
  template: `@let c = s.cur()!; @let t = (c.card + c.cash + c.oth) || 1;
  <div class="grid">
    <app-kpi label="Card sales" [value]="m(c.card)" [note]="pc(c.card / t) + ' of tender'" />
    <app-kpi label="Cash sales" [value]="m(c.cash)" [note]="pc(c.cash / t) + ' of tender'" />
    <app-kpi label="Tips" [value]="m(c.tip)" [note]="c.card ? pc(c.tip / c.card) + ' of card sales' : ''" />
    <div class="card c4"><h3>Tender mix</h3><div class="sub">Card vs cash vs other</div><div class="chart tall"><app-chart [config]="mixCfg()" /></div></div>
    <div class="card c8"><h3>Card vs cash over time</h3><div class="sub">Monthly tender received</div><div class="chart tall"><app-chart [config]="overTimeCfg()" /></div></div>
    <div class="card c6"><h3>Tip rate trend</h3><div class="sub">Tips as % of card sales, monthly</div><div class="chart"><app-chart [config]="tipCfg()" /></div></div>
    <div class="card c6"><h3>Discounts given</h3><div class="sub">Monthly discount value and share of net sales</div><div class="chart"><app-chart [config]="discCfg()" /></div></div>
    <div class="card c12"><h3>Credit card transactions <span class="sub">SAMPLE DATA</span></h3><div class="sub">Demo transaction using a public test card number (not a real card)</div>
      <div class="tablewrap"><table><thead><tr><th>Order</th><th>Date</th><th>Card type</th><th>Card number</th><th>Tip</th><th>Amount</th></tr></thead>
      <tbody>@for (t of sampleTxns; track t.order) {<tr><td>{{ t.order }}</td><td>{{ t.date }}</td><td>{{ t.type }}</td><td>{{ t.number }}</td><td>{{ m(t.tip) }}</td><td>{{ m(t.amount) }}</td></tr>}</tbody></table></div></div>
  </div>`
})
export class Payments {
  s = inject(Store); m = money; pc = pct;
  // Demo only: 4242 4242 4242 4242 is the public Stripe test number, not a real card.
  sampleTxns = [{ order: 'SAMPLE-0001', date: '2026-12-03', type: 'Visa (test)', number: '4242 4242 4242 4242', tip: 2, amount: 23.4 }];
  private ms = computed(() => series(this.s.ds()!, this.s.from(), this.s.to(), 'month'));
  mixCfg = computed(() => { const c = this.s.cur()!; return donut(['Card', 'Cash', 'Other'], [c.card, c.cash, c.oth], [PAL[2], PAL[1], PAL[3]]); });
  overTimeCfg = computed<any>(() => { const ms = this.ms(); return { type: 'bar', data: { labels: labels(ms, 'month'), datasets: [
    { label: 'Card', data: ms.map(b => b.has ? b.a.card : null), backgroundColor: PAL[2], borderRadius: 3 }, { label: 'Cash', data: ms.map(b => b.has ? b.a.cash : null), backgroundColor: PAL[1], borderRadius: 3 }] },
    options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { position: 'bottom' }, tooltip: tipMoney }, scales: { x: xClean({ stacked: true }), y: { ...yMoney(), stacked: true } } } }; });
  tipCfg = computed<any>(() => { const ms = this.ms(); return { type: 'line', data: { labels: labels(ms, 'month'), datasets: [{ label: 'Tip rate', data: ms.map(b => b.has && b.a.card ? b.a.tip / b.a.card * 100 : null), borderColor: PAL[4], tension: .4, borderWidth: 2.4, pointRadius: 3, fill: true, backgroundColor: (c: any) => grad(c.chart.ctx, PAL[4]) }] },
    options: { plugins: { legend: { display: false }, tooltip: { callbacks: { label: (c: any) => ` ${c.parsed.y.toFixed(1)}% of card sales` } } }, scales: { x: xClean(), y: { ...yMoney(), ticks: { callback: (v: number) => v + '%' } } } } }; });
  discCfg = computed<any>(() => { const ms = this.ms(); return { data: { labels: labels(ms, 'month'), datasets: [
    { type: 'bar', label: 'Discounts', data: ms.map(b => b.has ? b.a.disc : null), backgroundColor: PAL[5] + 'bb', borderRadius: 4, yAxisID: 'y' },
    { type: 'line', label: '% of net sales', data: ms.map(b => b.has && b.a.net ? b.a.disc / b.a.net * 100 : null), borderColor: PAL[3], tension: .4, borderWidth: 2.2, pointRadius: 2, yAxisID: 'y1' }] },
    options: { interaction: { mode: 'index', intersect: false }, plugins: { legend: { position: 'bottom' } }, scales: { x: xClean(), y: yMoney(), y1: y2(v => v.toFixed(1) + '%') } } }; });
}
