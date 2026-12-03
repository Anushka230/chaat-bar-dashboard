import { Component, computed, signal } from '@angular/core';
import { DatePipe, DecimalPipe, NgClass } from '@angular/common';
import { money2 } from '../core/analytics';

interface CardRow { date: number; card: string; auth: string; entry: string; input: string; terminal: string; amount: number; voided: boolean }
const SHEET = 'Full Card Trans Data', KEY = 'chaatbar-card-transactions-v1', PAGE = 10;

/**
 * Credit card transactions from the card processor's "Merchant Report with Details" workbook (sheet "Full Card Trans Data").
 * The file is read in this browser and kept in this browser's storage only; it is not sent to the server.
 * Card numbers are shown as the processor masks them (first 6 and last 4 digits); a full number, if one ever appears, is masked before it is kept.
 */
@Component({
  selector: 'app-cards', imports: [DatePipe, DecimalPipe, NgClass],
  template: `
  <div class="card">
    <div class="head"><div><h3>Credit card transactions</h3>
      <div class="sub">Upload the card processor’s transaction workbook (the one with a “Full Card Trans Data” sheet). It is read in your browser and not sent anywhere.</div></div>
      <div class="actions"><label class="btn primary" style="cursor:pointer">Upload card transaction sheet<input type="file" accept=".xlsx,.xls" hidden (change)="pick($event)"></label>
        @if (rows().length) { <button class="btn" (click)="clear()">Remove data</button> }</div></div>
    @if (error()) { <div class="form-error" role="alert">{{ error() }}</div> }
    @if (busy()) { <p class="sub">Reading the workbook…</p> }
    @if (!rows().length && !busy() && !error()) { <div class="empty">No card transactions yet. Click <b>Upload card transaction sheet</b> and choose your workbook.</div> }
    @if (rows().length) {
      <p class="sub">{{ view().count | number }} transactions · {{ m2(view().amount) }} charged (voided excluded) · {{ view().cards | number }} different cards · {{ view().voided | number }} voided · {{ file() }}</p>
      <form class="filters-row" (submit)="$event.preventDefault()">
        <input type="search" placeholder="Search card number or auth code…" aria-label="Search card number or auth code" [value]="q()" (input)="q.set($any($event.target).value); page.set(0)">
        <label>From <input type="date" [value]="from()" (change)="from.set($any($event.target).value); page.set(0)"></label>
        <label>To <input type="date" [value]="to()" (change)="to.set($any($event.target).value); page.set(0)"></label>
        <select aria-label="Voided" [value]="voided()" (change)="voided.set($any($event.target).value); page.set(0)"><option value="">Voided and not</option><option value="N">Not voided</option><option value="Y">Voided only</option></select>
        <button class="btn" type="button" (click)="reset()">Reset</button>
      </form>
      <div class="tablewrap" style="max-height:none"><table>
        <thead><tr><th>Date</th><th>Card number</th><th>Auth code</th><th>Entry</th><th>Input</th><th>Terminal</th><th>Status</th><th style="text-align:right">Amount</th></tr></thead>
        <tbody>
          @for (t of slice(); track $index) {
            <tr><td>{{ t.date | date: 'MMM d, y' }}</td><td><b>{{ t.card }}</b></td><td>{{ t.auth }}</td><td>{{ t.entry }}</td><td>{{ t.input }}</td><td>{{ t.terminal }}</td>
              <td><span class="pill" [ngClass]="t.voided ? 'st-Cancelled' : 'st-Paid'">{{ t.voided ? 'Voided' : 'Approved' }}</span></td><td style="text-align:right">{{ m2(t.amount) }}</td></tr>
          } @empty { <tr><td colspan="8" class="empty">No transactions match these filters.</td></tr> }
        </tbody></table></div>
      <div class="pager"><span>Page {{ pageNo() + 1 }} of {{ pages() }}</span>
        <button class="btn" (click)="page.set(pageNo() - 1)" [disabled]="pageNo() === 0">‹ Previous</button>
        <button class="btn" (click)="page.set(pageNo() + 1)" [disabled]="pageNo() + 1 >= pages()">Next ›</button></div>
    }
  </div>`
})
export class Cards {
  m2 = money2;
  rows = signal<CardRow[]>([]); file = signal(''); error = signal(''); busy = signal(false);
  q = signal(''); from = signal(''); to = signal(''); voided = signal(''); page = signal(0);

