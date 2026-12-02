import { Component, ElementRef, effect, input, OnDestroy, viewChild } from '@angular/core';
import { Chart, ChartConfiguration, registerables } from 'chart.js';
import { inject } from '@angular/core';
import { Store } from '../core/store';

Chart.register(...registerables);

const css = (n: string) => getComputedStyle(document.documentElement).getPropertyValue(n).trim();
export const grad = (ctx: CanvasRenderingContext2D, color: string, h = 280) => {
  const g = ctx.createLinearGradient(0, 0, 0, h); g.addColorStop(0, color + '55'); g.addColorStop(1, color + '00'); return g;
};

/** Thin wrapper: (re)builds a Chart.js chart whenever the config or theme changes. */
@Component({
  selector: 'app-chart',
  template: '<canvas #c></canvas>',
  styles: [':host{display:block;position:relative;height:100%;width:100%}']
})
export class ChartComponent implements OnDestroy {
  config = input.required<ChartConfiguration>();
  private canvas = viewChild.required<ElementRef<HTMLCanvasElement>>('c');
  private store = inject(Store);
  private chart?: Chart;

  constructor() {
    effect(() => {
      const cfg = this.config(); this.store.theme();
      this.chart?.destroy();
      queueMicrotask(() => {
        const d = Chart.defaults;
        d.font.family = getComputedStyle(document.body).fontFamily; d.font.size = 12;
        d.color = css('--mut'); d.borderColor = css('--line'); d.maintainAspectRatio = false;
        d.plugins.legend.labels.usePointStyle = true; d.plugins.legend.labels.boxWidth = 8;
        d.plugins.tooltip.padding = 10; d.plugins.tooltip.backgroundColor = 'rgba(25,25,25,.94)'; d.plugins.tooltip.cornerRadius = 8;
        this.chart = new Chart(this.canvas().nativeElement, structuredCloneSafe(cfg));
      });
    });
  }
  ngOnDestroy() { this.chart?.destroy(); }
}
// Chart.js mutates the config it is given; hand it a shallow copy per build.
const structuredCloneSafe = (c: ChartConfiguration): ChartConfiguration => ({ ...c, data: { ...c.data, datasets: c.data.datasets.map(d => ({ ...d })) } });
