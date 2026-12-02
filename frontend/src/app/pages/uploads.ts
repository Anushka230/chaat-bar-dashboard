import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { ChartComponent } from '../shared/chart.component';
import { KpiComponent } from '../shared/ui';
import { DataService, ServerStatus, UploadResult } from '../core/data.service';
import { Store } from '../core/store';
import { Doc, PAL, money2, num } from '../core/analytics';
import { donut, xClean, tipMoney, yMoney } from '../shared/charts';

interface Outcome { name: string; ok: boolean; text: string; doc?: Doc }

@Component({
  selector: 'app-uploads', imports: [ChartComponent, KpiComponent, DatePipe],
  template: `
  <div class="grid">
    <div class="card c7">
      <h3>Upload files</h3>
      <div class="sub">Pick the Excel workbook and/or invoice PDFs, then upload them together</div>
      @if (!live()) {
        <div class="warn" style="margin:8px 0;padding:10px 14px;border-radius:10px;background:#fff4e5;border:1px solid #ffd8a8;color:#7a4a00">
          This site is showing a read-only snapshot: the API is not connected. Deploy the Spring Boot backend and set <b>apiBase</b> in <code>config.json</code> to enable uploads.</div>
      }
      <div class="slots">
        <label class="drop" [class.over]="over() === 'x'" [class.has]="xlsx()" (dragover)="$event.preventDefault(); over.set('x')" (dragleave)="over.set('')" (drop)="onDrop($event, 'x')">
          <input type="file" accept=".xlsx" hidden (change)="stage($event, 'x')" [disabled]="busy() || !live()">
          <span class="ico">📊</span><b>1 · POS sales workbook</b>
          @if (xlsx(); as f) { <span class="file">{{ f.name }}</span> } @else { <span>Excel .xlsx · replaces the sales data</span> }
          <small>Current: {{ s.ds()?.meta?.source }}</small>
        </label>
        <label class="drop" [class.over]="over() === 'p'" [class.has]="pdfs().length" (dragover)="$event.preventDefault(); over.set('p')" (dragleave)="over.set('')" (drop)="onDrop($event, 'p')">
          <input type="file" accept=".pdf,application/pdf" multiple hidden (change)="stage($event, 'p')" [disabled]="busy() || !live()">
          <span class="ico">🧾</span><b>2 · Invoice / receipt PDF</b>
          @if (pdfs().length) { <span class="file">{{ pdfs().length === 1 ? pdfs()[0].name : pdfs().length + ' PDFs selected' }}</span> } @else { <span>Text-based PDF(s) · added to the documents ledger</span> }
          <small>{{ docs().length }} on file</small>
        </label>
      </div>
      <div class="actions">
        <button class="btn primary" (click)="uploadStaged()" [disabled]="busy() || !live() || !(xlsx() || pdfs().length)">{{ busy() ? 'Uploading…' : uploadLabel() }}</button>
        @if (xlsx() || pdfs().length) { <button class="btn" (click)="clearStaged()" [disabled]="busy()">Clear</button> }
        <span class="grow"></span>
        @if (hasKey()) { <small>🔒 Admin key saved on this device · <a href="javascript:void(0)" (click)="forgetKey()">Forget</a></small> }
      </div>
      @if (!hasKey()) {
        <label class="keyrow">Admin key (asked once, then remembered on this device)
          <input type="password" placeholder="Paste admin key" [value]="keyDraft()" (input)="keyDraft.set($any($event.target).value)" autocomplete="off">
          <button class="btn" (click)="saveKey()" [disabled]="!keyDraft().trim()">Save</button>
        </label>
      }
      @for (o of outcomes(); track $index) {
        <div class="outcome" [class.bad]="!o.ok">
          <b>{{ o.ok ? '✓' : '✕' }} {{ o.name }}</b> <span>{{ o.text }}</span>
          @if (o.doc; as d) {
            <div class="parsed">
              <div><small>Vendor</small>{{ d.vendor }}</div><div><small>Invoice no.</small>{{ d.number || '—' }}</div><div><small>Date</small>{{ d.date || '—' }}</div>
              <div><small>Subtotal</small>{{ m2(d.subtotal) }}</div><div><small>Tax</small>{{ m2(d.tax) }}</div><div><small>Total</small><b>{{ m2(d.total) }}</b></div>
            </div>
            @if (d.confidence !== 'high') { <small>Some fields could not be found ({{ d.confidence }} confidence). Check the extracted values below against the PDF.</small> }
          }
        </div>
      }
    </div>

    <div class="card c5">
      <h3>POS integration</h3>
      <div class="sub">Push orders from any POS, or drop export files into a watched folder</div>
      <div class="chips">
        <span class="pill" [class.on]="st()?.webhookEnabled">Webhook {{ st()?.webhookEnabled ? 'enabled' : 'disabled' }}</span>
        <span class="pill" [class.on]="st()?.uploadsEnabled">Uploads {{ st()?.uploadsEnabled ? 'enabled' : 'disabled' }}</span>
        <span class="pill">{{ num(st()?.posOrders ?? 0) }} live orders</span>
      </div>
      <pre>curl -X POST {{ endpoint() }}/api/pos/orders \\
  -H "X-Api-Key: &lt;POS_API_KEY&gt;" \\
  -H "Content-Type: application/json" \\
  -d '{{ sample }}'</pre>
      <small>Orders are matched on <code>externalId</code>, so retries never double count. Set <code>POS_IMPORT_DIR</code> on the server to also ingest .json order files, .xlsx exports and .pdf invoices dropped into a folder.</small>
    </div>

    <app-kpi label="Documents" [value]="num(docs().length)" [note]="'invoices & receipts read'" />
    <app-kpi label="Total invoiced" [value]="m2(totalSpend())" [note]="'incl. ' + m2(totalTax()) + ' tax'" />
    <app-kpi label="Live POS orders" [value]="num(s.ds()?.sources?.posOrders ?? 0)" [note]="'on top of ' + num(s.ds()?.sources?.workbookOrders ?? 0) + ' workbook orders'" />

    <div class="card c6"><h3>Spend by vendor</h3><div class="sub">Share of invoiced total</div>
      @if (docs().length) { <div class="chart"><app-chart [config]="vendorCfg()" /></div> } @else { <div class="empty">No documents yet</div> }</div>
    <div class="card c6"><h3>Spend by month</h3><div class="sub">By invoice date</div>
      @if (docs().length) { <div class="chart"><app-chart [config]="monthCfg()" /></div> } @else { <div class="empty">No documents yet</div> }</div>

    <div class="card c12"><h3>Invoices &amp; receipts</h3><div class="sub">Extracted from uploaded PDFs. Kept separate from sales revenue.</div>
      @if (docs().length) {
        <div class="tablewrap"><table><thead><tr><th>Vendor</th><th>Invoice no.</th><th>Date</th><th>Subtotal</th><th>Tax</th><th>Total</th><th>Confidence</th><th></th></tr></thead><tbody>
          @for (d of docs(); track d.id) {
            <tr><td><a href="javascript:void(0)" (click)="toggle(d.id)">{{ open() === d.id ? '▾' : '▸' }} {{ d.vendor }}</a></td><td>{{ d.number || '—' }}</td><td>{{ d.date || '—' }}</td>
              <td>{{ m2(d.subtotal) }}</td><td>{{ m2(d.tax) }}</td><td><b>{{ m2(d.total) }}</b></td><td><span class="pill">{{ d.confidence }}</span></td>
              <td><button class="btn" (click)="remove(d)" [disabled]="!live()">Delete</button></td></tr>
            @if (open() === d.id) {
              <tr><td colspan="8" style="text-align:left;white-space:normal">
                <small>{{ d.filename }} · uploaded {{ d.uploadedAt | date: 'medium' }}</small>
                @if (d.lines.length) { <table style="margin-top:6px"><thead><tr><th>Line item</th><th>Qty</th><th>Amount</th></tr></thead><tbody>
                  @for (l of d.lines; track $index) { <tr><td>{{ l.desc }}</td><td>{{ l.qty }}</td><td>{{ m2(l.amount) }}</td></tr> }</tbody></table> }
                @else { <div><small>No line items were recognised in this PDF.</small></div> }
                <pre style="max-height:160px;overflow:auto">{{ d.preview }}</pre></td></tr>
            }
          }
        </tbody></table></div>
      } @else { <div class="empty">Upload a text-based invoice or receipt PDF to see it here.</div> }
    </div>

    <div class="card c12"><h3>Import history</h3><div class="sub">Every upload, webhook push and folder import, newest first</div>
      @if (imports().length) {
        <div class="tablewrap"><table><thead><tr><th>When</th><th>Type</th><th>Source</th><th>Status</th><th style="text-align:left">Details</th></tr></thead><tbody>
          @for (i of imports(); track $index) { <tr><td>{{ i.at | date: 'MMM d, y, h:mm a' }}</td><td>{{ i.kind }}</td><td>{{ i.name }}</td>
            <td><span class="pill" [style.color]="i.status === 'rejected' ? 'var(--bad)' : i.status === 'ok' ? 'var(--good)' : 'var(--mut)'">{{ i.status }}</span></td><td style="text-align:left;white-space:normal">{{ i.message }}</td></tr> }
        </tbody></table></div>
      } @else { <div class="empty">Nothing imported through the API yet.</div> }
    </div>
  </div>`,
  styles: [`
    .slots{display:grid;grid-template-columns:1fr 1fr;gap:12px;margin:8px 0}@media(max-width:700px){.slots{grid-template-columns:1fr}}
    .drop{display:grid;gap:4px;place-items:center;text-align:center;border:2px dashed var(--line);border-radius:12px;padding:22px 12px;cursor:pointer;color:var(--mut)}
    .drop.has{border-style:solid;border-color:var(--good);background:rgba(30,138,90,.06)}.drop .ico{font-size:26px}.drop .file{color:var(--ink);font-weight:600;word-break:break-all}
    .actions{display:flex;gap:10px;align-items:center;margin:8px 0;flex-wrap:wrap}.grow{flex:1}.btn.primary{background:var(--brand);border-color:var(--brand);color:#fff}.btn.primary:disabled{opacity:.45;cursor:not-allowed}
    .drop.over,.drop:hover{border-color:var(--brand);background:rgba(232,89,12,.05)}.drop b{color:var(--ink)}
    .keyrow{display:flex;gap:10px;align-items:center;color:var(--mut);font-size:12.5px;margin-bottom:10px}
    .keyrow input{flex:1;border:1px solid var(--line);background:var(--bg);color:var(--ink);border-radius:8px;padding:6px 10px;font:inherit}
    .outcome{border:1px solid var(--line);border-left:4px solid var(--good);border-radius:8px;padding:8px 12px;margin-top:8px;display:grid;gap:6px}
    .outcome.bad{border-left-color:var(--bad)}
    .parsed{display:grid;grid-template-columns:repeat(3,1fr);gap:8px}.parsed small{display:block;color:var(--mut)}
    .chips{display:flex;gap:6px;flex-wrap:wrap;margin:8px 0}.pill.on{background:rgba(30,138,90,.15);color:var(--good)}
    pre{background:var(--bg);padding:10px;border-radius:8px;overflow:auto;font-size:11.5px;margin:8px 0}
    a{color:var(--brand);text-decoration:none}
  `]
})
export class Uploads implements OnInit {
  s = inject(Store); private data = inject(DataService);
  m2 = money2; num = num;
  st = signal<ServerStatus | null>(null); busy = signal(false); over = signal('');
  outcomes = signal<Outcome[]>([]); open = signal('');
  key = signal(localStorage.getItem('cb-admin-key') ?? ''); keyDraft = signal('');
  xlsx = signal<File | null>(null); pdfs = signal<File[]>([]);
  hasKey = computed(() => !!this.key());
  uploadLabel = computed(() => this.xlsx() && this.pdfs().length ? 'Upload workbook + ' + this.pdfs().length + ' invoice' + (this.pdfs().length > 1 ? 's' : '') : this.xlsx() ? 'Upload workbook' : 'Upload invoice' + (this.pdfs().length > 1 ? 's' : ''));
  live = computed(() => this.s.source() === 'api');
  docs = computed(() => this.s.ds()?.docs ?? []);
  imports = computed(() => this.s.ds()?.imports ?? []);
  totalSpend = computed(() => this.docs().reduce((a, d) => a + d.total, 0));
  totalTax = computed(() => this.docs().reduce((a, d) => a + d.tax, 0));
  endpoint = computed(() => this.s.apiBase() || 'https://<your-api-host>');
  sample = '{"externalId":"A-1001","timestamp":"2026-12-02T19:10:00","channel":"dine-in","subtotal":20.00,"tax":1.95,"total":21.95,"payments":[{"method":"card","amount":21.95}],"lines":[{"name":"Pani Puri","qty":2,"unitPrice":7.99}]}';

