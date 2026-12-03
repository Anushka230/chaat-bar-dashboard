import { Component, inject, output, signal } from '@angular/core';
import { Api } from '../core/api';
import { ModalComponent } from './modal';
import { Toasts } from './toast';

/** Lets the owner choose their own password (POST /api/auth/password). */
@Component({
  selector: 'app-change-password', imports: [ModalComponent],
  template: `<app-modal title="Change password" (closed)="closed.emit()">
    <form class="pw-form" (submit)="submit($event)" autocomplete="off">
      <p class="sub">Choose a password of at least 10 characters. You stay signed in on this device.</p>
      @if (error()) { <div class="form-error" role="alert">{{ error() }}</div> }
      <label>Current password<input type="password" autocomplete="current-password" [value]="current()" (input)="current.set($any($event.target).value)" required></label>
      <label>New password<input type="password" autocomplete="new-password" minlength="10" [value]="next()" (input)="next.set($any($event.target).value)" required></label>
      <label>Repeat new password<input type="password" autocomplete="new-password" [value]="again()" (input)="again.set($any($event.target).value)" required></label>
      <div class="actions" style="justify-content:flex-end"><button class="btn" type="button" (click)="closed.emit()">Cancel</button>
        <button class="btn primary" type="submit" [disabled]="busy() || !current() || !next() || !again()">{{ busy() ? 'Saving…' : 'Change password' }}</button></div>
    </form></app-modal>`,
  styles: [`.pw-form{display:grid;gap:12px}.pw-form label{display:grid;gap:4px;font-size:12.5px;color:var(--mut)}
    .pw-form input{border:1px solid var(--line);background:var(--bg);border-radius:8px;padding:8px 10px;color:var(--ink)}`]
})
export class ChangePassword {
  private api = inject(Api); private toasts = inject(Toasts);
  closed = output<void>();
  current = signal(''); next = signal(''); again = signal(''); busy = signal(false); error = signal('');

  async submit(e: Event) {
    e.preventDefault();
    if (this.next().length < 10) { this.error.set('The new password must be at least 10 characters.'); return; }
    if (this.next() !== this.again()) { this.error.set('The two new passwords do not match.'); return; }
    this.busy.set(true); this.error.set('');
    try { await this.api.post('/api/auth/password', { currentPassword: this.current(), newPassword: this.next() }); this.toasts.ok('Password changed'); this.closed.emit(); }
    catch (err) { this.error.set(Api.message(err, 'Could not change the password.')); }
    finally { this.busy.set(false); }
  }
}
