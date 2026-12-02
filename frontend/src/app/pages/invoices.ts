import { Component, computed, effect, inject, signal, untracked } from '@angular/core';
import { DatePipe, NgClass } from '@angular/common';
import { Api, InvoiceRow, InvoiceSummary } from '../core/api';
import { Store } from '../core/store';
import { ChartComponent } from '../shared/chart.component';
import { KpiComponent } from '../shared/ui';
import { ModalComponent } from '../shared/modal';
import { Toasts } from '../shared/toast';
import { Confirm } from '../shared/confirm';
import { PAL, money2, num } from '../core/analytics';
import { donut, tipMoney, xClean, yMoney } from '../shared/charts';

const LABEL: Record<string, string> = { EXTRACTED: 'Read', NEEDS_REVIEW: 'Needs review', CONFIRMED: 'Confirmed', FAILED: 'Failed' };

@Component({
  selector: 'app-invoices', imports: [ChartComponent, KpiComponent, ModalComponent, DatePipe, NgClass],
  template: `
  @if (sum(); as s) {
  <div class="grid">
    <app-kpi label="Invoices on file" [value]="n(s.totals.invoices)" note="read from uploaded PDFs" />
    <app-kpi label="Total spend" [value]="m2(s.totals.spend)" [note]="'incl. ' + m2(s.totals.tax) + ' tax'" />
    <app-kpi label="Awaiting attention" [value]="n(s.totals.needAttention)" [note]="s.totals.needAttention ? 'review or re-upload these' : 'all invoices reviewed'" />
    <div class="card c6"><h3>Monthly expenses</h3><div class="sub">By invoice date</div>
      @if (s.monthly.length) { <div class="chart"><app-chart [config]="monthCfg()" /></div> } @else { <div class="empty-state">No invoices yet. Upload PDFs on the Uploads &amp; POS page.</div> }</div>
    <div class="card c6"><h3>Spend by vendor</h3><div class="sub">Share of invoiced total</div>
      @if (s.vendors.length) { <div class="chart"><app-chart [config]="vendorCfg()" /></div> } @else { <div class="empty-state">No vendors yet.</div> }</div>
  </div>
  } @else if (loading()) { <div class="grid"><div class="card skeleton c4" style="height:110px"></div><div class="card skeleton c4" style="height:110px"></div><div class="card skeleton c4" style="height:110px"></div></div> }

  <div class="card" style="margin-top:16px">
    <div class="head"><div><h3>Invoices &amp; receipts</h3><div class="sub">Click a row to review the extracted fields, open the original PDF, or correct values</div></div>
      <div class="tools"><input type="search" placeholder="Search vendor, number, file…" aria-label="Search invoices" [value]="q()" (input)="q.set($any($event.target).value); reload()">
        <select aria-label="Status" [value]="status()" (change)="status.set($any($event.target).value); reload()"><option value="">All statuses</option><option value="NEEDS_REVIEW">Needs review</option><option value="EXTRACTED">Read</option><option value="CONFIRMED">Confirmed</option><option value="FAILED">Failed</option></select></div></div>
    <div class="tablewrap" style="max-height:none"><table><thead><tr><th>Vendor</th><th>Invoice no.</th><th>Date</th><th>Due</th><th>Tax</th><th>Total</th><th>Payment</th><th>Status</th></tr></thead><tbody>
      @for (i of rows(); track i.id) {
        <tr class="click" tabindex="0" (click)="open(i)" (keydown.enter)="open(i)">
          <td><b>{{ i.vendor || 'Unknown vendor' }}</b><br><small style="color:var(--mut)">{{ i.fileName }}</small></td><td>{{ i.invoiceNumber || '—' }}</td><td>{{ i.invoiceDate || '—' }}</td><td>{{ i.dueDate || '—' }}</td>
          <td>{{ i.tax != null ? m2(i.tax) : '—' }}</td><td><b>{{ i.total != null ? m2(i.total) : '—' }}</b></td>
          <td><span class="pill" [ngClass]="'pay-' + i.paymentStatus">{{ i.paymentStatus === 'UNKNOWN' ? 'Unknown' : i.paymentStatus === 'PAID' ? 'Paid' : 'Unpaid' }}</span></td>
          <td><span class="pill" [ngClass]="'inv-' + i.status">{{ label(i.status) }}</span></td>
        </tr>
      } @empty { <tr><td colspan="8" class="empty">{{ loading() ? 'Loading…' : 'No invoices match.' }}</td></tr> }
    </tbody></table></div>
  </div>

  @if (sel(); as d) {
    <app-modal [title]="(d.vendor || 'Invoice') + (d.invoiceNumber ? ' · ' + d.invoiceNumber : '')" (closed)="sel.set(null)">
      @if (d.warnings) { <div class="form-warn" role="alert"><b>{{ d.status === 'FAILED' ? 'Could not be read' : 'Please review' }}:</b> {{ d.warnings }}</div> }
      <div class="form-grid">
        <label>Vendor<input [value]="f().vendor" (input)="set('vendor', $any($event.target).value)"></label>
        <label>Invoice number<input [value]="f().invoiceNumber" (input)="set('invoiceNumber', $any($event.target).value)"></label>
        <label>Invoice date<input type="date" [value]="f().invoiceDate" (input)="set('invoiceDate', $any($event.target).value)"></label>
        <label>Due date<input type="date" [value]="f().dueDate" (input)="set('dueDate', $any($event.target).value)"></label>
        <label>Subtotal<input type="number" step="0.01" min="0" [value]="f().subtotal" (input)="set('subtotal', $any($event.target).value)"></label>
        <label>Tax<input type="number" step="0.01" min="0" [value]="f().tax" (input)="set('tax', $any($event.target).value)"></label>
        <label>Total<input type="number" step="0.01" min="0" [value]="f().total" (input)="set('total', $any($event.target).value)"></label>
        <label>Payment status<select [value]="f().paymentStatus" (change)="set('paymentStatus', $any($event.target).value)"><option value="UNKNOWN">Unknown</option><option value="PAID">Paid</option><option value="UNPAID">Unpaid</option></select></label>
      </div>
      <h4>Line items</h4>
      <div class="tablewrap" style="max-height:200px"><table><thead><tr><th>Description</th><th>Qty</th><th>Unit</th><th>Amount</th></tr></thead><tbody>
        @for (l of d.lines ?? []; track l.lineNo) { <tr><td>{{ l.description }}</td><td>{{ l.qty ?? '—' }}</td><td>{{ l.unitPrice != null ? m2(l.unitPrice) : '—' }}</td><td>{{ l.amount != null ? m2(l.amount) : '—' }}</td></tr> }
        @empty { <tr><td colspan="4" class="empty">No line items were recognised.</td></tr> }
      </tbody></table></div>
      <small style="color:var(--mut)">{{ d.fileName }} · uploaded {{ d.uploadedAt | date: 'medium' }} · read by {{ d.method === 'OCR' ? 'OCR' : 'text extraction' }} ({{ d.confidence }} confidence)</small>
      @if (formError()) { <div class="form-error">{{ formError() }}</div> }
      <div class="actions" style="margin-top:14px">
        <button class="btn danger-text" (click)="remove(d)">Delete</button><span class="grow"></span>
        <button class="btn" (click)="download(d)">Open original PDF</button>
        <button class="btn" (click)="save(false)" [disabled]="saving()">Save changes</button>
        <button class="btn primary" (click)="save(true)" [disabled]="saving()">{{ d.status === 'CONFIRMED' ? 'Save & keep confirmed' : 'Confirm invoice' }}</button>
      </div>
    </app-modal>
  }`
})
export class Invoices {
  private api = inject(Api); private store = inject(Store); private toasts = inject(Toasts); private confirm = inject(Confirm);
  m2 = money2; n = num; label = (s: string) => LABEL[s] ?? s;
  rows = signal<InvoiceRow[]>([]); sum = signal<InvoiceSummary | null>(null); loading = signal(true);
  q = signal(''); status = signal(''); sel = signal<InvoiceRow | null>(null); saving = signal(false); formError = signal('');
  f = signal({ vendor: '', invoiceNumber: '', invoiceDate: '', dueDate: '', subtotal: '', tax: '', total: '', paymentStatus: 'UNKNOWN' });
  private seq = 0;

