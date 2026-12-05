import { Component, computed, inject, signal } from '@angular/core';
import { Api } from '../core/api';
import { money2 } from '../core/analytics';

interface Product { id: number; name: string; category: string; price: number }
interface Receipt { orderNo: string; status: string; fulfilment: string; payment: string; subtotal: number; tax: number; total: number; tip: number; payable: number; name: string }
type TipMode = 'none' | '5' | '10' | '15' | 'custom';

/** The public online store: no login. Prices shown here are for display; the server re-prices every basket from its own product table. */
@Component({
  selector: 'app-shop',
  template: `
  <div class="shop">
    <header class="sh-top"><div class="sh-brand"><span class="logo">C</span><div><b>The Chaat Bar</b><small>Order online · McKinney, TX</small></div></div>
      <button class="sh-cart-btn" (click)="cartOpen.set(true)" aria-label="Open basket">Basket · {{ count() }}<b>{{ m(subtotal()) }}</b></button></header>

    @if (receipt(); as r) {
      <section class="sh-done" aria-live="polite">
        <div class="tick">✓</div><h1>Thank you, {{ r.name }}!</h1>
        <p>Your order number is <b>{{ r.orderNo }}</b>. We'll call your name when it's ready for {{ r.fulfilment === 'Dine-in' ? 'your table' : 'pickup' }}.</p>
        <div class="sh-sum"><div><span>Subtotal</span><b>{{ m(r.subtotal) }}</b></div><div><span>Tax</span><b>{{ m(r.tax) }}</b></div><div><span>Tip</span><b>{{ m(r.tip) }}</b></div><div class="tot"><span>{{ r.payment === 'online' ? 'Total paid' : 'Total to pay' }}</span><b>{{ m(r.payable) }}</b></div></div>
        <p class="note">{{ r.payment === 'online' ? 'Paid by card (demo checkout: no card was charged).' : 'Pay at the counter in cash when you collect your order' + (r.tip ? ', including your ' + m(r.tip) + ' tip.' : '.') }}</p>
        <button class="sh-btn" (click)="again()">Order something else</button>
      </section>
    } @else {
      <section class="sh-hero"><h1>Fresh chaat, made to order</h1><p>Pick your favourites, choose pickup or dine-in, and we'll have it ready.</p></section>
      @if (loadError()) { <div class="sh-err">{{ loadError() }} <button class="sh-link" (click)="load()">Try again</button></div> }
      @else if (!items().length && loading()) { <p class="sh-muted">Loading the menu…</p> }
      <div class="sh-cats" role="tablist" aria-label="Menu categories">
        <button [class.on]="cat() === ''" (click)="cat.set('')">All</button>
        @for (c of cats(); track c) { <button [class.on]="cat() === c" (click)="cat.set(c)">{{ c }}</button> }
      </div>
      <div class="sh-grid">
        @for (p of shown(); track p.id) {
          <article class="sh-item"><div><h3>{{ p.name }}</h3><small>{{ p.category }}</small></div>
            <div class="sh-row"><b>{{ m(p.price) }}</b>
              @if (qty(p.id) === 0) { <button class="sh-add" (click)="add(p)">Add</button> }
              @else { <div class="sh-step"><button (click)="dec(p)" aria-label="Remove one">−</button><span>{{ qty(p.id) }}</span><button (click)="add(p)" aria-label="Add one">+</button></div> }
            </div></article>
        }
      </div>
    }

    @if (cartOpen() && !receipt()) {
      <div class="sh-back" (click)="cartOpen.set(false)"></div>
      <aside class="sh-cart" role="dialog" aria-modal="true" aria-label="Your basket">
        <div class="sh-cart-h"><h2>Your basket</h2><button (click)="cartOpen.set(false)" aria-label="Close">×</button></div>
        @if (!lines().length) { <p class="sh-muted">Your basket is empty. Add something tasty.</p> }
        @else {
          <ul class="sh-lines">@for (l of lines(); track l.p.id) { <li><span>{{ l.q }} × {{ l.p.name }}</span><b>{{ m(l.q * l.p.price) }}</b></li> }</ul>
          <fieldset class="tipbox"><legend>Add a tip</legend>
            <div class="tips" role="group" aria-label="Tip">
              @for (o of tipOptions; track o[0]) { <button type="button" [class.on]="tipMode() === o[0]" (click)="tipMode.set(o[0])">{{ o[1] }}@if (o[0] !== 'none' && o[0] !== 'custom') { <small>{{ m(percentTip(+o[0])) }}</small> }</button> }
            </div>
            @if (tipMode() === 'custom') { <label class="cust">Tip amount ($)<input inputmode="decimal" [value]="customTip()" (input)="customTip.set($any($event.target).value)" placeholder="0.00" aria-describedby="tiperr"></label> }
            @if (tipError()) { <div class="sh-err" id="tiperr" role="alert">{{ tipError() }}</div> }
          </fieldset>
          <div class="sh-sum"><div><span>Subtotal</span><b>{{ m(subtotal()) }}</b></div><div><span>Tax ({{ taxPct() }}%)</span><b>{{ m(tax()) }}</b></div><div><span>Tip</span><b>{{ m(tip()) }}</b></div><div class="tot"><span>Total to pay</span><b>{{ m(payable()) }}</b></div></div>
          <label>Your first name<input [value]="name()" (input)="name.set($any($event.target).value)" maxlength="40" autocomplete="given-name" placeholder="So we can call your order"></label>
          <fieldset><legend>How would you like it?</legend>
            <label class="opt"><input type="radio" name="f" [checked]="fulfil() === 'Pickup'" (change)="fulfil.set('Pickup')"> Pickup</label>
            <label class="opt"><input type="radio" name="f" [checked]="fulfil() === 'Dine-in'" (change)="fulfil.set('Dine-in')"> Dine-in</label></fieldset>
          <fieldset><legend>Payment</legend>
            <label class="opt"><input type="radio" name="p" [checked]="pay() === 'online'" (change)="pay.set('online')"> Pay now by card (demo checkout)</label>
            <label class="opt"><input type="radio" name="p" [checked]="pay() === 'pickup'" (change)="pay.set('pickup')"> Pay at the counter in cash</label>
            @if (pay() === 'online') { <small class="sh-muted">Demo only: no card details are asked for and nothing is charged.</small> }</fieldset>
          <label>Note for the kitchen (optional)<textarea [value]="note()" (input)="note.set($any($event.target).value)" maxlength="200" rows="2"></textarea></label>
          @if (error()) { <div class="sh-err" role="alert">{{ error() }}</div> }
          <button class="sh-btn" [disabled]="placing() || !!tipError()" (click)="place()">{{ placing() ? 'Placing order…' : 'Place order · ' + m(payable()) }}</button>
        }
      </aside>
    }
  </div>`,
  styles: [`
    :host{display:block;background:#faf6ef;color:#2a211a;min-height:100vh;font:15px/1.5 Inter,system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
    .shop{max-width:1040px;margin:0 auto;padding:0 18px 80px}
    .sh-top{display:flex;justify-content:space-between;align-items:center;padding:16px 0;gap:12px}
    .sh-brand{display:flex;gap:10px;align-items:center}.sh-brand small{display:block;color:#7a6d60;font-size:12px}
    .logo{width:38px;height:38px;border-radius:10px;background:#e8590c;color:#fff;display:grid;place-items:center;font-weight:800;font-size:19px}
    .sh-cart-btn{border:0;background:#2a211a;color:#fff;padding:10px 16px;border-radius:999px;font:inherit;cursor:pointer;display:flex;gap:10px;align-items:center}
    .sh-hero{padding:18px 0 8px}.sh-hero h1{font-size:30px;margin:0 0 4px;letter-spacing:-.02em}.sh-hero p{margin:0;color:#6f6256}
    .sh-cats{display:flex;gap:8px;flex-wrap:wrap;margin:16px 0}.sh-cats button{border:1px solid #e3d9c9;background:#fff;border-radius:999px;padding:6px 14px;font:inherit;cursor:pointer;color:#2a211a}
    .sh-cats button.on{background:#e8590c;border-color:#e8590c;color:#fff}
    .sh-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(260px,1fr));gap:12px}
    .sh-item{background:#fff;border:1px solid #eadfcd;border-radius:14px;padding:14px 16px;display:flex;flex-direction:column;justify-content:space-between;gap:12px;min-height:110px}
    .sh-item h3{margin:0;font-size:15px}.sh-item small{color:#8a7b6a}
    .sh-row{display:flex;justify-content:space-between;align-items:center}
    .sh-add{border:1px solid #e8590c;color:#e8590c;background:#fff;border-radius:999px;padding:5px 18px;font:inherit;font-weight:600;cursor:pointer}
    .sh-add:hover{background:#e8590c;color:#fff}
    .sh-step{display:flex;align-items:center;gap:10px;background:#faf0e4;border-radius:999px;padding:2px}
    .sh-step button{width:30px;height:30px;border-radius:50%;border:0;background:#e8590c;color:#fff;font-size:18px;cursor:pointer}.sh-step span{min-width:18px;text-align:center;font-weight:600}
    .sh-back{position:fixed;inset:0;background:rgba(30,20,10,.45);z-index:20}
    .sh-cart{position:fixed;top:0;right:0;bottom:0;width:min(420px,100%);background:#fff;z-index:21;padding:18px 20px;overflow:auto;display:flex;flex-direction:column;gap:12px}
    .sh-cart-h{display:flex;justify-content:space-between;align-items:center}.sh-cart-h h2{margin:0;font-size:19px}.sh-cart-h button{border:0;background:none;font-size:26px;cursor:pointer;color:#6f6256}
    .sh-lines{list-style:none;margin:0;padding:0}.sh-lines li{display:flex;justify-content:space-between;gap:10px;padding:7px 0;border-bottom:1px solid #f0e8da}
    .sh-sum div{display:flex;justify-content:space-between;padding:3px 0;color:#6f6256}.sh-sum .tot{color:#2a211a;font-size:17px;font-weight:700;border-top:1px solid #eadfcd;margin-top:4px;padding-top:8px}
    label{display:flex;flex-direction:column;gap:4px;font-size:13px;color:#6f6256}
    input:not([type=radio]),textarea{border:1px solid #dccfba;border-radius:10px;padding:9px 11px;font:inherit;color:#2a211a;background:#fff}
    fieldset{border:1px solid #eadfcd;border-radius:10px;padding:8px 12px;margin:0;display:flex;flex-direction:column;gap:2px}legend{font-size:13px;color:#6f6256;padding:0 4px}
    .opt{flex-direction:row;align-items:center;gap:8px;color:#2a211a;font-size:14px}
    .sh-btn{border:0;background:#e8590c;color:#fff;font:inherit;font-weight:700;padding:13px 18px;border-radius:12px;cursor:pointer}.sh-btn:disabled{opacity:.6;cursor:wait}
    .sh-err{background:#fdecec;color:#a61b1b;border-radius:10px;padding:10px 12px;font-size:13.5px}.sh-link{border:0;background:none;color:#a61b1b;text-decoration:underline;cursor:pointer;font:inherit}
    .sh-muted{color:#8a7b6a;font-size:13px}
    .sh-done{max-width:460px;margin:40px auto;text-align:center;display:flex;flex-direction:column;gap:12px;align-items:stretch}
    .sh-done .tick{width:64px;height:64px;border-radius:50%;background:#1e8a5a;color:#fff;font-size:34px;display:grid;place-items:center;margin:0 auto}
    .tipbox{gap:8px}.tips{display:grid;grid-template-columns:repeat(5,1fr);gap:6px}.tips button{border:1px solid #dccfba;background:#fff;border-radius:10px;padding:7px 2px;font:inherit;font-size:13px;cursor:pointer;color:#2a211a;display:flex;flex-direction:column;align-items:center}
    .tips button small{color:#8a7b6a;font-size:11px}.tips button.on{background:#e8590c;border-color:#e8590c;color:#fff}.tips button.on small{color:#ffe7d6}.cust{margin-top:2px}
    .sh-done h1{margin:0}.sh-done .note{color:#8a7b6a;font-size:13px}
  `]
})
export class Shop {
  private api = inject(Api); m = money2;
  items = signal<Product[]>([]); loading = signal(true); loadError = signal(''); cat = signal('');
  cart = signal<Record<number, number>>({}); cartOpen = signal(false);
  tipMode = signal<TipMode>('none'); customTip = signal(''); tipOptions: [TipMode, string][] = [['none', 'No tip'], ['5', '5%'], ['10', '10%'], ['15', '15%'], ['custom', 'Custom']];
  name = signal(''); fulfil = signal<'Pickup' | 'Dine-in'>('Pickup'); pay = signal<'online' | 'pickup'>('online'); note = signal('');
  placing = signal(false); error = signal(''); receipt = signal<Receipt | null>(null); taxPct = signal(8.25);
  cats = computed(() => [...new Set(this.items().map(i => i.category))].sort());
  shown = computed(() => this.cat() ? this.items().filter(i => i.category === this.cat()) : this.items());
  lines = computed(() => this.items().filter(p => (this.cart()[p.id] ?? 0) > 0).map(p => ({ p, q: this.cart()[p.id] })));
  count = computed(() => this.lines().reduce((n, l) => n + l.q, 0));
  subtotal = computed(() => this.lines().reduce((s, l) => s + l.q * l.p.price, 0));
  /** Money is worked in whole cents so the preview rounds exactly like the server (half up). */
  private cents = computed(() => Math.round(this.subtotal() * 100));
  tax = computed(() => Math.floor((this.cents() * Math.round(this.taxPct() * 100) + 5000) / 10000) / 100);
  total = computed(() => (this.cents() + Math.round(this.tax() * 100)) / 100);
  percentTip(pct: number) { return Math.floor((this.cents() * pct + 50) / 100) / 100; }
  /** The custom amount typed by the customer, or null when it is empty or not a valid money amount. */
  private customValue = computed<number | null>(() => { const t = this.customTip().trim().replace(/^\$/, ''); return /^\d{1,3}(\.\d{1,2})?$|^\d{1,3}\.$/.test(t) && +t <= 500 ? +t : null; });
  tipError = computed(() => this.tipMode() === 'custom' && this.customTip().trim() !== '' && this.customValue() === null ? 'Enter a tip from $0 to $500 with at most 2 decimals.' : '');
  tip = computed(() => { const m = this.tipMode(); return m === 'none' ? 0 : m === 'custom' ? (this.customValue() ?? 0) : this.percentTip(+m); });
  payable = computed(() => Math.round((this.total() + this.tip()) * 100) / 100);
  constructor() { document.title = 'Order online · The Chaat Bar'; void this.load(); }
  qty(id: number) { return this.cart()[id] ?? 0; }
  add(p: Product) { this.cart.update(c => ({ ...c, [p.id]: Math.min(20, (c[p.id] ?? 0) + 1) })); }
  dec(p: Product) { this.cart.update(c => { const n = { ...c }; if ((n[p.id] ?? 0) <= 1) delete n[p.id]; else n[p.id]--; return n; }); }
  async load() {
    this.loading.set(true); this.loadError.set('');
    try { const r = await this.api.get<{ items: Product[]; taxPercent: number }>('/api/shop/menu'); this.items.set(r.items.map(i => ({ ...i, price: Number(i.price) }))); this.taxPct.set(Number(r.taxPercent)); }
    catch (e) { this.loadError.set(Api.message(e, 'We could not load the menu.')); }
    finally { this.loading.set(false); }
  }
  async place() {
    this.error.set('');
    if (!this.name().trim()) { this.error.set('Please enter your first name.'); return; }
    this.placing.set(true);
    try {
      const r = await this.api.post<Receipt>('/api/shop/orders', { name: this.name(), fulfilment: this.fulfil(), payment: this.pay(), note: this.note(), tipMode: this.tipMode(), tipAmount: this.tipMode() === 'custom' ? (this.customValue() ?? 0) : null, items: this.lines().map(l => ({ productId: l.p.id, qty: l.q })) });
      this.receipt.set({ ...r, subtotal: Number(r.subtotal), tax: Number(r.tax), total: Number(r.total), tip: Number(r.tip), payable: Number(r.payable) }); this.cart.set({}); this.tipMode.set('none'); this.customTip.set(''); this.cartOpen.set(false); window.scrollTo(0, 0);
    } catch (e) { this.error.set(Api.message(e, 'We could not place your order. Please try again.')); }
    finally { this.placing.set(false); }
  }
  again() { this.receipt.set(null); this.note.set(''); }
}
