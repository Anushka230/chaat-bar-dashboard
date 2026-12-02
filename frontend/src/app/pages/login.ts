import { Component, inject, signal } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { Auth } from '../core/auth';
import { Api } from '../core/api';

/** Owner sign-in. Credentials are verified by the backend; nothing secret lives in this app. */
@Component({
  selector: 'app-login',
  template: `<div class="login-wrap">
    <form class="login-card" (submit)="submit($event)" autocomplete="on">
      <div class="brand" style="padding:0 0 14px"><span class="logo">C</span><div><b style="color:var(--ink)">The Chaat Bar</b><small style="color:var(--mut)">Merchant Dashboard · McKinney, TX</small></div></div>
      <h1>Owner sign in</h1>
      <p class="sub">Sign in to see your sales, orders and invoices.</p>
      @if (error()) { <div class="form-error" role="alert">{{ error() }}</div> }
      <label>E-mail<input type="email" name="email" autocomplete="username" required [value]="email()" (input)="email.set($any($event.target).value)" autofocus></label>
      <label>Password<input type="password" name="password" autocomplete="current-password" required [value]="password()" (input)="password.set($any($event.target).value)"></label>
      <button class="btn primary wide" type="submit" [disabled]="busy() || !email() || !password()">{{ busy() ? 'Signing in…' : 'Sign in' }}</button>
    </form></div>`
})
export class Login {
  private auth = inject(Auth); private router = inject(Router); private route = inject(ActivatedRoute);
  email = signal(''); password = signal(''); busy = signal(false); error = signal('');

  async submit(e: Event) {
    e.preventDefault(); if (this.busy()) return;
    this.busy.set(true); this.error.set('');
    try {
      await this.auth.login(this.email().trim(), this.password());
      const next = this.route.snapshot.queryParamMap.get('next');
      await this.router.navigateByUrl(next && next.startsWith('/') && !next.startsWith('//') ? next : '/overview');
    } catch (err) {
      const s = (err as { status?: number }).status;
      this.error.set(s === 401 ? 'Incorrect e-mail or password.' : s === 429 ? 'Too many attempts. Please wait 15 minutes and try again.' : Api.message(err, 'Could not sign in.'));
      this.password.set('');
    } finally { this.busy.set(false); }
  }
}