  vendorCfg = computed(() => { const m: Record<string, number> = {}; this.docs().forEach(d => m[d.vendor] = (m[d.vendor] || 0) + d.total); const e = Object.entries(m).sort((a, b) => b[1] - a[1]);
    return donut(e.map(x => x[0]), e.map(x => x[1]), [...PAL, '#868e96']); });
  monthCfg = computed<any>(() => { const m: Record<string, number> = {}; this.docs().forEach(d => { const k = (d.date || d.uploadedAt).slice(0, 7); m[k] = (m[k] || 0) + d.total; }); const ks = Object.keys(m).sort();
    return { type: 'bar', data: { labels: ks, datasets: [{ label: 'Invoiced', data: ks.map(k => m[k]), backgroundColor: PAL[1], borderRadius: 5 }] }, options: { plugins: { legend: { display: false }, tooltip: tipMoney }, scales: { x: xClean(), y: yMoney() } } }; });

  async ngOnInit() { if (this.live()) { try { this.st.set(await this.data.status()); } catch { /* API offline */ } } }
  saveKey() { const k = this.keyDraft().trim(); if (!k) return; localStorage.setItem('cb-admin-key', k); this.key.set(k); this.keyDraft.set(''); }
  forgetKey() { localStorage.removeItem('cb-admin-key'); this.key.set(''); }
  toggle(id: string) { this.open.set(this.open() === id ? '' : id); }
  stage(e: Event, slot: 'x' | 'p') { const i = e.target as HTMLInputElement; this.take([...(i.files ?? [])], slot); i.value = ''; }
  onDrop(e: DragEvent, slot: 'x' | 'p') { e.preventDefault(); this.over.set(''); if (this.live()) this.take([...(e.dataTransfer?.files ?? [])], slot); }
  private take(files: File[], slot: 'x' | 'p') {
    const ok = files.filter(f => slot === 'x' ? /\.xlsx$/i.test(f.name) : /\.pdf$/i.test(f.name));
    if (ok.length < files.length) this.outcomes.set([{ name: 'Wrong file type', ok: false, text: slot === 'x' ? 'This slot takes an Excel .xlsx workbook.' : 'This slot takes PDF invoices or receipts.' }]);
    else this.outcomes.set([]);
    if (slot === 'x') this.xlsx.set(ok[0] ?? this.xlsx()); else if (ok.length) this.pdfs.set(ok);
  }
  clearStaged() { this.xlsx.set(null); this.pdfs.set([]); }

