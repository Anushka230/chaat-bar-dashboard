import { Component, effect, inject, signal, computed } from '@angular/core';
import { ChartComponent } from '../shared/chart.component';
import { KpiComponent } from '../shared/ui';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { Toasts } from '../shared/toast';
import { Confirm } from '../shared/confirm';
import { PAL, money2 } from '../core/analytics';
import { tipMoney, xClean, yMoney } from '../shared/charts';

interface Sales {
  totals: { orders: number; revenue: number; tax: number; tips: number; avgOrder: number; customers: number }; open: { orders: number; amount: number };
  byDay: { day: string; orders: number; revenue: number }[]; byPayment: { method: string; orders: number; revenue: number }[]; byFulfilment: { fulfilment: string; orders: number; revenue: number }[];
  topItems: { name: string; qty: number; revenue: number }[];
  recent: { id: number; orderNo: string; orderTs: string; status: string; customer: string; fulfilment: string; payment: string; total: number; tip: number; note: string | null; items: string | null }[];
}

/** Sales taken through the public online store, saved in the same database as every other order. */
@Component({
  selector: 'app-online', imports: [ChartComponent, KpiComponent],
  template: `
  <div class="card" style="margin-bottom:16px;display:flex;gap:12px;align-items:center;flex-wrap:wrap;justify-content:space-between">
    <div><b>Your online store</b><div class="sub" style="margin:0">Customers order at <a [href]="storeUrl" target="_blank" rel="noopener">{{ storeUrl }}</a>. Each order is saved in the database and counted in every report.</div></div>
    <div style="display:flex;gap:8px;flex-wrap:wrap"><div class="seg" role="group" aria-label="Period">@for (p of presets; track p[0]) { <button [class.on]="preset() === p[0]" (click)="preset.set(p[0])">{{ p[1] }}</button> }</div>
      <a class="btn primary" [href]="storeUrl" target="_blank" rel="noopener">Open store ↗</a></div>
  </div>
  @if (error()) { <div class="card empty-state"><h3>We couldn't load online sales</h3><p class="sub">{{ error() }}</p><button class="btn primary" (click)="load()">Try again</button></div> }
  @else if (d(); as d) {
    <div class="grid">
      <div class="c3"><app-kpi label="Online revenue" [value]="m(d.totals.revenue)" [note]="'incl. ' + m(d.totals.tax) + ' tax · tips ' + m(+d.totals.tips) + ' extra'" /></div>
      <div class="c3"><app-kpi label="Paid orders" [value]="'' + d.totals.orders" [note]="d.totals.customers + ' customer name(s)'" /></div>
      <div class="c3"><app-kpi label="Average order" [value]="m(d.totals.avgOrder)" /></div>
      <div class="c3"><app-kpi label="Awaiting payment" [value]="'' + d.open.orders" [note]="d.open.orders ? m(d.open.amount) + ' to collect at pickup' : 'nothing open'" /></div>
      <div class="card c8"><h3>Revenue by day</h3><div class="sub">Paid online orders</div>@if (d.byDay.length) { <div class="chart"><app-chart [config]="dayCfg()" /></div> } @else { <p class="sub">No paid online orders in this period yet.</p> }</div>
      <div class="card c4"><h3>Best sellers</h3><div class="sub">Online orders only</div>
        @for (i of d.topItems; track i.name) { <div class="trow"><span>{{ i.name }}</span><span><b>{{ i.qty }}</b> · {{ m(i.revenue) }}</span></div> } @empty { <p class="sub">Nothing sold yet.</p> }
        <div class="sub" style="margin-top:12px">Payment</div>
        @for (p of d.byPayment; track p.method) { <div class="trow"><span>{{ p.method }}</span><span><b>{{ p.orders }}</b> · {{ m(p.revenue) }}</span></div> }
        <div class="sub" style="margin-top:12px">Pickup or dine-in</div>
        @for (p of d.byFulfilment; track p.fulfilment) { <div class="trow"><span>{{ p.fulfilment }}</span><span><b>{{ p.orders }}</b> · {{ m(p.revenue) }}</span></div> }</div>
      <div class="card c12"><h3>Latest online orders</h3><div class="sub">Pay-at-pickup orders stay open until you mark them paid</div>
        <div style="overflow:auto"><table><thead><tr><th style="text-align:left">Order</th><th style="text-align:left">Time</th><th style="text-align:left">Customer</th><th style="text-align:left">Items</th><th>How</th><th>Total</th><th>Tip</th><th style="text-align:left">Status</th><th></th></tr></thead>
          <tbody>@for (r of d.recent; track r.id) { <tr>
            <td style="text-align:left"><b>{{ r.orderNo }}</b></td><td style="text-align:left">{{ r.orderTs.replace('T', ' ').slice(0, 16) }}</td><td style="text-align:left">{{ r.customer }}</td>
            <td style="text-align:left;white-space:normal;min-width:200px">{{ r.items }}@if (r.note) { <small class="sub"> · “{{ r.note }}”</small> }</td>
            <td>{{ r.fulfilment }} · {{ r.payment === 'online' ? 'paid online' : 'pay at pickup' }}</td><td>{{ m(+r.total) }}</td><td>{{ +r.tip ? m(+r.tip) : '–' }}</td>
            <td style="text-align:left"><span class="pill" [class.on]="r.status === 'Paid'">{{ r.status === 'New' ? 'Open' : r.status }}</span></td>
            <td style="text-align:right">@if (r.status === 'New') { <button class="btn primary" (click)="settle(r.id, true)">Mark paid</button> <button class="btn" (click)="settle(r.id, false)">Cancel</button> }</td></tr>
          } @empty { <tr><td colspan="9" style="text-align:center;padding:22px" class="sub">No online orders yet. Open the store and place one.</td></tr> }</tbody></table></div></div>
    </div>
  } @else { <div class="card skeleton" style="height:240px"></div> }`,
  styles: [`.trow{display:flex;justify-content:space-between;gap:8px;padding:5px 0;border-bottom:1px solid var(--line);font-size:13px}`]
})
export class Online {
  private api = inject(Api); private s = inject(Store); private toasts = inject(Toasts); private confirm = inject(Confirm);
  m = money2; d = signal<Sales | null>(null); error = signal('');
  presets: [string, string][] = [['today', 'Today'], ['7', '7 days'], ['30', '30 days'], ['all', 'All']]; preset = signal('all');
  storeUrl = `${location.origin}${location.pathname}#/shop`;
  dayCfg = computed<any>(() => { const d = this.d()!; return { type: 'bar', data: { labels: d.byDay.map(x => x.day.slice(5)), datasets: [{ label: 'Revenue', data: d.byDay.map(x => +x.revenue), backgroundColor: PAL[0], borderRadius: 4 }] },
    options: { plugins: { legend: { display: false }, tooltip: tipMoney }, scales: { x: xClean(), y: yMoney() } } }; });
  constructor() { effect(() => { this.s.dataTick(); this.preset(); void this.load(); }); }
  private range() {
    const p = this.preset(); if (p === 'all') return {};
    const d = new Date(); const f = new Date(); if (p !== 'today') f.setDate(d.getDate() - (+p - 1));
    const iso = (x: Date) => `${x.getFullYear()}-${String(x.getMonth() + 1).padStart(2, '0')}-${String(x.getDate()).padStart(2, '0')}`;
    return { from: iso(f), to: iso(d) };
  }
  async load() { this.error.set(''); try { this.d.set(await this.api.get<Sales>('/api/online-sales', this.range())); } catch (e) { this.error.set(Api.message(e, 'Could not load online sales.')); } }
  async settle(id: number, paid: boolean) {
    if (!paid && !(await this.confirm.ask('Cancel this order?', 'The order will be marked cancelled and will not count as sales.', 'Cancel order', true))) return;
    try { await this.api.post(`/api/online-sales/${id}/${paid ? 'paid' : 'cancel'}`); this.toasts.show('ok', paid ? 'Marked as paid (cash).' : 'Order cancelled.'); await this.load(); }
    catch (e) { this.toasts.show('err', Api.message(e)); }
  }
}
