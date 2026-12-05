import { Component, computed, effect, inject, signal } from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { toSignal } from '@angular/core/rxjs-interop';
import { filter, map } from 'rxjs';
import { PAGES } from './app.routes';
import { Auth } from './core/auth';
import { DataService } from './core/data.service';
import { Store, PRESETS } from './core/store';
import { nice } from './core/analytics';
import { ToastsComponent } from './shared/toast';
import { ConfirmComponent } from './shared/confirm';
import { ChangePassword } from './shared/change-password';
import { DateRange } from './shared/date-range';

@Component({
  selector: 'app-root', imports: [RouterOutlet, RouterLink, RouterLinkActive, ToastsComponent, ConfirmComponent, ChangePassword, DateRange], templateUrl: './app.html'
})
export class App {
  s = inject(Store); auth = inject(Auth); data = inject(DataService); router = inject(Router);
  pages = PAGES; presets = PRESETS; open = signal(false); showPw = signal(false); nice = nice;
  private url = toSignal(this.router.events.pipe(filter(e => e instanceof NavigationEnd), map(() => this.router.url)), { initialValue: this.router.url });
  /** The public store is a standalone page, even when the owner happens to be signed in. */
  isShop = computed(() => this.url().split('?')[0].startsWith('/shop'));
  page = computed(() => PAGES.find(p => this.url().split('?')[0].endsWith('/' + p.path)) ?? PAGES[0]);
  /** The sales-dataset pages show an empty state until the first workbook has been uploaded. */
  needsDataButEmpty = computed(() => this.page().data && this.s.isEmpty());
  constructor() {
    effect(() => { document.documentElement.dataset['theme'] = this.s.theme(); });
    effect(() => { this.url(); this.open.set(false); });
    effect(() => { if (this.isShop()) return; document.title = this.auth.loggedIn() ? `${this.page().title} · The Chaat Bar` : 'Sign in · The Chaat Bar'; });
  }
  onDate(f: string, t: string) { this.s.setRange(f, t); }
  retryLoad() { this.s.loading.set(true); void this.data.reload(); }
}
