import { Component, computed, effect, inject, signal, untracked } from '@angular/core';
import { DatePipe, DecimalPipe, NgClass } from '@angular/common';
import { Api, OrderDetail, OrderRow, Page } from '../core/api';
import { Store } from '../core/store';
import { ModalComponent } from '../shared/modal';
import { Toasts } from '../shared/toast';
import { money2 } from '../core/analytics';

@Component({
  selector: 'app-orders', imports: [DatePipe, DecimalPipe, NgClass, ModalComponent],
  template: `
  <div class="card">
    <div class="head"><div><h3>Order list</h3><div class="sub">Newest first · {{ total() | number }} order{{ total() === 1 ? '' : 's' }} match</div></div></div>
    <form class="filters-row" (submit)="$event.preventDefault(); apply()">
      <input type="search" placeholder="Search order number…" aria-label="Search order number" [value]="q()" (input)="q.set($any($event.target).value)">
      <label>From <input type="date" [value]="from()" (change)="from.set($any($event.target).value); apply()"></label>
      <label>To <input type="date" [value]="to()" (change)="to.set($any($event.target).value); apply()"></label>
      <select aria-label="Status" [value]="status()" (change)="status.set($any($event.target).value); apply()"><option value="">All statuses</option><option>Paid</option><option>Cancelled</option><option value="New">Open</option></select>
      <select aria-label="Channel" [value]="channel()" (change)="channel.set($any($event.target).value); apply()"><option value="">All channels</option><option>Counter</option><option>Dine-in</option><option>Carry-out</option></select>
      <select aria-label="Payment" [value]="payment()" (change)="payment.set($any($event.target).value); apply()"><option value="">Any payment</option><option value="card">Card</option><option value="cash">Cash</option><option value="other">Other</option></select>
      <select aria-label="Source" [value]="source()" (change)="source.set($any($event.target).value); apply()"><option value="">All sources</option><option value="POS">Live POS</option><option value="EXCEL">Historical (Excel)</option></select>
      <button class="btn" type="submit">Search</button><button class="btn" type="button" (click)="reset()">Reset</button>
    </form>

    <div class="tablewrap" style="max-height:none">
      <table><thead><tr><th>Order</th><th>Date &amp; time</th><th>Channel</th><th>Items</th><th>Payment</th><th>Discount</th><th>Total</th><th>Status</th><th>Source</th></tr></thead>
      <tbody>
        @if (loading() && !rows().length) { @for (i of [1,2,3,4,5,6,7,8]; track i) { <tr><td colspan="9"><div class="skeleton" style="height:18px"></div></td></tr> } }
        @for (r of rows(); track r.id) {
          <tr class="click" tabindex="0" (click)="open(r)" (keydown.enter)="open(r)">
            <td><b>{{ r.orderNo }}</b></td><td>{{ r.orderTs | date: 'MMM d, y · h:mm a' }}</td><td>{{ r.channel }}</td><td>{{ r.items }}</td>
            <td>@for (m of methods(r); track m) { <span class="pill">{{ m }}</span> }</td>
            <td>{{ r.discount > 0 ? m2(r.discount) : '—' }}</td><td><b>{{ r.status === 'Paid' ? m2(r.total) : (r.total ? m2(r.total) : '—') }}</b></td>
            <td><span class="pill" [ngClass]="'st-' + r.status">{{ r.status === 'New' ? 'Open' : r.status }}</span></td>
            <td><span class="pill" [class.on]="r.source === 'POS'">{{ r.source === 'POS' ? 'Live POS' : 'Historical' }}</span></td>
          </tr>
        } @empty { @if (!loading()) { <tr><td colspan="9" class="empty">No orders match these filters.</td></tr> } }
      </tbody></table>
    </div>
    <div class="pager">
      <span>Page {{ page() + 1 }} of {{ pages() }}</span>
      <button class="btn" (click)="go(page() - 1)" [disabled]="page() === 0 || loading()">‹ Previous</button>
      <button class="btn" (click)="go(page() + 1)" [disabled]="page() + 1 >= pages() || loading()">Next ›</button>
      <select aria-label="Rows per page" [value]="size()" (change)="size.set(+$any($event.target).value); go(0)"><option value="10">10 / page</option><option value="25">25 / page</option><option value="50">50 / page</option><option value="100">100 / page</option></select>
    </div>
  </div>

  @if (detail(); as d) {
    <app-modal [title]="'Order ' + d.orderNo" (closed)="detail.set(null)">
      <div class="kv">
        <div><small>Date &amp; time</small>{{ d.orderTs | date: 'MMM d, y · h:mm a' }}</div><div><small>Channel</small>{{ d.channel }}</div>
        <div><small>Status</small>{{ d.status === 'New' ? 'Open' : d.status }}{{ d.voidReason ? ' · ' + d.voidReason : '' }}</div><div><small>Source</small>{{ d.source === 'POS' ? 'Live POS' : 'Historical (Excel)' }}</div>
      </div>
      <h4>Items</h4>
      <div class="tablewrap" style="max-height:240px"><table><thead><tr><th>Item</th><th>Qty</th><th>Price</th><th>Amount</th></tr></thead><tbody>
        @for (i of detailItems(); track $index) { <tr [class.void]="i.status === 'Void'"><td>{{ i.name }} @if (i.status === 'Void') { <span class="pill">void</span> }</td><td>{{ i.qty }}</td><td>{{ m2(i.unitPrice) }}</td><td>{{ m2(i.amount) }}</td></tr> }
        @empty { <tr><td colspan="4" class="empty">No item lines were recorded.</td></tr> }
      </tbody></table></div>
      <h4>Payment</h4>
      <div class="tablewrap" style="max-height:200px"><table><thead><tr><th>Method</th><th>Amount</th><th>Change</th><th>Tip</th></tr></thead><tbody>
        @for (p of d.payments; track $index) { <tr><td>{{ p.method }}{{ p.cardType ? ' · ' + p.cardType : '' }}</td><td>{{ m2(p.amount) }}</td><td>{{ m2(p.change) }}</td><td>{{ m2(p.tip) }}</td></tr> }
        @empty { <tr><td colspan="4" class="empty">No payment recorded.</td></tr> }
      </tbody></table></div>
      <div class="totals"><span>Bill {{ m2(d.totals.bill) }}</span><span>Tax {{ m2(d.totals.tax) }}</span><span>Discount {{ m2(+d.discount) }}</span><b>Total {{ m2(d.totals.total) }}</b></div>
    </app-modal>
  }`
})
export class Orders {
  private api = inject(Api); private store = inject(Store); private toasts = inject(Toasts);
  m2 = money2;
  q = signal(''); from = signal(''); to = signal(''); status = signal(''); channel = signal(''); payment = signal(''); source = signal('');
  page = signal(0); size = signal(25); total = signal(0); rows = signal<OrderRow[]>([]); loading = signal(true);
  pages = computed(() => Math.max(1, Math.ceil(this.total() / this.size())));
  detail = signal<OrderDetail | null>(null);
  detailItems = computed(() => (this.detail()?.items ?? []) as { name: string; qty: number; unitPrice: number; amount: number; status: string }[]);
  private seq = 0;

