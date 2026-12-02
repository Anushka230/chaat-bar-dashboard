import { Component, Injectable, inject, signal } from '@angular/core';

interface Ask { title: string; text: string; ok: string; danger: boolean; resolve: (v: boolean) => void }

/** Replaces window.confirm with a dialog in the dashboard's own style. */
@Injectable({ providedIn: 'root' })
export class Confirm {
  readonly current = signal<Ask | null>(null);
  ask(title: string, text: string, ok = 'Confirm', danger = false): Promise<boolean> {
    return new Promise(resolve => this.current.set({ title, text, ok, danger, resolve }));
  }
  answer(v: boolean) { this.current()?.resolve(v); this.current.set(null); }
}

@Component({
  selector: 'app-confirm',
  template: `@if (c.current(); as a) {
    <div class="modal-back" (click)="c.answer(false)" (keydown.escape)="c.answer(false)">
      <div class="modal small" role="alertdialog" aria-modal="true" [attr.aria-label]="a.title" (click)="$event.stopPropagation()">
        <h3>{{ a.title }}</h3><p class="sub" style="margin:8px 0 16px">{{ a.text }}</p>
        <div class="actions" style="justify-content:flex-end"><button class="btn" (click)="c.answer(false)">Cancel</button>
          <button class="btn primary" [class.danger]="a.danger" (click)="c.answer(true)" autofocus>{{ a.ok }}</button></div>
      </div></div> }`
})
export class ConfirmComponent { c = inject(Confirm); }