  monthCfg = computed<any>(() => { const m = this.sum()?.monthly ?? [];
    return { type: 'bar', data: { labels: m.map(x => x.month), datasets: [{ label: 'Invoiced', data: m.map(x => x.total), backgroundColor: PAL[1], borderRadius: 5 }] }, options: { plugins: { legend: { display: false }, tooltip: tipMoney }, scales: { x: xClean(), y: yMoney() } } }; });
  vendorCfg = computed(() => { const v = this.sum()?.vendors ?? []; return donut(v.map(x => x.vendor), v.map(x => x.total), [...PAL, '#868e96']); });

  constructor() { effect(() => { this.store.invoicesTick(); untracked(() => { void this.reload(); void this.loadSummary(); }); }); }

  async reload() {
    const my = ++this.seq; this.loading.set(true);
    try { const r = await this.api.get<InvoiceRow[]>('/api/invoices', { q: this.q(), status: this.status() }); if (my === this.seq) this.rows.set(r); }
    catch (e) { this.toasts.error(Api.message(e, 'Could not load invoices.')); } finally { if (my === this.seq) this.loading.set(false); }
  }
  async loadSummary() { try { this.sum.set(await this.api.get<InvoiceSummary>('/api/invoices/summary')); } catch { /* shown via empty states */ } }

