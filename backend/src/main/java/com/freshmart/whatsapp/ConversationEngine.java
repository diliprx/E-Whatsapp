package com.freshmart.whatsapp;

import com.freshmart.ai.AdvisorGuard;
import com.freshmart.ai.Suggestion;
import com.freshmart.catalogue.CatalogueService;
import com.freshmart.search.SearchService;
import com.freshmart.catalogue.Unit;
import com.freshmart.catalogue.UnitType;
import com.freshmart.common.ApiException;
import com.freshmart.customer.CustomerService;
import com.freshmart.orders.*;
import com.freshmart.payment.PaymentService;
import com.freshmart.store.StoreContext;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic customer conversation. It can only: search the catalogue, put items in the customer's own cart, check out through the normal
 * server-side pricing, record a payment CLAIM, and report status. It never sets prices, never marks anything paid and never touches stock directly.
 * Free text is never passed to a language model in this phase.
 */
@Component
public class ConversationEngine {
    public record Result(List<String> replies, String state, Map<String, Object> ctx, String handover, int unknownCount) {}

    private static final Pattern QTY = Pattern.compile("^(\\d{1,5}(?:[.,]\\d{1,3})?)\\s*(kgs?|kilos?|grams?|gms?|gm|g|litres?|liters?|ltr|lt|l|ml|pcs?|pieces?|nos|packs?|bundles?)?(?:\\s+(?:of\\s+)?(.*))?$");
    private static final Pattern PIN = Pattern.compile("(?<!\\d)([1-9]\\d{5})(?!\\d)");
    private static final Set<String> GREET = Set.of("hi", "hii", "hello", "hey", "start", "menu", "vanakkam", "namaste", "namaskaram", "namaskara", "\u0bb5\u0ba3\u0b95\u0bcd\u0b95\u0bae\u0bcd", "\u0928\u092e\u0938\u094d\u0924\u0947");
    private static final Set<String> HELP = Set.of("help", "?", "commands");
    private static final Set<String> HUMAN = Set.of("agent", "human", "person", "support", "staff", "call me", "talk to agent");
    private static final Set<String> STOP = Set.of("stop", "unsubscribe", "stop promotions");
    private static final Set<String> SUBSCRIBE = Set.of("subscribe", "start promotions", "join offers");
    /** "checkout", optionally followed by a coupon code and/or the word POINTS (e.g. "checkout save10 points"). */
    private static final Pattern CHECKOUT_OPTIONS = Pattern.compile("^(checkout) ((?:[a-z0-9]{4,20}|points|redeem)(?: (?:[a-z0-9]{4,20}|points|redeem))?)$");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM, h:mm a").withZone(ZoneId.of("Asia/Kolkata"));
    private static final int UNKNOWN_BEFORE_HANDOVER = 3;

    private final Msg msg;
    private final CatalogueService catalogue;
    private final CartService carts;
    private final OrderService orders;
    private final PaymentService payments;
    private final CustomerService customers;
    private final DeliveryZoneService zones;
    private final WhatsAppProperties props;
    private final SearchService fuzzy;
    private final AdvisorGuard advisor;
    private final com.freshmart.promotion.PromotionService promotions;

    public ConversationEngine(Msg msg, CatalogueService catalogue, CartService carts, OrderService orders, PaymentService payments, CustomerService customers,
                              DeliveryZoneService zones, WhatsAppProperties props, SearchService fuzzy, AdvisorGuard advisor, com.freshmart.promotion.PromotionService promotions) {
        this.fuzzy = fuzzy; this.advisor = advisor; this.promotions = promotions;
        this.msg = msg; this.catalogue = catalogue; this.carts = carts; this.orders = orders; this.payments = payments; this.customers = customers; this.zones = zones; this.props = props;
    }

    private static final class Ctx {
        String state; Map<String, Object> data; String handover; int unknown; final List<String> out = new ArrayList<>(); String lang;
    }

