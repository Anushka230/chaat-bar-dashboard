import { HttpClient, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { Store } from './store';
import { Toasts } from '../shared/toast';

interface LoginResponse { token: string; expiresAt: string; user: { email: string; name: string } }

/** Owner session. The JWT is issued by the backend; no secret of any kind exists in the frontend. */
@Injectable({ providedIn: 'root' })
export class Auth {
  private http = inject(HttpClient); private store = inject(Store); private router = inject(Router);
  readonly token = signal<string | null>(localStorage.getItem('cb-token'));
  readonly expiresAt = signal<number>(Number(localStorage.getItem('cb-exp') ?? 0));
  readonly email = signal<string>(localStorage.getItem('cb-email') ?? '');
  readonly loggedIn = computed(() => !!this.token() && this.expiresAt() > Date.now());

  constructor() { if (this.token() && !this.loggedIn()) this.clear(); }

  async login(email: string, password: string): Promise<void> {
    const r = await new Promise<LoginResponse>((ok, fail) => this.http.post<LoginResponse>(`${this.store.apiBase()}/api/auth/login`, { email, password }).subscribe({ next: ok, error: fail }));
    localStorage.setItem('cb-token', r.token); localStorage.setItem('cb-exp', String(new Date(r.expiresAt).getTime())); localStorage.setItem('cb-email', r.user.email);
    this.token.set(r.token); this.expiresAt.set(new Date(r.expiresAt).getTime()); this.email.set(r.user.email);
  }

  logout() { this.clear(); this.store.reset(); void this.router.navigate(['/login']); }
  private clear() { ['cb-token', 'cb-exp', 'cb-email'].forEach(k => localStorage.removeItem(k)); this.token.set(null); this.expiresAt.set(0); this.email.set(''); }
}

export const authGuard: CanActivateFn = (_r, state) => {
  const a = inject(Auth); return a.loggedIn() ? true : inject(Router).createUrlTree(['/login'], { queryParams: { next: state.url } });
};
export const loginGuard: CanActivateFn = () => { const a = inject(Auth); return a.loggedIn() ? inject(Router).createUrlTree(['/overview']) : true; };

/** Adds the bearer token to API calls and signs the owner out when the server says the session is no longer valid. */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(Auth), store = inject(Store), toasts = inject(Toasts);
  const base = store.apiBase();
  const isApi = req.url.startsWith(`${base}/api/`) && !req.url.endsWith('/api/auth/login');
  const r = isApi && auth.token() ? req.clone({ setHeaders: { Authorization: `Bearer ${auth.token()}` } }) : req;
  return next(r).pipe(catchError((e: HttpErrorResponse) => {
    if (isApi && e.status === 401 && auth.loggedIn()) { toasts.error('Your session has expired. Please sign in again.'); auth.logout(); }
    return throwError(() => e);
  }));
};
