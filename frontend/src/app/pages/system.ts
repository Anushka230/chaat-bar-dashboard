import { Component, inject, signal, computed, effect } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { Store } from '../core/store';
import { KpiComponent } from '../shared/ui';

interface Device { id: number; srNo: number | null; category: string; deviceType: string; description: string; hardwareType: string; external: boolean }
interface Devices { items: Device[]; summary: { total: number; external: number; internal: number; categories: number }; byCategory: { category: string; devices: number }[] }

/** The hardware that runs the shop, read from the "Merchant System Details" workbook. */
@Component({
  selector: 'app-system', imports: [KpiComponent, RouterLink],
  template: `
  @if (error()) { <div class="card empty-state"><h3>We couldn't load the device list</h3><p class="sub">{{ error() }}</p><button class="btn primary" (click)="load()">Try again</button></div> }
  @else if (d(); as d) {
    @if (!d.summary.total) {
      <div class="card empty-state"><h3>No devices yet</h3><p class="sub">Upload the "Merchant System Details" Excel file and your POS terminal, printers and other hardware will be listed here.</p><a class="btn primary" routerLink="/uploads">Go to Uploads &amp; POS</a></div>
    } @else {
      <div class="grid">
        <div class="c3"><app-kpi label="Devices" [value]="'' + d.summary.total" [note]="d.summary.categories + ' categories'" /></div>
        <div class="c3"><app-kpi label="External hardware" [value]="'' + d.summary.external" note="physical, plugged in" /></div>
        <div class="c3"><app-kpi label="Internal / virtual" [value]="'' + d.summary.internal" note="software printers and fax" /></div>
        <div class="c3"><app-kpi label="Receipt printer" [value]="receipt()" note="also used as the kitchen printer" /></div>
        <div class="card c12"><h3>System diagram</h3><div class="sub">How the devices connect to the POS terminal. Solid line = physical hardware, dashed = internal / virtual device. Built from the uploaded device list.</div>
          <svg class="net" viewBox="0 0 860 520" role="img" aria-label="Network diagram of the merchant system devices">
            @for (n of nodes(); track n.id) { <line [attr.x1]="hub().x" [attr.y1]="hub().y" [attr.x2]="n.x" [attr.y2]="n.y" [attr.stroke]="n.color" stroke-width="2" [attr.stroke-dasharray]="n.external ? null : '6 5'" opacity=".75" /> }
            @for (n of nodes(); track n.id) {
              <g [attr.transform]="'translate(' + (n.x - 98) + ',' + (n.y - 28) + ')'"><title>{{ n.type }} · {{ n.desc }} · {{ n.hw }}</title>
                <rect width="196" height="56" rx="10" class="nbox" [attr.stroke]="n.color" stroke-width="2" [attr.stroke-dasharray]="n.external ? null : '6 4'" />
                @if (n.icon) { <image [attr.href]="n.icon" x="6" y="6" width="44" height="44" /> }
                <text [attr.x]="n.icon ? 56 : 98" y="24" [attr.text-anchor]="n.icon ? 'start' : 'middle'" class="ntype">{{ short(n.type, n.icon ? 18 : 26) }}</text>
                <text [attr.x]="n.icon ? 56 : 98" y="42" [attr.text-anchor]="n.icon ? 'start' : 'middle'" class="ndesc">{{ short(n.desc, n.icon ? 21 : 30) }}</text></g> }
            <g [attr.transform]="'translate(' + (hub().x - 165) + ',' + (hub().y - 38) + ')'"><title>{{ hub().type }} · {{ hub().desc }}</title>
              <rect width="330" height="76" rx="14" fill="var(--brand)" />
              @if (hub().icon) { <rect x="8" y="8" width="60" height="60" rx="10" fill="#fff" /><image [attr.href]="hub().icon" x="10" y="10" width="56" height="56" /> }
              <text [attr.x]="hub().icon ? 80 : 165" y="33" [attr.text-anchor]="hub().icon ? 'start' : 'middle'" class="htype">{{ short(hub().type, 30) }}</text>
              <text [attr.x]="hub().icon ? 80 : 165" y="55" [attr.text-anchor]="hub().icon ? 'start' : 'middle'" class="hdesc">{{ short(hub().desc, 34) }}</text></g>
          </svg>
          <div class="legend">@for (c of cats(); track c.name) { <span><i [style.background]="c.color"></i>{{ c.name }}</span> }<span><i class="solid"></i>Physical</span><span><i class="dash"></i>Internal / virtual</span></div>
        </div>
        <div class="card c12"><h3>As seen on the POS computer</h3><div class="sub">Windows "Devices and Printers" on DESKTOP-F1JJ43R. The icons above are taken from this picture.</div>
          <img class="shot" src="devices/devices-and-printers.jpg" alt="Windows Devices and Printers window listing the POS computer, keyboard, mouse and six printers" loading="lazy"></div>
        @for (g of groups(); track g.category) {
          <div class="card c12"><h3>{{ g.category }} <small class="sub">· {{ g.rows.length }}</small></h3>
            <div style="overflow:auto"><table><thead><tr><th style="text-align:left">#</th><th></th><th style="text-align:left">Device type</th><th style="text-align:left">Description / details</th><th style="text-align:left">Hardware</th></tr></thead>
              <tbody>@for (r of g.rows; track r.id) { <tr><td style="text-align:left">{{ r.srNo ?? '–' }}</td><td style="width:44px;padding:4px 6px">@if (iconFor(r); as ic) { <img class="ic" [src]="ic" alt=""> }</td><td style="text-align:left;white-space:normal">{{ r.deviceType }}</td><td style="text-align:left;white-space:normal">{{ r.description }}</td>
                <td style="text-align:left"><span class="pill" [class.on]="r.external">{{ r.hardwareType }}</span></td></tr> }</tbody></table></div></div>
        }
      </div>
    }
  } @else { <div class="card skeleton" style="height:240px"></div> }`
  , styles: [`
    .shot{display:block;max-width:100%;width:640px;border:1px solid var(--line);border-radius:10px}.ic{width:34px;height:34px;border-radius:6px;background:#fff;display:block}
    .net{width:100%;height:auto;max-height:560px}.nbox{fill:var(--card)}
    .ntype{font:600 12px Inter,system-ui,sans-serif;fill:var(--ink)}.ndesc{font:11px Inter,system-ui,sans-serif;fill:var(--mut)}
    .htype{font:700 14px Inter,system-ui,sans-serif;fill:#fff}.hdesc{font:12px Inter,system-ui,sans-serif;fill:#fff;opacity:.9}
    .legend{display:flex;gap:16px;flex-wrap:wrap;font-size:12px;color:var(--mut);margin-top:6px}.legend span{display:flex;align-items:center;gap:6px}
    .legend i{width:12px;height:12px;border-radius:3px;display:inline-block}.legend i.solid{background:none;border-top:2px solid var(--mut);height:0;width:22px;border-radius:0}.legend i.dash{background:none;border-top:2px dashed var(--mut);height:0;width:22px;border-radius:0}
  `]
})
export class System {
  private api = inject(Api); private s = inject(Store);
  d = signal<Devices | null>(null); error = signal('');
  groups = computed(() => { const m = new Map<string, Device[]>(); for (const r of this.d()?.items ?? []) { if (!m.has(r.category)) m.set(r.category, []); m.get(r.category)!.push(r); } return [...m].map(([category, rows]) => ({ category, rows })); });
  receipt = computed(() => (this.d()?.items ?? []).find(r => /receipt printer/i.test(r.deviceType))?.description ?? '–');
  /** The picture of a device, cut from the Devices-and-Printers screenshot; matched on the description first, then the type. */
  iconFor(r: { deviceType: string; description: string }): string | null {
    const rules: [RegExp, string][] = [[/desktop-|smart system/i, 'pc'], [/keyboard/i, 'keyboard'], [/wlids|mouse/i, 'mouse'], [/cutepdf/i, 'cutepdf'], [/epson/i, 'epson'], [/(^|\s)fax(\s|$)/i, 'fax'],
      [/hpb57e39|envy/i, 'hp'], [/print to pdf/i, 'printpdf'], [/xps/i, 'xps']];
    for (const t of [r.description, r.deviceType]) for (const [re, f] of rules) if (re.test(t)) return `devices/${f}.png`;
    return null;
  }
  private colors = ['#2f7d5b', '#e8590c', '#3b6fd4', '#a24bb5', '#c99a00'];
  cats = computed(() => [...new Set((this.d()?.items ?? []).map(r => r.category))].map((name, i) => ({ name, color: this.colors[i % this.colors.length] })));
  /** The terminal everything else plugs into: the "smart system / POS" row, otherwise the first device. */
  private hubDevice = computed(() => { const it = this.d()?.items ?? []; return it.find(r => /smart system|pos|terminal/i.test(r.deviceType)) ?? it[0]; });
  hub = computed(() => { const h = this.hubDevice(); return { x: 430, y: 260, type: h?.deviceType ?? '', desc: h?.description ?? '', icon: h ? this.iconFor(h) : null }; });
  nodes = computed(() => {
    const h = this.hubDevice(), color = new Map(this.cats().map(c => [c.name, c.color]));
    const rest = (this.d()?.items ?? []).filter(r => r.id !== h?.id).sort((a, b) => a.category.localeCompare(b.category) || (a.srNo ?? 999) - (b.srNo ?? 999));
    return rest.map((r, i) => { const a = -Math.PI / 2 + (i + .5) * 2 * Math.PI / Math.max(rest.length, 1);
      return { id: r.id, type: r.deviceType, desc: r.description, hw: r.hardwareType, icon: this.iconFor(r), external: r.external, color: color.get(r.category) ?? '#888', x: Math.round(430 + 330 * Math.cos(a)), y: Math.round(260 + 200 * Math.sin(a)) }; });
  });
  short(t: string, n: number) { return t.length > n ? t.slice(0, n - 1) + '…' : t; }
  constructor() { effect(() => { this.s.uploadsTick(); void this.load(); }); }
  async load() { this.error.set(''); try { this.d.set(await this.api.get<Devices>('/api/devices')); } catch (e) { this.error.set(Api.message(e, 'Could not load the device list.')); } }
}