    public Result handle(ConversationService.Conv c, String type, String rawText, String wamid) {
        Ctx x = new Ctx();
        x.state = c.state(); x.data = new HashMap<>(c.ctx()); x.handover = c.handover(); x.unknown = c.unknownCount();
        x.lang = customers.language(c.customerId());
        if (!"text".equals(type)) mediaReply(x, type);
        else dispatch(x, c.customerId(), clip(rawText), wamid);
        return new Result(x.out, x.state, x.data, x.handover, x.unknown);
    }

    /** A business rule refused the customer's request (out of stock, below minimum...). The caller rolled back the attempt; tell the customer why. */
    public Result failure(ConversationService.Conv c, ApiException e) {
        String lang = customers.language(c.customerId());
        return new Result(List.of(msg.get(lang, "order_failed", "reason", clip200(e.getMessage()))), "IDLE", new HashMap<>(), c.handover(), c.unknownCount());
    }

    // ------------------------------------------------------------------ dispatch
    private void dispatch(Ctx x, UUID cust, String text, String wamid) {
        String t = text.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
        if (t.isEmpty()) { x.out.add(msg.get(x.lang, "greeting")); return; }
        if (STOP.contains(t)) { customers.withdrawMarketingConsent(cust); x.out.add(msg.get(x.lang, "stop_ack")); return; }
        if (SUBSCRIBE.contains(t)) { customers.grantMarketingConsent(cust); x.out.add(msg.get(x.lang, "subscribe_ack")); return; }
        if (t.equals("points") || t.equals("my points")) { points(x, cust); return; }
        if (HUMAN.contains(t)) { handover(x, "handover_ack"); return; }
        if (t.startsWith("lang ")) { language(x, cust, t.substring(5).trim()); return; }
        if (GREET.contains(t)) { reset(x); x.out.add(msg.get(x.lang, "greeting")); return; }
        if (HELP.contains(t)) { x.out.add(msg.get(x.lang, "help")); return; }
        var opt = CHECKOUT_OPTIONS.matcher(t);
        if (opt.matches()) { startCheckout(x, cust, opt.group(2)); return; }
        switch (t) {
            case "cart" -> { showCart(x, cust); return; }
            case "clear", "clear cart" -> { carts.clear(cust); reset(x); x.out.add(msg.get(x.lang, "cart_cleared")); return; }
            case "checkout", "order", "confirm" -> { startCheckout(x, cust); return; }
            case "status", "orders" -> { status(x, cust); return; }
            case "cancel" -> { cancel(x, cust); return; }
            default -> { }
        }
        if (t.startsWith("paid ") || t.startsWith("utr ") || t.equals("paid")) { claim(x, cust, text.substring(text.indexOf(' ') < 0 ? text.length() : text.indexOf(' ')).trim()); return; }

        switch (x.state) {
            case "CHOOSING_FULFILMENT" -> { fulfilment(x, cust, t, wamid); return; }
            case "AWAITING_ADDRESS" -> { address(x, cust, text, wamid); return; }
            case "CHOOSING_PRODUCT" -> { if (choose(x, cust, t)) return; }
            case "ASK_QTY" -> { if (askedQty(x, cust, t)) return; }
            default -> { }
        }
        search(x, cust, t);
    }

