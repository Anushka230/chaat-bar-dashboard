"""Convert TheChaatBarData.xlsx into ../frontend/public/dataset.jsonon (pre-aggregated for the dashboard)."""
import sys, json, itertools, collections
import pandas as pd

src = sys.argv[1] if len(sys.argv) > 1 else r"C:/Users/Abhay/Downloads/TheChaatBarData 1.xlsx"
x = pd.read_excel(src, sheet_name=None)
items, H, D = x["Tblfgitems"], x["TblSaleOrderHeader"], x["TblSaleOrderDetail"]
PH, PD = x["TblSaleOrderPaymentHeader"], x["TblSaleOrderPaymentDetail"]

H["date"] = H.OrderDate.dt.strftime("%Y-%m-%d")
H["hour"] = H.OrderDate.dt.hour
TYPE = {"Fast Sale": "Counter", "OpenTable": "Dine-in", "CarryOut": "Carry-out", "Carryout Ticket": "Carry-out", "DR": "Counter"}
H["type"] = H.OrderType.map(TYPE)

# --- paid orders: money comes from the payment header (bill, tax, total)
pay = PH.groupby("OrderGID").agg(bill=("BillAmount", "sum"), tax=("TaxAmount", "sum"), total=("TotalAmount", "sum"))
paid = H[H.OrderStatus == "Paid"].merge(pay, left_on="GID", right_index=True, how="left").fillna({"bill": 0, "tax": 0, "total": 0})

# --- tender split per order (cash net of change, card, other) + tips
pdx = PD.merge(PH[["GID", "OrderGID"]].rename(columns={"GID": "HeaderGID"}), on="HeaderGID")
pdx["net"] = pdx.Amount - pdx.ChangeAmount
pdx["method"] = pdx.PaymentType.map({"CreditCard": "card", "Cash": "cash"}).fillna("other")
tender = pdx.pivot_table(index="OrderGID", columns="method", values="net", aggfunc="sum", fill_value=0)
for m in ("cash", "card", "other"):
    if m not in tender: tender[m] = 0
tips = pdx.groupby("OrderGID").TipAmount.sum().rename("tip")
paid = paid.merge(tender[["cash", "card", "other"]], left_on="GID", right_index=True, how="left").merge(tips, left_on="GID", right_index=True, how="left").fillna(0)
paid["disc"] = paid.DiscountAmount + 0

r2 = lambda v: round(float(v), 2)

# ---- daily rollup
daily = {}
for date, g in paid.groupby("date"):
    byt = {t: [int(len(s)), r2(s.total.sum())] for t, s in g.groupby("type")}
    daily[date] = dict(
        n=int(len(g)), net=r2(g.bill.sum()), tax=r2(g.tax.sum()), gross=r2(g.total.sum()),
        disc=r2(g.disc.sum()), tip=r2(g.tip.sum()), cash=r2(g.cash.sum()), card=r2(g.card.sum()), oth=r2(g.other.sum()),
        t={k: byt.get(k, [0, 0]) for k in ("Counter", "Dine-in", "Carry-out")})
for date, g in H.groupby("date"):
    d = daily.setdefault(date, dict(n=0, net=0, tax=0, gross=0, disc=0, tip=0, cash=0, card=0, oth=0, t={k: [0, 0] for k in ("Counter", "Dine-in", "Carry-out")}))
    d["cx"] = int((g.OrderStatus == "Cancelled").sum())
    d["open"] = int((g.OrderStatus == "New").sum())

# ---- hourly (date, hour) -> orders, gross
hourly = [[d, int(h), int(len(g)), r2(g.total.sum())] for (d, h), g in paid.groupby(["date", "hour"])]

# ---- item sales (paid orders only, non-void lines)
lines = D[D.CurrentStatus != "Void"].merge(paid[["GID", "date"]], left_on="OrderGID", right_on="GID")
lines["rev"] = lines.Qty * lines.UnitPrice
CAT = {10: "Chaat", 8: "Mains", 618: "Snacks", 619: "Sandwiches", 621: "Coolers", 622: "Desserts", 628: "Drinks & Extras"}
items["name"] = items.ButtonText.fillna("Item " + items.GID.astype(str))
imap = items.set_index("GID")
item_list, item_idx = [], {}
for gid in sorted(lines.ItemGID.unique()):
    nm = imap.name.get(gid, f"Item {gid}"); cat = CAT.get(int(imap.Category.get(gid, 0)), "Other")
    item_idx[gid] = len(item_list); item_list.append([nm, cat])
isales = [[d, item_idx[i], int(g.Qty.sum()), r2(g.rev.sum())] for (d, i), g in lines.groupby(["date", "ItemGID"])]

# ---- basket analysis (global): items most often bought together
pairs = collections.Counter()
for _, g in lines.groupby("OrderGID").ItemGID:
    s = sorted(set(g))
    if 1 < len(s) <= 12:
        pairs.update(itertools.combinations(s, 2))
top_pairs = [[item_list[item_idx[a]][0], item_list[item_idx[b]][0], c] for (a, b), c in pairs.most_common(12)]
per_order = lines.groupby("OrderGID").Qty.sum()
basket = dict(avg_items=r2(per_order.mean()), dist=per_order.clip(upper=8).value_counts().sort_index().astype(int).to_dict())

# ---- voids / cancellations
voids = dict(
    cancelled=int((H.OrderStatus == "Cancelled").sum()),
    reasons=H[H.OrderStatus == "Cancelled"].VoidReason.fillna("Unspecified").value_counts().astype(int).to_dict(),
    void_lines=int((D.CurrentStatus == "Void").sum()),
    void_line_value=r2(D[D.CurrentStatus == "Void"].eval("Qty*UnitPrice").sum()))

# ---- menu catalogue
menu = [dict(name=r.name, cat=CAT.get(int(r.Category), "Other"), price=r2(r.UnitPrice), hot=bool(r.HotItem), off=bool(r.Disabled)) for r in items.itertuples()]

out = dict(
    meta=dict(business="The Chaat Bar", source="TheChaatBarData.xlsx", first=min(daily), last=max(daily),
              tax_rates={str(k): int(v) for k, v in H.TaxPercent.value_counts().items()},
              rows={k: int(len(v)) for k, v in x.items()}),
    daily=dict(sorted(daily.items())), hourly=hourly, items=item_list, isales=isales,
    pairs=top_pairs, basket=basket, voids=voids, menu=menu)
with open("../frontend/public/dataset.json", "w") as f:  # a script (not fetch) so the site also works when opened from disk
    f.write(json.dumps(out, separators=(",", ":")))
print("days", len(daily), "gross", r2(paid.total.sum()), "orders", len(paid), "items", len(item_list), "isales", len(isales))
