import { Component, OnDestroy, computed, effect, inject, signal, untracked } from '@angular/core';
import { DatePipe, DecimalPipe, NgClass } from '@angular/common';
import { HttpEventType } from '@angular/common/http';
import { Api, PosLog, PosStatus, UploadRow } from '../core/api';
import { Store } from '../core/store';
import { Toasts } from '../shared/toast';

type State = 'queued' | 'uploading' | 'processing' | 'done' | 'error';
interface QItem { key: number; file: File; kind: 'EXCEL' | 'PDF'; state: State; progress: number; message?: string; status?: UploadRow['status']; since?: number; elapsed?: number }

const STATUS_LABEL: Record<string, string> = { UPLOADED: 'Uploaded', PROCESSING: 'Processing', COMPLETED: 'Completed', COMPLETED_WITH_WARNINGS: 'Completed with warnings', FAILED: 'Failed' };
const kindOf = (n: string): 'EXCEL' | 'PDF' | null => /\.(xlsx|xls)$/i.test(n) ? 'EXCEL' : /\.pdf$/i.test(n) ? 'PDF' : null;
const size = (b: number) => b > 1048576 ? (b / 1048576).toFixed(1) + ' MB' : Math.max(1, Math.round(b / 1024)) + ' KB';

@Component({
  selector: 'app-uploads', imports: [DatePipe, DecimalPipe, NgClass],
  template: `
  <div class="grid">
    <div class="card c7">
      <h3>Upload files</h3>
      <div class="sub">Excel POS workbooks (.xlsx, .xls) add or update sales records · Invoice PDFs go to the invoice ledger. Drop both kinds together.</div>
      <label class="drop" [class.over]="over()" (dragover)="$event.preventDefault(); over.set(true)" (dragleave)="over.set(false)" (drop)="onDrop($event)">
        <input type="file" accept=".xlsx,.xls,.pdf,application/pdf" multiple hidden (change)="pick($event)" [disabled]="busy()">
        <span class="ico">⇪</span><b>Drag &amp; drop files here, or click to browse</b>
        <span>Excel workbooks and PDF invoices · up to {{ maxMb }} MB each · several files at once</span>
      </label>

      @if (queue().length) {
        <ul class="queue">
          @for (q of queue(); track q.key) {
            <li [ngClass]="q.state">
              <span class="ico2">{{ q.kind === 'EXCEL' ? '📊' : '🧾' }}</span>
              <div class="qmain"><b>{{ q.file.name }}</b><small>{{ q.kind === 'EXCEL' ? 'Excel workbook' : 'Invoice PDF' }} · {{ fmt(q.file.size) }}</small>
                @if (q.state === 'uploading') { <div class="bar"><i [style.width.%]="q.progress"></i></div> }
                @if (q.state === 'processing') { <div class="bar indet"><i></i></div> }
                @if (q.message) { <small [class.err]="q.state === 'error' || q.status === 'FAILED'">{{ q.message }}</small> }</div>
              <span class="pill" [ngClass]="'qs-' + q.state">{{ stateLabel(q) }}</span>
              @if (q.state === 'queued' && !busy()) { <button class="btn" (click)="remove(q)" aria-label="Remove">✕</button> }
            </li>
          }
        </ul>
        <div class="actions">
          <button class="btn primary" (click)="uploadAll()" [disabled]="busy() || !pending()">{{ busy() ? 'Uploading…' : 'Upload ' + pending() + ' file' + (pending() === 1 ? '' : 's') }}</button>
          <button class="btn" (click)="clearFinished()" [disabled]="busy()">Clear list</button>
        </div>
      }
    </div>

    <div class="card c5">
      <div class="head"><div><h3>POS synchronization</h3><div class="sub">Live orders from your point-of-sale system</div></div>
        <button class="btn" (click)="syncNow()" [disabled]="syncing()">{{ syncing() ? 'Syncing…' : 'Sync now' }}</button></div>
      @if (pos(); as p) {
        <div class="chips"><span class="pill" [ngClass]="'ps-' + p.status">{{ p.status === 'CONNECTED' ? 'Connected' : p.status === 'ERROR' ? 'Error' : 'Not connected' }}</span>
          <span class="pill" [class.on]="p.webhookConfigured">Webhook {{ p.webhookConfigured ? 'enabled' : 'not configured' }}</span></div>
        <dl class="kvl">
          <dt>Last successful sync</dt><dd>{{ p.last_success_at ? (p.last_success_at | date: 'MMM d, y · h:mm a') : 'Never' }}</dd>
          <dt>Last received transaction</dt><dd>{{ p.last_event_at ? (p.last_event_at | date: 'MMM d, y · h:mm a') : '—' }}</dd>
          <dt>Live orders synchronized</dt><dd>{{ p.syncedOrders | number }}</dd>
          <dt>Historical orders (Excel)</dt><dd>{{ p.historicalOrders | number }}</dd>
          <dt>Failed deliveries</dt><dd [class.err]="p.recentFailures > 0">{{ p.failed_count | number }} total · {{ p.recentFailures }} awaiting retry</dd>
        </dl>
        @if (p.last_error) { <div class="form-error">{{ p.last_error }}</div> }
        @if (!p.webhookConfigured) { <div class="form-warn">The webhook is switched off until <code>POS_WEBHOOK_SECRET</code> is set on the server.</div> }
      } @else { <div class="skeleton" style="height:150px"></div> }
    </div>

    <div class="card c12">
      <div class="head"><div><h3>Upload history</h3><div class="sub">Every file, with what was imported, skipped as duplicates, or failed</div></div>
        <div class="tools"><input type="search" placeholder="Search file…" aria-label="Search uploads" [value]="hq()" (input)="hq.set($any($event.target).value)"></div></div>
      <div class="tablewrap" style="max-height:420px"><table><thead><tr><th>File</th><th>Type</th><th>Uploaded</th><th>Status</th><th>Imported</th><th>Skipped</th><th>Failed</th><th style="text-align:left">Details</th><th></th></tr></thead><tbody>
        @for (u of filteredHistory(); track u.id) {
          <tr><td><b>{{ u.fileName }}</b><br><small style="color:var(--mut)">{{ fmt(u.sizeBytes) }}</small></td><td>{{ u.fileType === 'EXCEL' ? 'Excel' : 'PDF' }}</td><td>{{ u.uploadedAt | date: 'MMM d, h:mm a' }}</td>
            <td><span class="pill" [ngClass]="'up-' + u.status">{{ statusLabel(u.status) }}</span></td><td>{{ u.imported | number }}</td><td>{{ u.skipped | number }}</td><td [class.err]="u.failed > 0">{{ u.failed | number }}</td>
            <td class="detail" [title]="u.message ?? ''">{{ u.message || '—' }}</td>
            <td>@if (u.retryable) { <button class="btn" (click)="retry(u)">Retry</button> }</td></tr>
        } @empty { <tr><td colspan="9" class="empty">{{ loadingHistory() ? 'Loading…' : 'Nothing has been uploaded yet.' }}</td></tr> }
      </tbody></table></div>
    </div>

    <div class="card c12">
      <h3>Synchronization log</h3><div class="sub">Each delivery from the POS, newest first. Failed events keep their data so they can be retried.</div>
      <div class="tablewrap" style="max-height:320px"><table><thead><tr><th>Received</th><th>Via</th><th>Status</th><th>Orders</th><th>Accepted</th><th>Duplicates</th><th>Failed</th><th style="text-align:left">Error</th><th></th></tr></thead><tbody>
        @for (l of logs(); track l.id) {
          <tr><td>{{ l.received_at | date: 'MMM d, h:mm:ss a' }}</td><td>{{ l.kind.toLowerCase() }}</td><td><span class="pill" [ngClass]="'ls-' + l.status">{{ l.status.toLowerCase() }}</span></td>
            <td>{{ l.orders_received }}</td><td>{{ l.accepted }}</td><td>{{ l.duplicates }}</td><td [class.err]="l.failed > 0">{{ l.failed }}</td><td class="detail" [title]="l.error ?? ''">{{ l.error || '—' }}</td>
            <td>@if (l.retryable) { <button class="btn" (click)="retryLog(l)">Retry</button> }</td></tr>
        } @empty { <tr><td colspan="9" class="empty">No POS deliveries yet. Once your POS posts orders to the webhook they appear here.</td></tr> }
      </tbody></table></div>
    </div>

    <div class="card c12">
      <h3>Connect your POS</h3><div class="sub">Orders pushed here appear in the dashboard immediately and are kept separate from historical Excel data.</div>
      <ol class="steps">
        <li>Set <code>POS_WEBHOOK_SECRET</code> on the server (a long random value) and give the same value to your POS or integration tool.</li>
        <li>Have the POS send each completed order as JSON to <code>{{ endpoint() }}</code> with the header <code>X-Pos-Signature: sha256=&lt;HMAC-SHA256 of the body using the secret&gt;</code> (or <code>X-Api-Key</code> if it cannot sign).</li>
        <li>Orders are matched on <code>externalId</code>: retries and re-deliveries never create duplicates, and a changed order updates the original.</li>
        <li>If your POS only exports files, set <code>POS_IMPORT_DIR</code>: workbooks, invoice PDFs and order <code>.json</code> files dropped there are imported automatically.</li>
      </ol>
      <pre>{{ sample }}</pre>
      <small style="color:var(--mut)">This connects to any POS that can send JSON. A direct integration with a specific vendor (Square, Toast, Clover…) needs that vendor's API documentation and credentials.</small>
    </div>
  </div>`,
  styles: [`
    .drop{display:grid;gap:4px;place-items:center;text-align:center;border:2px dashed var(--line);border-radius:12px;padding:26px 14px;cursor:pointer;color:var(--mut);margin:10px 0}
    .drop.over,.drop:hover{border-color:var(--brand);background:rgba(232,89,12,.05)}.drop b{color:var(--ink)}.drop .ico{font-size:28px;color:var(--brand)}
    .queue{list-style:none;margin:6px 0;padding:0;display:grid;gap:8px}
    .queue li{display:flex;gap:10px;align-items:center;border:1px solid var(--line);border-left:4px solid var(--line);border-radius:10px;padding:8px 12px}
    .queue li.done{border-left-color:var(--good)}.queue li.error{border-left-color:var(--bad)}.queue li.uploading,.queue li.processing{border-left-color:var(--brand)}
    .qmain{flex:1;min-width:0;display:grid;gap:2px}.qmain b{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.qmain small{color:var(--mut)}.qmain small.err,.err{color:var(--bad)}
    .bar.indet i{width:35%;animation:slide 1.2s ease-in-out infinite}@keyframes slide{0%{margin-left:-35%}100%{margin-left:100%}}
    .ico2{font-size:22px}.actions{display:flex;gap:10px;align-items:center;margin-top:10px;flex-wrap:wrap}
    .chips{display:flex;gap:6px;flex-wrap:wrap;margin:8px 0}
    .kvl{display:grid;grid-template-columns:1fr auto;gap:6px 14px;margin:8px 0}.kvl dt{color:var(--mut)}.kvl dd{margin:0;text-align:right;font-weight:600}
    .steps{margin:10px 0;padding-left:20px;display:grid;gap:6px}code{background:var(--bg);padding:1px 5px;border-radius:5px;font-size:12px}
    pre{background:var(--bg);padding:10px;border-radius:8px;overflow:auto;font-size:11.5px;margin:8px 0}
    td.detail{text-align:left;white-space:normal;max-width:420px;color:var(--mut);font-size:12.5px}
  `]
})
export class Uploads implements OnDestroy {
  private api = inject(Api); private store = inject(Store); private toasts = inject(Toasts);
  fmt = size; maxMb = 40;
  over = signal(false); busy = signal(false); syncing = signal(false);
  queue = signal<QItem[]>([]); pending = computed(() => this.queue().filter(q => q.state === 'queued').length);
  history = signal<UploadRow[]>([]); hq = signal(''); loadingHistory = signal(true);
  pos = signal<PosStatus | null>(null); logs = signal<PosLog[]>([]);
  private key = 0; private timer?: ReturnType<typeof setInterval>;
  endpoint = computed(() => `${this.store.apiBase() || location.origin}/api/pos/orders`);
  sample = `{"externalId":"A-1001","timestamp":"2026-12-02T19:10:00","channel":"dine-in","status":"Paid","subtotal":20.00,"tax":1.65,"total":21.65,"tip":0,
 "payments":[{"method":"card","amount":21.65}],"lines":[{"name":"Pani Puri","category":"Chaat","qty":2,"unitPrice":7.99}]}`;

