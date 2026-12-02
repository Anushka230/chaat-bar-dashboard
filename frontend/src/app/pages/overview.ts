import { Component, computed, inject } from '@angular/core';
import { ChartComponent } from '../shared/chart.component';
import { KpiComponent, SegComponent } from '../shared/ui';
import { Store } from '../core/store';
import { DOW, Gran, PAL, TYPES, aov, cancelRate, dowOf, hLabel, hourAgg, inRange, itemAgg, money, money2, nice, num, pct, series } from '../core/analytics';
import { categories, donut, sparkline, topItems, trend, xClean, yNum } from '../shared/charts';

@Component({
  selector: 'app-overview', imports: [ChartComponent, KpiComponent, SegComponent],
  template: `@let c = s.cur()!; @let p = s.prev()!;
  <div class="grid">
    <app-kpi label="Total collected" [value]="m(c.gross)" [cur]="c.gross" [prev]="p.gross" note="incl. sales tax" [spark]="sp('gross', 0)" />
    <app-kpi label="Net sales" [value]="m(c.net)" [cur]="c.net" [prev]="p.net" note="before tax" [spark]="sp('net', 1)" />
    <app-kpi label="Paid orders" [value]="n(c.n)" [cur]="c.n" [prev]="p.n" [spark]="sp('n', 2)" />
    <app-kpi label="Average order value" [value]="m2(aovOf(c))" [cur]="aovOf(c)" [prev]="aovOf(p)" [spark]="sp('aov', 3)" />
    <app-kpi label="Tips collected" [value]="m(c.tip)" [cur]="c.tip" [prev]="p.tip" [note]="c.card ? pc(c.tip / c.card) + ' of card sales' : ''" [spark]="sp('tip', 4)" />
    <app-kpi label="Cancellation rate" [value]="pc(rate(c))" [cur]="rate(c)" [prev]="rate(p)" [invert]="true" [note]="n(c.cx) + ' cancelled orders'" [spark]="sp('cx', 5)" />

    <div class="card c8"><div class="head"><div><h3>Revenue trend</h3><div class="sub">Total collected, with moving average</div></div>
      <app-seg [options]="grans" [value]="s.gran()" (changed)="s.gran.set($any($event))" /></div>
      <div class="chart tall"><app-chart [config]="trendCfg()" /></div></div>
    <div class="card c4"><h3>Insights</h3><div class="sub">Derived from the selected period</div>
      <ul class="insights">@for (i of insights(); track i.t) { <li><em>{{ i.e }}</em><span [innerHTML]="i.t"></span></li> }</ul></div>

    <div class="card c4"><h3>Order channel</h3><div class="sub">Share of revenue</div><div class="chart short"><app-chart [config]="chanCfg()" /></div></div>
    <div class="card c4"><h3>Payment mix</h3><div class="sub">Share of tender received</div><div class="chart short"><app-chart [config]="payCfg()" /></div></div>
    <div class="card c4"><h3>Orders by hour</h3><div class="sub">When customers order</div><div class="chart short"><app-chart [config]="hourCfg()" /></div></div>
    <div class="card c6"><h3>Top 8 items by revenue</h3><div class="sub">Paid orders, excl. tax</div><div class="chart"><app-chart [config]="topCfg()" /></div></div>
    <div class="card c6"><h3>Sales by category</h3><div class="sub">Revenue mix of menu categories</div><div class="chart"><app-chart [config]="catCfg()" /></div></div>
  </div>`
})
export class Overview {
  s = inject(Store);
  grans: [string, string][] = [['day', 'Daily'], ['week', 'Weekly'], ['month', 'Monthly']];
  m = money; m2 = money2; n = num; pc = pct; aovOf = aov; rate = cancelRate;
  private weekly = computed(() => series(this.s.ds()!, this.s.from(), this.s.to(), 'week').filter(b => b.has));
  /** Sparkline configs are memoised: a new config object per change-detection pass would rebuild the charts endlessly. */
  private sparks = computed(() => {
    const f: Record<string, (a: any) => number> = { gross: a => a.gross, net: a => a.net, n: a => a.n, aov: aov, tip: a => a.tip, cx: cancelRate };
    const w = this.weekly(); const out: Record<string, any> = {};
    Object.keys(f).forEach((k, i) => out[k] = sparkline(w.map(b => f[k](b.a)), PAL[i]));
    return out;
  });
  sp(k: string, _i: number) { return this.sparks()[k]; }
  trendCfg = computed(() => trend(series(this.s.ds()!, this.s.from(), this.s.to(), this.s.gran() as Gran), this.s.gran()));
  chanCfg = computed(() => { const c = this.s.cur()!; return donut(TYPES, TYPES.map(t => c.t[t][1]), [PAL[0], PAL[2], PAL[1]]); });
  payCfg = computed(() => { const c = this.s.cur()!; return donut(['Card', 'Cash', 'Other'], [c.card, c.cash, c.oth], [PAL[2], PAL[1], PAL[3]]); });
  private items = computed(() => itemAgg(this.s.ds()!, this.s.from(), this.s.to()));
  topCfg = computed(() => topItems(this.items(), 8, 'rev'));
  catCfg = computed(() => categories(this.items()));
  private hours = computed(() => hourAgg(this.s.ds()!, this.s.from(), this.s.to()));
  hourCfg = computed(() => {
    const h = this.hours().tot.slice(10, 24);
    return { type: 'bar' as const, data: { labels: h.map((_, i) => hLabel(i + 10)), datasets: [{ label: 'Orders', data: h, backgroundColor: PAL[0], borderRadius: 5 }] }, options: { plugins: { legend: { display: false } }, scales: { x: xClean(), y: yNum() } } };
  });
  insights = computed(() => {
    const ds = this.s.ds()!, c = this.s.cur()!, p = this.s.prev()!, out: { e: string; t: string }[] = [];
    const days = Object.keys(ds.daily).filter(d => inRange(d, this.s.from(), this.s.to()) && ds.daily[d].n).sort();
    if (days.length) {
      const best = days.reduce((a, b) => ds.daily[b].gross > ds.daily[a].gross ? b : a);
      out.push({ e: '🏆', t: `Best day was <b>${nice(best)}</b> with <b>${money(ds.daily[best].gross)}</b> from ${num(ds.daily[best].n)} orders.` });
      const dw = Array(7).fill(0), dc = Array(7).fill(0); days.forEach(d => { dw[dowOf(d)] += ds.daily[d].gross; dc[dowOf(d)]++; });
      const avg = dw.map((x, i) => dc[i] ? x / dc[i] : 0), bi = avg.indexOf(Math.max(...avg));
      out.push({ e: '📅', t: `<b>${DOW[bi]}</b> is the strongest weekday, averaging <b>${money(avg[bi])}</b> per day.` });
    }
    const h = this.hours().tot, tot = h.reduce((a, b) => a + b, 0), ph = h.indexOf(Math.max(...h));
    if (h[ph]) out.push({ e: '⏰', t: `Peak hour is <b>${hLabel(ph)}–${hLabel(ph + 1)}</b>, with ${pct(h[ph] / tot, 0)} of all orders.` });
    const it = [...this.items()].sort((a, b) => b.rev - a.rev)[0];
    if (it) out.push({ e: '🍽️', t: `<b>${it.name.replace(/[<>&]/g, '')}</b> is the top earner: ${money(it.rev)} from ${num(it.qty)} units.` });
    if (p.gross > 0) { const ch = (c.gross - p.gross) / p.gross; out.push({ e: ch >= 0 ? '📈' : '📉', t: `Revenue is <b>${ch >= 0 ? 'up' : 'down'} ${pct(Math.abs(ch))}</b> against the previous equal-length period.` }); }
    return out;
  });
}