  /** Sends the workbook first (it replaces the sales data), then each invoice, in one go. */
  async uploadStaged() {
    if (!this.key()) { this.outcomes.set([{ name: 'Admin key required', ok: false, text: 'Save the admin key once (below) and it is remembered on this device.' }]); return; }
    const queue = [...(this.xlsx() ? [this.xlsx()!] : []), ...this.pdfs()];
    this.busy.set(true); this.outcomes.set([]);
    let authFailed = false;
    for (const f of queue) {
      try { const r: UploadResult = await this.data.upload(f, this.key()); this.add({ name: f.name, ok: true, text: r.kind === 'workbook' ? 'Workbook imported: ' + r.message : 'Invoice read.', doc: r.document }); }
      catch (e: any) { this.add({ name: f.name, ok: false, text: e.message }); if (e.message === 'Wrong admin key.') { authFailed = true; break; } }
    }
    if (authFailed) this.forgetKey();   // a rejected key is dropped so the box reappears
    this.busy.set(false);
    if (this.outcomes().every(o => o.ok)) this.clearStaged();
    try { this.st.set(await this.data.status()); } catch { /* ignore */ }
  }
  private add(o: Outcome) { this.outcomes.update(a => [...a, o]); }

  async remove(d: Doc) {
    if (!confirm(`Delete "${d.vendor}" (${money2(d.total)})? This cannot be undone.`)) return;
    try { await this.data.deleteDocument(d.id, this.key()); } catch (e: any) { this.outcomes.set([{ name: d.vendor, ok: false, text: e.message }]); if (e.message === 'Wrong admin key.') this.forgetKey(); }
  }
}
