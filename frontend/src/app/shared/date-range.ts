import { Component, ElementRef, HostListener, computed, inject, signal } from '@angular/core';
import { Store, PRESETS, Preset } from '../core/store';
import { addDays, diffDays, nice } from '../core/analytics';

/** One date-range control: a button showing the active range, and a panel with quick ranges, a custom range and the comparison period. */
@Component({
  selector: 'app-date-range',
  template: `
  <div class="dr">
    <button class="dr-btn" type="button" (click)="toggle()" [attr.aria-expanded]="open()" aria-haspopup="dialog" [title]="'Change the date range'">
      <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><rect x="3.5" y="5" width="17" height="15" rx="2.5" fill="none" stroke="currentColor" stroke-width="1.8"/><path d="M3.5 10h17M8 3v4M16 3v4" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>
      <span class="dr-txt"><b>{{ label() }}</b><small>{{ nice(s.from()) }} – {{ nice(s.to()) }} · {{ days() }} {{ days() === 1 ? 'day' : 'days' }}</small></span>
      <svg class="chev" viewBox="0 0 24 24" width="14" height="14" aria-hidden="true"><path d="M6 9l6 6 6-6" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/></svg>
    </button>
    @if (open()) {
      <div class="dr-pop" role="dialog" aria-label="Date range">
        <div class="dr-presets" role="group" aria-label="Quick ranges">
          @for (p of presets; track p[0]) { <button type="button" [class.on]="s.preset() === p[0]" (click)="pick(p[0])">{{ p[1] }}</button> }
        </div>
        <div class="dr-custom">
          <div class="dr-h">Custom range</div>
          <div class="dr-fields">
            <label>From<input type="date" [value]="df()" [min]="first()" [max]="dt() || last()" (input)="df.set($any($event.target).value)"></label>
            <label>To<input type="date" [value]="dt()" [min]="df() || first()" [max]="last()" (input)="dt.set($any($event.target).value)"></label>
          </div>
          @if (problem()) { <div class="dr-err" role="alert">{{ problem() }}</div> }
          <div class="dr-note">Data is available from <b>{{ nice(first()) }}</b> to <b>{{ nice(last()) }}</b>.</div>
          <div class="dr-foot">
            <span class="dr-cmp">Compared with <b>{{ cmp() }}</b></span>
            <span class="dr-actions"><button type="button" class="btn" (click)="close()">Cancel</button><button type="button" class="btn primary" [disabled]="!!problem() || !df() || !dt()" (click)="apply()">Apply</button></span>
          </div>
        </div>
      </div>
    }
  </div>`,
  styles: [`
    .dr{position:relative}
    .dr-btn{display:flex;align-items:center;gap:10px;background:var(--card);border:1px solid var(--line);border-radius:10px;padding:6px 12px;box-shadow:var(--shadow);color:var(--ink);font:inherit;cursor:pointer;text-align:left}
    .dr-btn:hover,.dr-btn[aria-expanded=true]{border-color:var(--brand)}.dr-btn svg{color:var(--mut);flex:none}
    .dr-txt{display:flex;flex-direction:column;line-height:1.2}.dr-txt b{font-size:13px}.dr-txt small{color:var(--mut);font-size:11.5px}
    .dr-pop{position:absolute;right:0;top:calc(100% + 8px);z-index:40;display:grid;grid-template-columns:170px 290px;background:var(--card);border:1px solid var(--line);border-radius:14px;box-shadow:0 12px 40px rgba(20,15,5,.18);overflow:hidden}
    .dr-presets{display:flex;flex-direction:column;padding:8px;border-right:1px solid var(--line);background:var(--bg)}
    .dr-presets button{border:0;background:transparent;color:var(--ink);text-align:left;padding:8px 10px;border-radius:8px;cursor:pointer;font:inherit;font-size:13px}
    .dr-presets button:hover{background:rgba(0,0,0,.05)}.dr-presets button.on{background:var(--brand);color:#fff;font-weight:600}
    .dr-custom{padding:14px 16px;display:flex;flex-direction:column;gap:10px}.dr-h{font-weight:600;font-size:13px}
    .dr-fields{display:grid;grid-template-columns:1fr 1fr;gap:10px}.dr-fields label{display:flex;flex-direction:column;gap:4px;font-size:11.5px;color:var(--mut)}
    .dr-fields input{border:1px solid var(--line);background:var(--bg);border-radius:8px;padding:7px 8px;color:var(--ink);font:inherit;font-size:13px;color-scheme:light dark;min-width:0}
    .dr-fields input:focus{outline:2px solid var(--brand);outline-offset:-1px}
    .dr-note{font-size:11.5px;color:var(--mut)}.dr-err{font-size:12px;color:var(--bad)}
    .dr-foot{display:flex;flex-direction:column;gap:8px;border-top:1px solid var(--line);padding-top:10px;margin-top:2px}.dr-cmp{font-size:11.5px;color:var(--mut)}
    .dr-actions{display:flex;gap:8px;justify-content:flex-end}.dr-actions .btn[disabled]{opacity:.5;cursor:not-allowed}
    @media (max-width:640px){.dr-pop{grid-template-columns:1fr;right:auto;left:0;width:min(330px,92vw)}.dr-presets{flex-direction:row;flex-wrap:wrap;border-right:0;border-bottom:1px solid var(--line)}}
  `]
})
export class DateRange {
  s = inject(Store); private host = inject(ElementRef<HTMLElement>); nice = nice; presets = PRESETS;
  open = signal(false); df = signal(''); dt = signal('');
  first = computed(() => this.s.ds()?.meta.first ?? ''); last = computed(() => this.s.ds()?.meta.last ?? '');
  days = computed(() => this.s.from() && this.s.to() ? diffDays(this.s.from(), this.s.to()) + 1 : 0);
  label = computed(() => this.s.preset() ? (PRESETS.find(p => p[0] === this.s.preset())?.[1] ?? '') : 'Custom range');
  cmp = computed(() => { const [f, t] = this.s.prevRange(); return !f ? '—' : `${nice(f)} – ${nice(t)}`; });
  problem = computed(() => {
    const f = this.df(), t = this.dt(); if (!f || !t) return '';
    if (f > t) return 'The start date is after the end date.';
    if (t < this.first() || f > this.last()) return 'That range has no data.';
    return '';
  });
  toggle() { if (this.open()) this.close(); else { this.df.set(this.s.from()); this.dt.set(this.s.to()); this.open.set(true); } }
  close() { this.open.set(false); }
  pick(p: Preset) { this.s.applyPreset(p); this.close(); }
  apply() { const f = this.df() < this.first() ? this.first() : this.df(), t = this.dt() > this.last() ? this.last() : this.dt(); this.s.setRange(f, t); this.close(); }
  @HostListener('document:click', ['$event']) outside(e: Event) { if (this.open() && !this.host.nativeElement.contains(e.target)) this.close(); }
  @HostListener('document:keydown.escape') esc() { this.close(); }
}