  constructor() {
    effect(() => { this.store.uploadsTick(); untracked(() => void this.loadHistory()); });
    effect(() => { this.store.dataTick(); untracked(() => void this.loadPos()); });
    void this.loadPos();
    this.timer = setInterval(() => { if (this.history().some(u => u.status === 'UPLOADED' || u.status === 'PROCESSING')) void this.loadHistory(); }, 3000);   // safety net if the live stream is down
  }
  ngOnDestroy() { clearInterval(this.timer); }

  statusLabel = (s: string) => STATUS_LABEL[s] ?? s;
  stateLabel(q: QItem) { return q.state === 'queued' ? 'Ready' : q.state === 'uploading' ? q.progress + '%' : q.state === 'processing' ? 'Processing ' + (q.elapsed ?? 0) + 's' : q.state === 'error' ? 'Failed' : q.status ? this.statusLabel(q.status) : 'Done'; }
  filteredHistory = computed(() => { const q = this.hq().toLowerCase(); return q ? this.history().filter(u => u.fileName.toLowerCase().includes(q)) : this.history(); });

  pick(e: Event) { const i = e.target as HTMLInputElement; this.add([...(i.files ?? [])]); i.value = ''; }
  onDrop(e: DragEvent) { e.preventDefault(); this.over.set(false); this.add([...(e.dataTransfer?.files ?? [])]); }
  remove(q: QItem) { this.queue.update(a => a.filter(x => x !== q)); }
  clearFinished() { this.queue.update(a => a.filter(q => q.state === 'queued' || q.state === 'uploading' || q.state === 'processing')); }