    // ------------------------------------------------------------------ catalogue -> cart
    private void search(Ctx x, UUID cust, String t) {
        BigDecimal qty = null; Unit unit = null; String q = t;
        Matcher m = QTY.matcher(t);
        if (m.matches()) {
            qty = new BigDecimal(m.group(1).replace(',', '.'));
            unit = unitOf(m.group(2));
            q = m.group(3) == null ? "" : m.group(3).trim();
            if (q.isEmpty()) { x.out.add(msg.get(x.lang, "unknown")); x.unknown++; checkUnknown(x); return; }
        }
        var found = catalogue.shopSearch(StoreContext.require(), q, x.lang, 5);
        if (found.isEmpty()) {
            var maybe = suggest(x, cust, q, t);
            if (maybe == null) return;                                           // the advisor routed it to a safe built-in action
            if (!maybe.isEmpty()) { x.unknown = 0; offer(x, maybe, qty, unit, "did_you_mean", q); return; }       // fuzzy matches are only ever OFFERED, never added
            fuzzy.recordMiss(StoreContext.require(), q);
            x.out.add(msg.get(x.lang, "no_match", "q", clip200(q)));
            x.unknown++;
            checkUnknown(x);
            return;
        }
        x.unknown = 0;
        if (found.size() == 1) { pick(x, cust, found.get(0), qty, unit); return; }
        offer(x, found, qty, unit, "choose_product", q);
    }

    /** @return fuzzy matches (possibly empty), or null if the advisor chose a built-in action that already produced the reply. */
    private List<CatalogueService.ShopProduct> suggest(Ctx x, UUID cust, String q, String fullText) {
        UUID store = StoreContext.require();
        var hits = fuzzy.search(store, q, 5);
        if (hits.isEmpty() && advisor.enabled()) {
            var s = advisor.advise(fullText, x.lang);
            if (s.isPresent()) switch (s.get().intent()) {
                case SEARCH_PRODUCT -> hits = fuzzy.search(store, s.get().productQuery(), 5);
                case GREETING -> { x.out.add(msg.get(x.lang, "greeting")); return null; }
                case ORDER_STATUS -> { status(x, cust); return null; }
                case TALK_TO_PERSON -> { handover(x, "handover_ack"); return null; }
                default -> { }
            }
        }
        return catalogue.shopProducts(store, hits.stream().map(SearchService.Hit::productId).toList(), x.lang);
    }

    private void offer(Ctx x, List<CatalogueService.ShopProduct> found, BigDecimal qty, Unit unit, String headerKey, String q) {
        List<Map<String, Object>> cands = new ArrayList<>();
        StringBuilder list = new StringBuilder();
        int n = 1;
        for (var p : found) {
            cands.add(Map.of("id", p.id().toString(), "name", p.name(), "type", p.unitType().name(), "price", p.price().toPlainString(), "per", per(p)));
            list.append(msg.get(x.lang, "choose_line", "n", String.valueOf(n++), "name", p.name(), "price", p.price().toPlainString(), "per", per(p))).append('\n');
        }
        x.data = new HashMap<>();
        x.data.put("cands", cands);
        if (qty != null) { x.data.put("qty", qty.toPlainString()); if (unit != null) x.data.put("unit", unit.code()); }
        x.state = "CHOOSING_PRODUCT";
        x.out.add(msg.get(x.lang, headerKey, "list", list.toString().trim(), "q", clip200(q)));
    }

    @SuppressWarnings("unchecked")
    private boolean choose(Ctx x, UUID cust, String t) {
        if (!t.matches("\\d{1}")) return false;                                    // not a pick: treat as a new search
        var cands = (List<Map<String, Object>>) x.data.getOrDefault("cands", List.of());
        int i = Integer.parseInt(t) - 1;
        if (i < 0 || i >= cands.size()) { x.out.add(msg.get(x.lang, "unknown")); return true; }
        var c = cands.get(i);
        BigDecimal qty = x.data.get("qty") == null ? null : new BigDecimal((String) x.data.get("qty"));
        Unit unit = x.data.get("unit") == null ? null : Unit.parse((String) x.data.get("unit"));
        pickById(x, cust, UUID.fromString((String) c.get("id")), (String) c.get("name"), UnitType.valueOf((String) c.get("type")), qty, unit);
        return true;
    }

    private void pick(Ctx x, UUID cust, CatalogueService.ShopProduct p, BigDecimal qty, Unit unit) { pickById(x, cust, p.id(), p.name(), p.unitType(), qty, unit); }

