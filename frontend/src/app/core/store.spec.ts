import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { Dataset } from './analytics';
import { Auth, authInterceptor } from './auth';
import { Api } from './api';
import { Store } from './store';

const ds = (): Dataset => ({
  meta: { business: 'The Chaat Bar', source: 'db', first: '2025-05-07', last: '2026-11-27', tax_rates: {}, rows: {} },
  daily: { '2026-11-27': { n: 2, net: 1, tax: 0, gross: 10, disc: 0, tip: 0, cash: 0, card: 10, oth: 0, t: { Counter: [2, 10], 'Dine-in': [0, 0], 'Carry-out': [0, 0] } } as any },
  hourly: [], items: [], isales: [], pairs: [], basket: { avg_items: 0, dist: {} }, voids: { cancelled: 0, reasons: {}, void_lines: 0, void_line_value: 0 }, menu: [],
});

describe('Store', () => {
  let store: Store;
  beforeEach(() => { TestBed.configureTestingModule({}); store = TestBed.inject(Store); });

  it('anchors presets to the newest day and clamps to the first day', () => {
    store.load(ds());
    store.applyPreset('30d'); expect(store.from()).toBe('2026-10-29'); expect(store.to()).toBe('2026-11-27');
    store.applyPreset('ytd'); expect(store.from()).toBe('2026-01-01');
    store.applyPreset('all'); expect(store.from()).toBe('2025-05-07');
  });

  it('offers week, month and last-month ranges, anchored to the newest day', () => {
    store.load(ds());
    store.applyPreset('7d'); expect(store.from()).toBe('2026-11-21'); expect(store.to()).toBe('2026-11-27');
    store.applyPreset('mtd'); expect(store.from()).toBe('2026-11-01'); expect(store.to()).toBe('2026-11-27');
    store.applyPreset('lastm'); expect(store.from()).toBe('2026-10-01'); expect(store.to()).toBe('2026-10-31'); expect(store.preset()).toBe('lastm');
  });

  it('falls back to all time when "Last month" has no data', () => {
    const d = ds(); d.meta.first = '2026-11-05'; store.load(d);
    store.applyPreset('lastm'); expect(store.from()).toBe('2026-11-05'); expect(store.to()).toBe('2026-11-27');
  });

  it('keeps a custom range across live refreshes', () => {
    store.load(ds()); store.setRange('2026-11-01', '2026-11-20');
    store.load(ds());                                        // a server push reloads the dataset
    expect(store.from()).toBe('2026-11-01'); expect(store.to()).toBe('2026-11-20'); expect(store.preset()).toBe('');
  });

  it('swaps a reversed range and ignores empty input', () => {
    store.load(ds()); store.setRange('2026-11-20', '2026-11-01'); expect(store.from()).toBe('2026-11-01');
    store.setRange('', '2026-11-01'); expect(store.from()).toBe('2026-11-01');
  });

  it('reports an empty database without trying to compute ranges', () => {
    store.load({ empty: true, meta: { business: 'x', source: 'db' } } as unknown as Dataset);
    expect(store.isEmpty()).toBeTrue(); expect(store.cur()).toBeNull(); expect(store.hasSales()).toBeFalse();
  });

  it('compares against the previous period of equal length', () => {
    store.load(ds()); store.setRange('2026-11-11', '2026-11-20');
    expect(store.prevRange()).toEqual(['2026-11-01', '2026-11-10']);
  });
});

describe('auth interceptor', () => {
  let http: HttpTestingController, auth: Auth, client: import('@angular/common/http').HttpClient;
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(withInterceptors([authInterceptor])), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController); auth = TestBed.inject(Auth); client = TestBed.inject(Api).client;
  });
  afterEach(() => localStorage.clear());

  it('sends the bearer token on API calls but not on the login call', () => {
    auth.token.set('abc'); auth.expiresAt.set(Date.now() + 60000);
    client.get('/api/orders').subscribe(); expect(http.expectOne('/api/orders').request.headers.get('Authorization')).toBe('Bearer abc');
    client.post('/api/auth/login', {}).subscribe(); expect(http.expectOne('/api/auth/login').request.headers.has('Authorization')).toBeFalse();
  });

  it('signs the owner out when the server answers 401', () => {
    auth.token.set('abc'); auth.expiresAt.set(Date.now() + 60000);
    expect(auth.loggedIn()).toBeTrue();
    client.get('/api/orders').subscribe({ error: () => undefined });
    http.expectOne('/api/orders').flush({ message: 'Sign in required' }, { status: 401, statusText: 'Unauthorized' });
    expect(auth.loggedIn()).toBeFalse(); expect(localStorage.getItem('cb-token')).toBeNull();
  });

  it('treats an expired token as signed out', () => {
    auth.token.set('abc'); auth.expiresAt.set(Date.now() - 1); expect(auth.loggedIn()).toBeFalse();
  });
});