  async open(i: InvoiceRow) {
    try {
      const d = await this.api.get<InvoiceRow>(`/api/invoices/${i.id}`);
      this.f.set({ vendor: d.vendor ?? '', invoiceNumber: d.invoiceNumber ?? '', invoiceDate: d.invoiceDate ?? '', dueDate: d.dueDate ?? '', subtotal: d.subtotal?.toString() ?? '', tax: d.tax?.toString() ?? '', total: d.total?.toString() ?? '', paymentStatus: d.paymentStatus });
      this.formError.set(''); this.sel.set(d);
    } catch (e) { this.toasts.error(Api.message(e, 'Could not open the invoice.')); }
  }
  set(k: string, v: string) { this.f.update(x => ({ ...x, [k]: v })); }

  async save(confirm: boolean) {
    const d = this.sel(); if (!d) return; const f = this.f(); const num = (s: string) => s === '' ? null : Number(s);
    if (confirm && (!f.vendor.trim() || f.total === '')) { this.formError.set('A vendor and a total are required to confirm an invoice.'); return; }
    this.saving.set(true); this.formError.set('');
    try {
      await this.api.put(`/api/invoices/${d.id}`, { vendor: f.vendor.trim() || null, invoiceNumber: f.invoiceNumber.trim() || null, invoiceDate: f.invoiceDate || null, dueDate: f.dueDate || null, subtotal: num(f.subtotal), tax: num(f.tax), total: num(f.total), paymentStatus: f.paymentStatus, confirm });
      this.toasts.ok(confirm ? 'Invoice confirmed' : 'Changes saved'); this.sel.set(null); await Promise.all([this.reload(), this.loadSummary()]);
    } catch (e) { this.formError.set(Api.message(e, 'Could not save the invoice.')); } finally { this.saving.set(false); }
  }

  async remove(d: InvoiceRow) {
    if (!await this.confirm.ask('Delete this invoice?', `${d.vendor || 'This invoice'}${d.invoiceNumber ? ' · ' + d.invoiceNumber : ''} and its stored PDF will be permanently deleted.`, 'Delete', true)) return;
    try { await this.api.delete(`/api/invoices/${d.id}`); this.toasts.ok('Invoice deleted'); this.sel.set(null); await Promise.all([this.reload(), this.loadSummary()]); }
    catch (e) { this.toasts.error(Api.message(e, 'Could not delete the invoice.')); }
  }

  /** The file endpoint needs the bearer token, so it is fetched as a blob and opened locally. */
  async download(d: InvoiceRow) {
    try {
      const blob = await new Promise<Blob>((ok, fail) => this.api.client.get(this.api.endpoint(`/api/invoices/${d.id}/file`), { responseType: 'blob' }).subscribe({ next: ok, error: fail }));
      const url = URL.createObjectURL(blob); window.open(url, '_blank', 'noopener'); setTimeout(() => URL.revokeObjectURL(url), 60000);
    } catch (e) { this.toasts.error(Api.message(e, 'Could not open the original PDF.')); }
  }
}