  constructor() { effect(() => { this.store.dataTick(); untracked(() => void this.load()); }); }   // refetch when live data arrives

  methods(r: OrderRow) { return (r.methods ?? '').split(',').filter(Boolean).map(m => m === 'card' ? 'Card' : m === 'cash' ? 'Cash' : 'Other'); }
  apply() { this.go(0); }
  reset() { this.q.set(''); this.from.set(''); this.to.set(''); this.status.set(''); this.channel.set(''); this.payment.set(''); this.source.set(''); this.go(0); }
  go(p: number) { this.page.set(Math.max(0, p)); void this.load(); }

  async load() {
    const my = ++this.seq; this.loading.set(true);
    try {
      const r = await this.api.get<Page<OrderRow>>('/api/orders', { page: this.page(), size: this.size(), q: this.q(), from: this.from(), to: this.to(), status: this.status(), channel: this.channel(), payment: this.payment(), source: this.source() });
      if (my !== this.seq) return;           // a newer request superseded this one
      this.rows.set(r.items); this.total.set(r.total);
    } catch (e) { this.toasts.error(Api.message(e, 'Could not load orders.')); }
    finally { if (my === this.seq) this.loading.set(false); }
  }

  async open(r: OrderRow) { try { this.detail.set(await this.api.get<OrderDetail>(`/api/orders/${r.id}`)); } catch (e) { this.toasts.error(Api.message(e, 'Could not load the order.')); } }
}
