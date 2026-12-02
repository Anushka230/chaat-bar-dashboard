import { Component, computed, effect, inject, signal } from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { toSignal } from '@angular/core/rxjs-interop';
import { filter, map } from 'rxjs';
import { PAGES } from './app.routes';
import { DataService } from './core/data.service';
import { Store, PRESETS } from './core/store';
import { nice } from './core/analytics';

@Component({
  selector: 'app-root', imports: [RouterOutlet, RouterLink, RouterLinkActive], templateUrl: './app.html'
})
export class App {
  s = inject(Store); data = inject(DataService); router = inject(Router);
  pages = PAGES; presets = PRESETS; open = signal(false); nice = nice;
  private url = toSignal(this.router.events.pipe(filter(e => e instanceof NavigationEnd), map(() => this.router.url)), { initialValue: this.router.url });
  page = computed(() => PAGES.find(p => this.url().includes('/' + p.path)) ?? PAGES[0]);
  constructor() {
    effect(() => { document.documentElement.dataset['theme'] = this.s.theme(); });
    effect(() => { this.open.set(false); this.url(); });
    effect(() => { document.title = `${this.page().title} · The Chaat Bar`; });
  }
  onDate(f: string, t: string) { this.s.setRange(f, t); }
}