  view = computed(() => {
    const q = this.q().trim().toLowerCase(), from = this.from() ? new Date(this.from() + 'T00:00:00').getTime() : -Infinity, to = this.to() ? new Date(this.to() + 'T23:59:59.999').getTime() : Infinity, v = this.voided();
    const rows = this.rows().filter(r => r.date >= from && r.date <= to && (!v || (v === 'Y') === r.voided) && (!q || r.card.toLowerCase().includes(q) || r.auth.toLowerCase().includes(q)));
    let amount = 0, voided = 0; const cards = new Set<string>();
    for (const r of rows) { if (r.voided) voided++; else amount += r.amount; cards.add(r.card); }
    return { rows, count: rows.length, amount, cards: cards.size, voided };
  });
  pages = computed(() => Math.max(1, Math.ceil(this.view().count / PAGE)));
  pageNo = computed(() => Math.min(this.page(), this.pages() - 1));
  slice = computed(() => this.view().rows.slice(this.pageNo() * PAGE, (this.pageNo() + 1) * PAGE).map(r => ({ ...r })));

  constructor() {
    try { const d = JSON.parse(localStorage.getItem(KEY) ?? 'null'); if (d) { this.file.set(d.file ?? ''); this.rows.set((d.rows as unknown[][]).map(a => ({ date: a[0] as number, card: a[1] as string, auth: a[2] as string, entry: a[3] as string, input: a[4] as string, terminal: a[5] as string, amount: a[6] as number, voided: !!a[7] }))); } } catch { /* nothing remembered */ }
  }

  static maskCard(raw: unknown) { const s = String(raw ?? '').replace(/\s+/g, ''); return /^\d{13,19}$/.test(s) ? s.slice(0, 6) + '......' + s.slice(-4) : s; }

  reset() { this.q.set(''); this.from.set(''); this.to.set(''); this.voided.set(''); this.page.set(0); }
  clear() { this.rows.set([]); this.file.set(''); this.error.set(''); try { localStorage.removeItem(KEY); } catch { /* ignore */ } }

  async pick(ev: Event) {
    const input = ev.target as HTMLInputElement, f = input.files?.[0]; if (!f) return;
    this.error.set(''); this.busy.set(true);
    try {
      const XLSX = await import('xlsx');
      const wb = XLSX.read(await f.arrayBuffer(), { type: 'array', cellDates: true });
      const name = wb.SheetNames.find(n => n.trim().toLowerCase() === SHEET.toLowerCase());
      if (!name) throw new Error(`This file has no "${SHEET}" sheet. Choose the card processor's transaction report.`);
      const raw = XLSX.utils.sheet_to_json<Record<string, unknown>>(wb.Sheets[name], { defval: null });
      const have = Object.keys(raw[0] ?? {}), missing = ['Cardholder Number', 'Tran Date', 'Tran Amt'].filter(c => !have.includes(c));
      if (missing.length) throw new Error(`The sheet is missing column(s): ${missing.join(', ')}.`);
      const toMs = (v: unknown) => v instanceof Date ? v.getTime() : typeof v === 'number' ? Math.round((v - 25569) * 86400 * 1000) : new Date(String(v)).getTime();
      const out: CardRow[] = [];
      for (const r of raw) {
        const card = Cards.maskCard(r['Cardholder Number']), d = toMs(r['Tran Date']); if (!card || isNaN(d)) continue;
        out.push({ date: d, card, auth: String(r['Auth Code'] ?? ''), entry: String(r['Entry Mode'] ?? ''), input: String(r['Input Method'] ?? ''), terminal: String(r['Terminal ID'] ?? ''), amount: Number(r['Tran Amt'] ?? 0), voided: String(r['Voided'] ?? '').toUpperCase() === 'Y' });
      }
      if (!out.length) throw new Error('No card transactions were found in the sheet.');
      out.sort((a, b) => b.date - a.date);
      this.rows.set(out); this.file.set(f.name); this.reset();
      try { localStorage.setItem(KEY, JSON.stringify({ file: f.name, rows: out.map(r => [r.date, r.card, r.auth, r.entry, r.input, r.terminal, r.amount, r.voided ? 1 : 0]) })); } catch { /* too big or blocked: not remembered after a refresh */ }
    } catch (e) { this.error.set((e as Error).message || 'Unable to read this file.'); }
    finally { this.busy.set(false); input.value = ''; }
  }
}
