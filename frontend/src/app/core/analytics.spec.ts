import { Dataset, addDays, bucketLabel, cancelRate, aov, dataGaps, hourAgg, itemAgg, rollup, series, dowOf } from './analytics';

const day = (n: number, gross: number, extra: Partial<{ cx: number; open: number; tip: number }> = {}) => ({
  n, net: gross * 0.92, tax: gross * 0.08, gross, disc: 0, tip: extra.tip ?? 0, cash: 0, card: gross, oth: 0, cx: extra.cx ?? 0, open: extra.open ?? 0,
  t: { Counter: [n, gross], 'Dine-in': [0, 0], 'Carry-out': [0, 0] } as any,
});

function dataset(): Dataset {
  return {
    meta: { business: 'The Chaat Bar', source: 'db', first: '2026-01-01', last: '2026-03-31', tax_rates: {}, rows: {} },
    daily: { '2026-01-05': day(10, 200), '2026-01-06': day(5, 100, { cx: 1 }), '2026-03-30': day(8, 160, { tip: 12 }) },
    hourly: [['2026-01-05', 12, 6, 120], ['2026-01-05', 19, 4, 80], ['2026-01-06', 19, 5, 100]],
    items: [['Pani Puri', 'Chaat'], ['Chai', 'Drinks & Extras']],
    isales: [['2026-01-05', 0, 7, 55.93], ['2026-01-06', 0, 2, 15.98], ['2026-03-30', 1, 3, 7.5]],
    pairs: [], basket: { avg_items: 2, dist: {} }, voids: { cancelled: 1, reasons: {}, void_lines: 0, void_line_value: 0 }, menu: [],
  };
}

describe('analytics', () => {
  it('rolls up only the days inside the range', () => {
    const r = rollup(dataset(), '2026-01-01', '2026-01-31');
    expect(r.n).toBe(15); expect(r.gross).toBe(300); expect(r.cx).toBe(1); expect(r.days).toBe(2);
    expect(rollup(dataset(), '2026-02-01', '2026-02-28').n).toBe(0);
  });

  it('computes average order value and cancellation rate', () => {
    const r = rollup(dataset(), '2026-01-01', '2026-01-31');
    expect(aov(r)).toBe(20); expect(cancelRate(r)).toBeCloseTo(1 / 16, 5);
    expect(aov(rollup(dataset(), '2026-02-01', '2026-02-28'))).toBe(0);
  });

  it('marks stretches with no records as gaps (null-able buckets), not as zero sales', () => {
    const s = series(dataset(), '2026-01-01', '2026-03-31', 'month');
    expect(s.map(b => b.k)).toEqual(['2026-01', '2026-02', '2026-03']);
    expect(s[1].has).toBe(0);             // February has no records at all
    expect(s[0].a.gross).toBe(300); expect(s[2].a.gross).toBe(160);
  });

  it('groups by year and labels buckets', () => {
    const s = series(dataset(), '2026-01-01', '2026-03-31', 'year');
    expect(s.length).toBe(1); expect(s[0].a.n).toBe(23);
    expect(bucketLabel('2026', 'year')).toBe('2026'); expect(bucketLabel('2026-03', 'month')).toBe('Mar ’26');
  });

  it('starts weekly buckets on Monday', () => {
    const s = series(dataset(), '2026-01-05', '2026-01-11', 'week');
    expect(s.length).toBe(1); expect(dowOf(s[0].k)).toBe(0);
  });

  it('aggregates item sales and hourly orders for a range', () => {
    const items = itemAgg(dataset(), '2026-01-01', '2026-01-31');
    expect(items.length).toBe(1); expect(items[0]).toEqual(jasmine.objectContaining({ name: 'Pani Puri', qty: 9 }));
    expect(items[0].rev).toBeCloseTo(71.91, 2);
    const h = hourAgg(dataset(), '2026-01-01', '2026-01-31');
    expect(h.tot[19]).toBe(9); expect(h.tot[12]).toBe(6); expect(h.rev[19]).toBe(180);
  });

  it('detects long data gaps but ignores ordinary closed days', () => {
    const ds = dataset();
    const gaps = dataGaps(ds);
    expect(gaps.length).toBe(1); expect(gaps[0][0]).toBe('2026-01-07'); expect(gaps[0][1]).toBe('2026-03-29');
    expect(addDays('2026-02-28', 1)).toBe('2026-03-01');
  });
});