    private void pickById(Ctx x, UUID cust, UUID productId, String name, UnitType type, BigDecimal qty, Unit unit) {
        if (qty == null) {
            x.data = new HashMap<>(Map.of("pid", productId.toString(), "pname", name, "ptype", type.name()));
            x.state = "ASK_QTY";
            var row = catalogue.shopSearch(StoreContext.require(), name, x.lang, 5).stream().filter(p -> p.id().equals(productId)).findFirst();
            x.out.add(msg.get(x.lang, "ask_qty", "name", name, "default", defaultUnit(type).code(), "price", row.map(r -> r.price().toPlainString()).orElse("-"), "per", row.map(this::per).orElse("unit")));
            return;
        }
        addToCart(x, cust, productId, name, type, qty, unit == null ? defaultUnit(type) : unit);
    }

    private boolean askedQty(Ctx x, UUID cust, String t) {
        Matcher m = QTY.matcher(t);
        if (!m.matches() || (m.group(3) != null && !m.group(3).isBlank())) return false;       // looks like something else: treat as a new search
        UnitType type = UnitType.valueOf((String) x.data.get("ptype"));
        addToCart(x, cust, UUID.fromString((String) x.data.get("pid")), (String) x.data.get("pname"), type, new BigDecimal(m.group(1).replace(',', '.')),
                m.group(2) == null ? defaultUnit(type) : unitOf(m.group(2)));
        return true;
    }

    private void addToCart(Ctx x, UUID cust, UUID productId, String name, UnitType type, BigDecimal qty, Unit unit) {
        if (unit.type() != type) { x.out.add(msg.get(x.lang, "bad_qty")); return; }
        if (qty.signum() <= 0) { x.out.add(msg.get(x.lang, "bad_qty")); return; }
        carts.addQuantity(cust, productId, qty, unit);                              // server validates unit, scale, ceiling, availability of the product
        reset(x);
        x.out.add(msg.get(x.lang, "added", "qty", qty.stripTrailingZeros().toPlainString() + " " + unit.code(), "name", name));
    }

    private void showCart(Ctx x, UUID cust) {
        var v = carts.view(cust);
        if (v.lines().isEmpty()) { x.out.add(msg.get(x.lang, "cart_empty")); return; }
        StringBuilder sb = new StringBuilder(msg.get(x.lang, "cart_header")).append('\n');
        int n = 1;
        for (var l : v.lines()) sb.append(msg.get(x.lang, "cart_line", "n", String.valueOf(n++), "name", l.line().name(), "qty", display(l.line().qtyBase(), l.line().unitType()), "total", l.lineTotal().toPlainString())).append('\n');
        sb.append(msg.get(x.lang, "cart_footer", "subtotal", v.subtotal().toPlainString()));
        x.out.add(sb.toString());
    }

    // ------------------------------------------------------------------ checkout
    private void startCheckout(Ctx x, UUID cust) { startCheckout(x, cust, ""); }

    private void startCheckout(Ctx x, UUID cust, String options) {
        if (carts.view(cust).lines().isEmpty()) { x.out.add(msg.get(x.lang, "cart_empty")); return; }
        long open = orders.openUnpaidCount(cust);
        if (open >= props.maxOpenUnpaidOrders()) { x.out.add(msg.get(x.lang, "too_many_open", "n", String.valueOf(open))); return; }   // stock-hold abuse cap
        x.data = new HashMap<>();
        for (String w : options.isBlank() ? new String[0] : options.split(" ")) {
            if (w.equals("points") || w.equals("redeem")) x.data.put("points", true); else x.data.put("coupon", w.toUpperCase(Locale.ROOT));
        }
        x.state = "CHOOSING_FULFILMENT";
        x.out.add(msg.get(x.lang, "choose_fulfilment"));
    }