  private add(files: File[]) {
    const rejected: string[] = [];
    for (const f of files) {
      const kind = kindOf(f.name);
      if (!kind) { rejected.push(f.name + ' (only .xlsx, .xls and .pdf are accepted)'); continue; }
      if (f.size > this.maxMb * 1048576) { rejected.push(f.name + ` (over ${this.maxMb} MB)`); continue; }
      if (f.size === 0) { rejected.push(f.name + ' (empty file)'); continue; }
      this.queue.update(a => [...a, { key: ++this.key, file: f, kind, state: 'queued', progress: 0 }]);
    }
    if (rejected.length) this.toasts.error('Not added: ' + rejected.join('; '));
  }

  /** Workbook first (it supplies the sales data), then invoices; each file has its own progress and result. */
  async uploadAll() {
    this.busy.set(true);
    const todo = this.queue().filter(q => q.state === 'queued').sort((a, b) => (a.kind === 'EXCEL' ? 0 : 1) - (b.kind === 'EXCEL' ? 0 : 1));
    await Promise.all(todo.map(q => this.send(q)));
    this.busy.set(false);
    const ok = todo.filter(q => q.state === 'done' && q.status !== 'FAILED').length, bad = todo.length - ok;
    if (ok) this.toasts.ok(`${ok} file${ok === 1 ? '' : 's'} processed`); if (bad) this.toasts.error(`${bad} file${bad === 1 ? '' : 's'} had problems. See the list for details.`);
    void this.loadHistory();
  }

