import { Component, input, output } from '@angular/core';

/** Dialog / side panel in the dashboard's card style. Closes on backdrop click or Escape. */
@Component({
  selector: 'app-modal',
  host: { '(document:keydown.escape)': 'closed.emit()' },
  template: `<div class="modal-back" (click)="closed.emit()">
    <div class="modal" role="dialog" aria-modal="true" [attr.aria-label]="title()" (click)="$event.stopPropagation()">
      <div class="modal-head"><h3>{{ title() }}</h3><button class="btn" (click)="closed.emit()" aria-label="Close">✕</button></div>
      <div class="modal-body"><ng-content /></div>
    </div></div>`
})
export class ModalComponent { title = input.required<string>(); closed = output<void>(); }
