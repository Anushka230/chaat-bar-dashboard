import { Component, computed, inject } from '@angular/core';
import { ChartComponent } from '../shared/chart.component';
import { SegComponent, TableComponent, Col } from '../shared/ui';
import { Store } from '../core/store';
import { ItemRow, PAL, itemAgg, money2, num, pct } from '../core/analytics';
import { categories, topItems, xClean, yNum } from '../shared/charts';

@Component({
  selector: 'app-menu', imports: [ChartComponent, SegComponent, TableComponent],
  template: `<div class="grid">
    <div class="card c6"><div class="head"><div><h3>Top items</h3><div class="sub">Top 12 by {{ s.itemMetric() === 'rev' ? 'revenue' : 'units sold' }}</div></div>
      <app-seg [options]="metrics" [value]="s.itemMetric()" (changed)="s.itemMetric.set($any($event))" /></div><div class="chart tall"><app-chart [config]="topCfg()" /></div></div>
    <div class="card c6"><h3>Category mix</h3><div class="sub">Revenue share</div><div class="chart tall"><app-chart [config]="catCfg()" /></div></div>
    <div class="card c6"><h3>Items per order</h3><div class="sub">Distribution of basket size (all time)</div><div class="chart"><app-chart [config]="basketCfg()" /></div>
      <div class="legend"><span>Average basket: <b>{{ s.ds()!.basket.avg_items.toFixed(1) }} items</b></span></div></div>
    <div class="card c6"><h3>Frequently bought together</h3><div class="sub">Most common item pairs (all time)</div>
      <div class="tablewrap" style="max-height:320px"><table><thead><tr><th>Pair</th><th>Orders</th></tr></thead><tbody>
        @for (p of s.ds()!.pairs; track $index) { <tr><td>{{ p[0] }} <span style="color:var(--mut)">+</span> {{ p[1] }}</td><td>{{ n(p[2]) }}</td></tr> }
      </tbody></table></div></div>
    <div class="card c12"><h3>Item performance</h3><div class="sub">ABC class: A = items making the first 70% of revenue, B = next 20%, C = tail</div>
      <app-table [cols]="cols" [rows]="rows()" [sortCol]="3" file="items" /></div>
  </div>`
})
export class Menu {
  s = inject(Store); n = num;
  metrics: [string, string][] = [['rev', 'Revenue'], ['qty', 'Units']];
  private items = computed(() => itemAgg(this.s.ds()!, this.s.from(), this.s.to()));
  topCfg = computed(() => topItems(this.items(), 12, this.s.itemMetric()));
  catCfg = computed(() => categories(this.items()));
  basketCfg = computed<any>(() => { const bd = this.s.ds()!.basket.dist, ks = Object.keys(bd);
    return { type: 'bar', data: { labels: ks.map(k => k === '8' ? '8+' : k), datasets: [{ label: 'Orders', data: ks.map(k => bd[k]), backgroundColor: PAL[2], borderRadius: 5 }] }, options: { plugins: { legend: { display: false } }, scales: { x: xClean(), y: yNum() } } }; });
  private prices = computed(() => new Map((this.s.ds()?.menu ?? []).map(m => [m.name.toLowerCase(), m.price])));
  listPrice(name: string) { return this.prices().get(name.toLowerCase()) ?? 0; }
  private total = computed(() => this.items().reduce((a, b) => a + b.rev, 0));
  rows = computed<ItemRow[]>(() => { const o = [...this.items()].sort((a, b) => b.rev - a.rev), t = this.total(); let run = 0; o.forEach(x => { run += x.rev; x.cum = t ? run / t : 0; x.abc = x.cum <= .7 ? 'A' : x.cum <= .9 ? 'B' : 'C'; }); return o; });
  cols: Col<ItemRow>[] = [
    { h: 'Item', get: r => r.name }, { h: 'Category', get: r => r.cat }, { h: 'Units', get: r => r.qty, fmt: num }, { h: 'Revenue', get: r => r.rev, fmt: money2 },
    { h: 'Revenue share', get: r => this.total() ? r.rev / this.total() : 0, fmt: (v: number) => `<div style="display:flex;gap:8px;align-items:center;justify-content:flex-end"><div class="bar"><i style="width:${Math.min(100, v * 400)}%"></i></div>${pct(v)}</div>` },
    { h: 'List price', get: r => this.listPrice(r.name), fmt: (v: number) => v ? money2(v) : '—' },
    { h: 'Avg price', get: r => r.qty ? r.rev / r.qty : 0, fmt: money2 }, { h: 'Class', get: r => r.abc!, fmt: (v: string) => `<span class="pill">${v}</span>` }];
}