  private patch(q: QItem, p: Partial<QItem>) { this.queue.update(a => a.map(x => x === q ? Object.assign(x, p) : x)); Object.assign(q, p); }

  private send(q: QItem): Promise<void> {
    return new Promise(resolve => {
      const body = new FormData(); body.append('file', q.file);
      this.patch(q, { state: 'uploading', progress: 0, message: undefined });
      this.api.client.post<UploadRow>(this.api.endpoint('/api/uploads'), body, { reportProgress: true, observe: 'events' }).subscribe({
        next: ev => {
          if (ev.type === HttpEventType.UploadProgress && ev.total) this.patch(q, { progress: Math.round(ev.loaded / ev.total * 100) });
          else if (ev.type === HttpEventType.Response) { this.patch(q, { state: 'processing', progress: 100, since: Date.now(), message: 'Waiting to be processed…' }); void this.watch(q, ev.body!.id).then(resolve); }
        },
        error: e => { this.patch(q, { state: 'error', message: Api.message(e, 'Upload failed.') }); resolve(); }
      });
    });
  }

  /** Follows one upload through UPLOADED → PROCESSING → a final status. */
  private async watch(q: QItem, id: number) {
    for (let i = 0; i < 600; i++) {
      try {
        const u = await this.api.get<UploadRow>(`/api/uploads/${id}`);
        if (u.status !== 'UPLOADED' && u.status !== 'PROCESSING') { this.patch(q, { state: u.status === 'FAILED' ? 'error' : 'done', status: u.status, message: u.message ?? undefined, elapsed: Math.round((Date.now() - (q.since ?? Date.now())) / 1000) }); return; }
        this.patch(q, { message: u.message ?? 'Waiting to be processed…', elapsed: Math.round((Date.now() - (q.since ?? Date.now())) / 1000) });
      } catch { /* keep trying */ }
      await new Promise(r => setTimeout(r, 1000));
    }
    this.patch(q, { state: 'error', message: 'Still processing after 10 minutes. Check the upload history later.' });
  }