    private void fulfilment(Ctx x, UUID cust, String t, String wamid) {
        if (t.equals("1") || t.equals("pickup") || t.equals("pick up")) { place(x, cust, "PICKUP", null, wamid); return; }
        if (t.equals("2") || t.equals("delivery")) {
            x.state = "AWAITING_ADDRESS";
            x.out.add(msg.get(x.lang, "ask_address"));
            return;
        }
        x.out.add(msg.get(x.lang, "choose_fulfilment"));
    }

    private void address(Ctx x, UUID cust, String text, String wamid) {
        String t = text.trim();
        if (t.equals("1") || t.equalsIgnoreCase("pickup")) { place(x, cust, "PICKUP", null, wamid); return; }
        Matcher m = PIN.matcher(t);
        if (!m.find() || t.length() < 12) { x.out.add(msg.get(x.lang, "address_bad")); return; }
        String pin = m.group(1);
        if (zones.forPincode(StoreContext.require(), pin).isEmpty()) { x.out.add(msg.get(x.lang, "address_unserviceable", "pin", pin)); return; }
        UUID addr = customers.addAddress(cust, "Home", t, pin);
        place(x, cust, "DELIVERY", addr, wamid);
    }

    private void place(Ctx x, UUID cust, String fulfilment, UUID addr, String wamid) {
        String coupon = x.data == null ? null : (String) x.data.get("coupon");
        boolean usePoints = x.data != null && Boolean.TRUE.equals(x.data.get("points"));
        var o = orders.checkout(cust, fulfilment, addr, "wa-" + wamid, coupon, usePoints);               // idempotent per inbound message: webhook retries cannot create two orders
        reset(x);
        String pay = props.upiId() == null || props.upiId().isBlank() ? msg.get(x.lang, "pay_manual") : msg.get(x.lang, "pay_upi", "total", o.total().toPlainString(), "upi", props.upiId());
        String disc = o.discountTotal().signum() > 0 ? msg.get(x.lang, "order_discount", "amount", o.discountTotal().toPlainString()) : "";
        x.out.add(msg.get(x.lang, "order_placed", "no", o.orderNo(), "disc", disc, "subtotal", o.subtotal().toPlainString(), "fee", o.deliveryFee().toPlainString(), "total", o.total().toPlainString(),
                "pay", pay, "until", TIME.format(o.expiresAt())));
    }

    private void claim(Ctx x, UUID cust, String ref) {
        String r = ref.replaceAll("\\s+", "");
        if (!r.matches("[A-Za-z0-9]{6,30}")) { x.out.add(msg.get(x.lang, "claim_bad")); return; }
        var pending = orders.recentForCustomer(cust, 10).stream().filter(s -> s.status() == OrderStatus.PENDING_PAYMENT).findFirst();
        if (pending.isEmpty()) { x.out.add(msg.get(x.lang, "claim_no_order")); return; }
        payments.submitClaim(cust, pending.get().id(), "UPI", r);                    // a CLAIM only: staff verify against the bank record
        x.out.add(msg.get(x.lang, "claim_ok"));
    }

    private void points(Ctx x, UUID cust) {
        int bal = promotions.balance(cust);
        x.out.add(msg.get(x.lang, "points_balance", "points", String.valueOf(bal), "value", promotions.pointValue().multiply(java.math.BigDecimal.valueOf(bal)).toPlainString(),
                "per", String.valueOf(promotions.rupeesPerPoint())));
    }

    private void status(Ctx x, UUID cust) {
        var list = orders.recentForCustomer(cust, 5);
        if (list.isEmpty()) { x.out.add(msg.get(x.lang, "status_none")); return; }
        StringBuilder sb = new StringBuilder(msg.get(x.lang, "status_header")).append('\n');
        for (var s : list) sb.append(msg.get(x.lang, "status_line", "no", s.orderNo(), "status", s.status().name().replace('_', ' ').toLowerCase(Locale.ROOT), "total", s.total().toPlainString())).append('\n');
        x.out.add(sb.toString().trim());
    }

