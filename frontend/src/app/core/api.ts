import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { Store } from './store';

export interface Page<T> { items: T[]; total: number; page: number; size: number }
export interface OrderRow { id: number; orderNo: string; orderTs: string; channel: string; status: string; source: 'EXCEL' | 'POS' | 'WEB'; discount: number; total: number; tax: number; methods: string | null; items: number }
export interface OrderDetail extends Omit<OrderRow, 'items' | 'total' | 'methods'> { taxPercent: number | null; voidReason: string | null; items: unknown; payments: { method: string; group: string; cardType: string | null; amount: number; change: number; tip: number }[]; totals: { bill: number; tax: number; total: number } }
export interface CardTxn { id: number; transactionId: number | null; cardNumber: string; date: string; amount: number; authCode: string | null; referenceNumber: string | null; entryMode: string | null; terminalId: string | null; authAmount: number | null; authDate: string | null; networkId: string | null; tokenized: boolean; inputMethod: string | null; voided: boolean; status: 'Authorized' | 'Voided'; posMatches: number; posOrder: string | null; visits: number; loyalty: 'New' | 'Repeat' | 'Loyal' }
export interface CardTxnList { items: CardTxn[]; count: number; authorizedTotal: number | string; voidedCount: number; repeatCards: number; loyalCards: number; cards: number; page: number; size: number }
export interface UploadRow { id: number; fileName: string; fileType: 'EXCEL' | 'PDF'; sizeBytes: number; status: 'UPLOADED' | 'PROCESSING' | 'COMPLETED' | 'COMPLETED_WITH_WARNINGS' | 'FAILED'; imported: number; skipped: number; failed: number; message: string | null; uploadedAt: string; finishedAt: string | null; retryable: boolean }
export interface PosStatus { name: string; mode: string; enabled: boolean; status: 'NOT_CONNECTED' | 'CONNECTED' | 'ERROR'; last_success_at: string | null; last_event_at: string | null; last_error: string | null; failed_count: number; webhookConfigured: boolean; syncedOrders: number; historicalOrders: number; recentFailures: number }
export interface PosLog { id: number; received_at: string; kind: string; status: 'SUCCESS' | 'PARTIAL' | 'FAILED'; orders_received: number; accepted: number; duplicates: number; failed: number; error: string | null; retryable: boolean; retried_at: string | null }
export interface InvoiceRow { id: number; vendor: string | null; invoiceNumber: string | null; invoiceDate: string | null; dueDate: string | null; subtotal: number | null; tax: number | null; total: number | null; currency: string; paymentStatus: 'PAID' | 'UNPAID' | 'UNKNOWN'; status: 'EXTRACTED' | 'NEEDS_REVIEW' | 'CONFIRMED' | 'FAILED'; confidence: string; method: string; warnings: string | null; fileName: string; uploadedAt: string; lines?: { lineNo: number; description: string; qty: number | null; unitPrice: number | null; amount: number | null }[] }
export interface InvoiceSummary { monthly: { month: string; total: number; tax: number; count: number }[]; vendors: { vendor: string; total: number; count: number }[]; totals: { invoices: number; spend: number; tax: number; unpaid: number; needAttention: number } }

/** Thin typed wrapper over the REST API (the auth interceptor adds the token). */
@Injectable({ providedIn: 'root' })
export class Api {
  private http = inject(HttpClient); private store = inject(Store);
  private url(p: string) { return `${this.store.apiBase()}${p}`; }
  get<T>(p: string, params?: Record<string, string | number | undefined | null>) {
    let hp = new HttpParams(); for (const [k, v] of Object.entries(params ?? {})) if (v !== undefined && v !== null && v !== '') hp = hp.set(k, String(v));
    return firstValueFrom(this.http.get<T>(this.url(p), { params: hp }));
  }
  post<T>(p: string, body: unknown = {}) { return firstValueFrom(this.http.post<T>(this.url(p), body)); }
  put<T>(p: string, body: unknown) { return firstValueFrom(this.http.put<T>(this.url(p), body)); }
  delete<T>(p: string) { return firstValueFrom(this.http.delete<T>(this.url(p))); }
  /** Raw client for streaming uploads with progress events. */
  get client() { return this.http; }
  endpoint(p: string) { return this.url(p); }
  /** The server's {message} when present, otherwise a generic text. */
  static message(e: unknown, fallback = 'Something went wrong. Please try again.'): string {
    const err = e as HttpErrorResponse;
    if (err?.status === 0) return 'Cannot reach the server. Check your connection and that the API is running.';
    return err?.error?.message || fallback;
  }
}
