import { Routes } from '@angular/router';
import { authGuard, loginGuard } from './core/auth';

export interface PageMeta { path: string; icon: string; title: string; sub: string; /** needs the sales dataset (and the date filter) */ data: boolean }
export const PAGES: PageMeta[] = [
  { path: 'overview', icon: '▦', title: 'Overview', sub: 'How the business is performing in the selected period', data: true },
  { path: 'sales', icon: '↗', title: 'Sales', sub: 'Revenue, orders and order-value trends', data: true },
  { path: 'orders', icon: '☷', title: 'Orders', sub: 'Every order with its items and payments', data: false },
  { path: 'menu', icon: '☰', title: 'Menu & Items', sub: 'What sells, what pairs, what to promote', data: true },
  { path: 'hours', icon: '◷', title: 'Trading Hours', sub: 'When customers visit and how busy each slot is', data: true },
  { path: 'payments', icon: '$', title: 'Payments', sub: 'Tender mix, tips and discounts', data: true },
  { path: 'online', icon: '⌂', title: 'Online Sales', sub: 'Orders placed on your online store and what they earned', data: false },
  { path: 'tips', icon: '♥', title: 'Tips', sub: 'Tips received by day and payment method. Tips are not counted as sales', data: true },
  { path: 'invoices', icon: '▤', title: 'Invoices & Expenses', sub: 'Vendor invoices read from uploaded PDFs', data: false },
  { path: 'uploads', icon: '⇪', title: 'Uploads & POS', sub: 'Upload workbooks and invoices, and monitor the POS connection', data: false },
  { path: 'system', icon: '⚙', title: 'Merchant System', sub: 'The devices that run the shop: POS terminal, printers and other hardware', data: false },
  { path: 'data', icon: 'ⓘ', title: 'Operations & Data', sub: 'Cancellations, open tickets and data quality', data: true },
];

export const routes: Routes = [
  { path: 'login', canActivate: [loginGuard], loadComponent: () => import('./pages/login').then(m => m.Login) },
  { path: 'shop', loadComponent: () => import('./pages/shop').then(m => m.Shop) },      // public: customers order here without signing in
  {
    path: '', canActivateChild: [authGuard], children: [
      { path: '', pathMatch: 'full', redirectTo: 'overview' },
      { path: 'overview', loadComponent: () => import('./pages/overview').then(m => m.Overview) },
      { path: 'sales', loadComponent: () => import('./pages/sales').then(m => m.Sales) },
      { path: 'orders', loadComponent: () => import('./pages/orders').then(m => m.Orders) },
      { path: 'menu', loadComponent: () => import('./pages/menu').then(m => m.Menu) },
      { path: 'hours', loadComponent: () => import('./pages/hours').then(m => m.Hours) },
      { path: 'payments', loadComponent: () => import('./pages/payments').then(m => m.Payments) },
      { path: 'online', loadComponent: () => import('./pages/online').then(m => m.Online) },
      { path: 'tips', loadComponent: () => import('./pages/tips').then(m => m.Tips) },
      { path: 'invoices', loadComponent: () => import('./pages/invoices').then(m => m.Invoices) },
      { path: 'uploads', loadComponent: () => import('./pages/uploads').then(m => m.Uploads) },
      { path: 'system', loadComponent: () => import('./pages/system').then(m => m.System) },
      { path: 'data', loadComponent: () => import('./pages/data').then(m => m.DataPage) },
    ]
  },
  { path: '**', redirectTo: 'overview' },
];