    private void cancel(Ctx x, UUID cust) {
        var pending = orders.recentForCustomer(cust, 10).stream().filter(s -> s.status() == OrderStatus.PENDING_PAYMENT).findFirst();
        if (pending.isEmpty()) { x.out.add(msg.get(x.lang, "cancel_none")); return; }
        orders.cancelByCustomer(cust, pending.get().id());
        x.out.add(msg.get(x.lang, "cancel_ok", "no", pending.get().orderNo()));
    }

    // ------------------------------------------------------------------ misc
    private void language(Ctx x, UUID cust, String code) {
        if (!Set.of("en", "ta", "ml", "te", "kn", "hi").contains(code)) { x.out.add(msg.get(x.lang, "lang_bad")); return; }
        customers.setLanguage(cust, code);
        x.lang = code;
        x.out.add(msg.get(code, msg.has(code) ? "lang_set" : "lang_fallback"));
    }

    private void mediaReply(Ctx x, String type) {
        x.out.add(msg.get(x.lang, Set.of("image", "document").contains(type) ? "media_note" : "unsupported"));
    }

    private void handover(Ctx x, String key) { x.handover = "HUMAN"; x.state = "IDLE"; x.data = new HashMap<>(); x.out.add(msg.get(x.lang, key)); }

    private void checkUnknown(Ctx x) {
        if (x.unknown >= UNKNOWN_BEFORE_HANDOVER) { x.out.clear(); handover(x, "unknown_handover"); }
    }

    private void reset(Ctx x) { x.state = "IDLE"; x.data = new HashMap<>(); }

    private static Unit unitOf(String s) {
        if (s == null) return null;
        return switch (s) {
            case "kg", "kgs", "kilo", "kilos" -> Unit.KG;
            case "g", "gm", "gms", "gram", "grams" -> Unit.G;
            case "l", "lt", "ltr", "litre", "litres", "liter", "liters" -> Unit.L;
            case "ml" -> Unit.ML;
            case "pack", "packs" -> Unit.PACK;
            case "bundle", "bundles" -> Unit.BUNDLE;
            default -> Unit.PIECE;
        };
    }

    private static Unit defaultUnit(UnitType t) { return switch (t) { case WEIGHT -> Unit.KG; case VOLUME -> Unit.L; case COUNT -> Unit.PIECE; }; }

    private String per(CatalogueService.ShopProduct p) {
        BigDecimal q = p.priceUnitQty();
        return switch (p.unitType()) {
            case WEIGHT -> q.compareTo(BigDecimal.valueOf(1000)) == 0 ? "kg" : q.stripTrailingZeros().toPlainString() + " g";
            case VOLUME -> q.compareTo(BigDecimal.valueOf(1000)) == 0 ? "litre" : q.stripTrailingZeros().toPlainString() + " ml";
            case COUNT -> q.compareTo(BigDecimal.ONE) == 0 ? "piece" : q.stripTrailingZeros().toPlainString() + " pieces";
        };
    }

    private static String display(BigDecimal base, String unitType) {
        return switch (unitType) {
            case "WEIGHT" -> base.compareTo(BigDecimal.valueOf(1000)) >= 0 ? base.divide(BigDecimal.valueOf(1000), 3, RoundingMode.UNNECESSARY).stripTrailingZeros().toPlainString() + " kg" : base.stripTrailingZeros().toPlainString() + " g";
            case "VOLUME" -> base.compareTo(BigDecimal.valueOf(1000)) >= 0 ? base.divide(BigDecimal.valueOf(1000), 3, RoundingMode.UNNECESSARY).stripTrailingZeros().toPlainString() + " l" : base.stripTrailingZeros().toPlainString() + " ml";
            default -> base.stripTrailingZeros().toPlainString() + " pc";
        };
    }

    private static String clip(String s) { return s == null ? "" : s.substring(0, Math.min(s.length(), 500)); }
    private static String clip200(String s) { return s == null ? "" : s.substring(0, Math.min(s.length(), 200)); }
}
