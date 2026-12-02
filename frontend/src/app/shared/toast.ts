import { Component, Injectable, inject, signal } from '@angular/core';
import { NgClass } from '@angular/common';

export interface Toast { id: number; kind: 'ok' | 'err' | 'info'; text: string }

@Injectable({ providedIn: 'root' })
export class Toasts {
  readonly items = signal<Toast[]>([]);
  private n = 0;
  show(kind: Toast['kind'], text: string, ms = 5000) {
    const id = ++this.n; this.items.update(a => [...a.slice(-3), { id, kind, text }]);
    setTimeout(() => this.dismiss(id), ms);
  }
  ok(t: string) { this.show('ok', t); } error(t: string) { this.show('err', t, 8000); } info(t: string) { this.show('info', t); }
  dismiss(id: number) { this.items.update(a => a.filter(x => x.id !== id)); }
}

@Component({
  selector: 'app-toasts', imports: [NgClass],
  template: `<div class="toasts" aria-live="polite">@for (t of toasts.items(); track t.id) {
    <div class="toast" [ngClass]="t.kind" role="status"><span>{{ t.text }}</span><button (click)="toasts.dismiss(t.id)" aria-label="Dismiss">×</button></div> }</div>`
})
export class ToastsComponent { toasts = inject(Toasts); }
