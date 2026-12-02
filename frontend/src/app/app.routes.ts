import { Routes } from '@angular/router';

export interface PageMeta { path: string; icon: string; title: string; sub: string }
export const PAGES: PageMeta[] = [
  { path: 'overview', icon: '▦', title: 'Overview', sub: 'How the business is performing in the selected period' },
  { path: 'sales', icon: '↗', title: 'Sales', sub: 'Revenue, orders and order-value trends' },
  { path: 'menu', icon: '☰', title: 'Menu & Items', sub: 'What sells, what pairs, what to promote' },
  { path: 'hours', icon: '◷', title: 'Trading Hours', sub: 'When customers visit and how busy each slot is' },
  { path: 'payments', icon: '$', title: 'Payments', sub: 'Tender mix, tips and discounts' },
  { path: 'uploads', icon: '⇪', title: 'Uploads & POS', sub: 'Upload workbooks and invoices, and connect your POS' },
  { path: 'data', icon: 'ⓘ', title: 'Operations & Data', sub: 'Cancellations, open tickets and data quality' },
];

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'overview' },
  { path: 'overview', loadComponent: () => import('./pages/overview').then(m => m.Overview) },
  { path: 'sales', loadComponent: () => import('./pages/sales').then(m => m.Sales) },
  { path: 'menu', loadComponent: () => import('./pages/menu').then(m => m.Menu) },
  { path: 'hours', loadComponent: () => import('./pages/hours').then(m => m.Hours) },
  { path: 'payments', loadComponent: () => import('./pages/payments').then(m => m.Payments) },
  { path: 'uploads', loadComponent: () => import('./pages/uploads').then(m => m.Uploads) },
  { path: 'data', loadComponent: () => import('./pages/data').then(m => m.DataPage) },
  { path: '**', redirectTo: 'overview' },
];
