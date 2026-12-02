import { Component, computed, input, output, signal } from '@angular/core';
import { NgClass } from '@angular/common';
import { ChartConfiguration } from 'chart.js';
import { ChartComponent } from './chart.component';
import { pct } from '../core/analytics';

/** KPI tile with optional previous-period delta and sparkline. */
@Component({
  selector: 'app-kpi', imports: [ChartComponent, NgClass],
  template: `<div class="card kpi">
    <div class="lbl">{{ label() }}</div><div class="val">{{ value() }}</div>
    @if (prev() !== null) {
      @if (prev()! > 0) { <div><span class="delta" [ngClass]="cls()">{{ change() >= 0 ? '▲' : '▼' }} {{ abs() }}</span> <small>vs prev. period</small></div> }
      @else { <div><span class="delta flat">No prior data</span></div> }
    }
    @if (note()) { <small>{{ note() }}</small> }
    @if (spark()) { <div class="spark"><app-chart [config]="spark()!" /></div> }
  </div>`
})
export class KpiComponent {
  label = input.required<string>(); value = input.required<string>(); note = input('');
  cur = input(0); prev = input<number | null>(null); invert = input(false); spark = input<ChartConfiguration | null>(null);
  change = computed(() => this.prev()! > 0 ? (this.cur() - this.prev()!) / this.prev()! : 0);
  abs = computed(() => pct(Math.abs(this.change())));
  cls = computed(() => Math.abs(this.change()) < .0005 ? 'flat' : (this.invert() ? this.change() < 0 : this.change() > 0) ? 'up' : 'down');
}

/** Segmented toggle. */
@Component({
  selector: 'app-seg', imports: [NgClass],
  template: `<div class="seg">@for (o of options(); track o[0]) { <button [ngClass]="{on: o[0] === value()}" (click)="changed.emit(o[0])">{{ o[1] }}</button> }</div>`
})
export class SegComponent { options = input.required<[string, string][]>(); value = input.required<string>(); changed = output<string>(); }

export interface Col<T> { h: string; get: (r: T) => string | number; fmt?: (v: any, r: T) => string; html?: boolean }

/** Sortable, searchable table with CSV export. */
@Component({
  selector: 'app-table',
  template: `<div class="tools" style="margin-bottom:8px;justify-content:flex-end">
      <input type="search" placeholder="Search…" aria-label="Search" (input)="q.set($any($event.target).value.toLowerCase())">
      <button class="btn" (click)="csv()">Export CSV</button></div>
    <div class="tablewrap"><table><thead><tr>
      @for (c of cols(); track c.h; let i = $index) { <th [class.sorted]="i === sort()" [class.asc]="i === sort() && asc()" (click)="sortBy(i)">{{ c.h }}</th> }
    </tr></thead><tbody>
      @for (r of view(); track $index) { <tr>@for (c of cols(); track c.h) { <td [innerHTML]="cell(c, r)"></td> }</tr> }
      @empty { <tr><td [attr.colspan]="cols().length" class="empty">No matching rows</td></tr> }
    </tbody></table></div>`
})
export class TableComponent<T> {
  cols = input.required<Col<T>[]>(); rows = input.required<T[]>(); file = input('export'); sortCol = input(0);
  q = signal(''); private s = signal<number | null>(null); asc = signal(false);
  sort = computed(() => this.s() ?? this.sortCol());
  view = computed(() => {
    const cols = this.cols(), q = this.q(), c = cols[this.sort()];
    const r = this.rows().filter(x => !q || cols.some(k => String(k.get(x)).toLowerCase().includes(q)));
    return r.sort((a, b) => { const x = c.get(a), y = c.get(b); const d = typeof x === 'number' ? x - (y as number) : String(x).localeCompare(String(y)); return this.asc() ? d : -d; }).slice(0, 600);
  });
  sortBy(i: number) { this.asc.set(this.sort() === i ? !this.asc() : false); this.s.set(i); }
  cell(c: Col<T>, r: T) { const v = c.get(r); return c.fmt ? c.fmt(v, r) : String(v).replace(/[&<>]/g, m => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[m]!)); }
  csv() {
    const q = (v: unknown) => `"${String(v).replace(/"/g, '""')}"`;
    const out = [this.cols().map(c => q(c.h)).join(','), ...this.rows().map(r => this.cols().map(c => q(c.get(r))).join(','))].join('\n');
    const a = document.createElement('a'); a.href = URL.createObjectURL(new Blob([out], { type: 'text/csv' })); a.download = this.file() + '.csv'; a.click();
  }
}
