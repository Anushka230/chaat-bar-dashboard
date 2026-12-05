import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Shop } from './shop';

/** Tip maths of the online store's checkout. The server recalculates everything; this is only the preview the customer sees. */
describe('Shop checkout tip', () => {
  let shop: Shop;
  beforeEach(async () => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    const http = TestBed.inject(HttpTestingController);
    shop = TestBed.createComponent(Shop).componentInstance;
    http.expectOne(r => r.url.endsWith('/api/shop/menu')).flush({ taxPercent: 8.25, items: [{ id: 1, name: 'Chai', category: 'Drinks', price: 2.5 }, { id: 2, name: 'Pani Puri', category: 'Chaat', price: 7.99 }] });
    await Promise.resolve(); await Promise.resolve();
    shop.add(shop.items()[0]); shop.add(shop.items()[0]); shop.add(shop.items()[1]);      // 2 x 2.50 + 7.99 = 12.99
  });

  it('starts with no tip and a total of subtotal + tax', () => {
    expect(shop.tipMode()).toBe('none'); expect(shop.tip()).toBe(0); expect(shop.subtotal()).toBeCloseTo(12.99, 2);
    expect(shop.tax()).toBe(1.07); expect(shop.total()).toBe(14.06); expect(shop.payable()).toBe(14.06);
  });

  it('works out 5%, 10% and 15% on the pre-tax subtotal, rounding half up', () => {
    shop.tipMode.set('5'); expect(shop.tip()).toBe(0.65); expect(shop.payable()).toBe(14.71);
    shop.tipMode.set('10'); expect(shop.tip()).toBe(1.3); expect(shop.payable()).toBe(15.36);
    shop.tipMode.set('15'); expect(shop.tip()).toBe(1.95); expect(shop.payable()).toBe(16.01);
  });

  it('accepts a custom amount of up to 2 decimals and refuses anything else', () => {
    shop.tipMode.set('custom'); shop.customTip.set('3.00'); expect(shop.tip()).toBe(3); expect(shop.tipError()).toBe(''); expect(shop.payable()).toBe(17.06);
    shop.customTip.set('$2.5'); expect(shop.tip()).toBe(2.5);
    for (const bad of ['2.555', '-1', 'abc', '500.01', '1000']) { shop.customTip.set(bad); expect(shop.tip()).toBe(0); expect(shop.tipError()).not.toBe(''); }
    shop.customTip.set(''); expect(shop.tipError()).toBe('');                          // empty is simply "no tip yet"
  });
});