  async loadHistory() {
    try { this.history.set(await this.api.get<UploadRow[]>('/api/uploads')); } catch (e) { this.toasts.error(Api.message(e, 'Could not load the upload history.')); }
    finally { this.loadingHistory.set(false); }
  }
  async loadPos() {
    try { const [s, l] = await Promise.all([this.api.get<PosStatus>('/api/pos/status'), this.api.get<PosLog[]>('/api/pos/logs', { limit: 50 })]); this.pos.set(s); this.logs.set(l); }
    catch { /* panel shows its skeleton / empty state */ }
  }

  async retry(u: UploadRow) { try { await this.api.post(`/api/uploads/${u.id}/retry`); this.toasts.info('Retrying ' + u.fileName); void this.loadHistory(); } catch (e) { this.toasts.error(Api.message(e)); } }
  async retryLog(l: PosLog) {
    try { const r = await this.api.post<{ status: string; accepted: number }>(`/api/pos/logs/${l.id}/retry`); r.status === 'FAILED' ? this.toasts.error('The retry failed again.') : this.toasts.ok(`Retry finished: ${r.accepted} order(s) accepted`); void this.loadPos(); }
    catch (e) { this.toasts.error(Api.message(e)); }
  }
  async syncNow() {
    this.syncing.set(true);
    try { const r = await this.api.post<{ processed: number }>('/api/pos/sync'); this.toasts.ok(`Sync finished: ${r.processed} item(s) processed`); void this.loadPos(); }
    catch (e) { this.toasts.info(Api.message(e, 'Sync is not available.')); } finally { this.syncing.set(false); }
  }
}
