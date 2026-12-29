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
    private final DeliveryPolicy delivery;

    public ConversationEngine(Msg msg, CatalogueService catalogue, CartService carts, OrderService orders, PaymentService payments, CustomerService customers,
                              DeliveryZoneService zones, WhatsAppProperties props, SearchService fuzzy, AdvisorGuard advisor, com.freshmart.promotion.PromotionService promotions, DeliveryPolicy delivery) {
        this.delivery = delivery; this.fuzzy = fuzzy; this.advisor = advisor; this.promotions = promotions;
        this.msg = msg; this.catalogue = catalogue; this.carts = carts; this.orders = orders; this.payments = payments; this.customers = customers; this.zones = zones; this.props = props;
    }

    private static final class Ctx {
        String state; Map<String, Object> data; String handover; int unknown; final List<String> out = new ArrayList<>(); String lang;
    }

    public Result handle(ConversationService.Conv c, String type, String rawText, String wamid) {
        Ctx x = new Ctx();
        x.state = c.state(); x.data = new HashMap<>(c.ctx()); x.handover = c.handover(); x.unknown = c.unknownCount();
        x.lang = customers.language(c.customerId());
        switch (type == null ? "" : type) {
            case "text" -> dispatch(x, c.customerId(), clip(rawText), wamid);
            case "interactive" -> tap(x, c.customerId(), rawText == null ? "" : rawText.strip(), wamid);
            case "location" -> location(x, c.customerId(), rawText, wamid);
            default -> mediaReply(x, type);
        }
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
        if (t.isEmpty()) { menu(x); return; }
        if (STOP.contains(t)) { customers.withdrawMarketingConsent(cust); x.out.add(msg.get(x.lang, "stop_ack")); return; }
        if (SUBSCRIBE.contains(t)) { customers.grantMarketingConsent(cust); x.out.add(msg.get(x.lang, "subscribe_ack")); return; }
        if (t.equals("points") || t.equals("my points")) { points(x, cust); return; }
        if (HUMAN.contains(t)) { handover(x, "handover_ack"); return; }
        if (t.startsWith("lang ")) { language(x, cust, t.substring(5).trim()); return; }
        if (GREET.contains(t)) { reset(x); menu(x); return; }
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
            case "CONFIRM_DELIVERY" -> { deliveryNote(x, cust, text); return; }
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
                case GREETING -> { menu(x); return null; }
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
        x.out.add(Interactive.buttons(msg.get(x.lang, "added", "qty", qty.stripTrailingZeros().toPlainString() + " " + unit.code(), "name", name),
                List.of(new Interactive.Button("m:menu", msg.get(x.lang, "btn_add_more")), new Interactive.Button("m:cart", msg.get(x.lang, "btn_cart")), new Interactive.Button("m:checkout", msg.get(x.lang, "btn_checkout")))));
    }

    private void showCart(Ctx x, UUID cust) {
        var v = carts.view(cust);
        if (v.lines().isEmpty()) { x.out.add(msg.get(x.lang, "cart_empty")); return; }
        StringBuilder sb = new StringBuilder(msg.get(x.lang, "cart_header")).append('\n');
        int n = 1;
        for (var l : v.lines()) sb.append(msg.get(x.lang, "cart_line", "n", String.valueOf(n++), "name", l.line().name(), "qty", display(l.line().qtyBase(), l.line().unitType()), "total", l.lineTotal().toPlainString())).append('\n');
        sb.append(msg.get(x.lang, "cart_footer", "subtotal", v.subtotal().toPlainString()));
        x.out.add(Interactive.buttons(sb.toString(), List.of(new Interactive.Button("m:menu", msg.get(x.lang, "btn_add_more")), new Interactive.Button("m:checkout", msg.get(x.lang, "btn_checkout")), new Interactive.Button("m:clear", msg.get(x.lang, "btn_clear")))));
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
        x.out.add(Interactive.buttons(msg.get(x.lang, "choose_fulfilment_tap"), List.of(new Interactive.Button("f:pickup", msg.get(x.lang, "btn_pickup")), new Interactive.Button("f:delivery", msg.get(x.lang, "btn_delivery")))));
    }

    private void fulfilment(Ctx x, UUID cust, String t, String wamid) {
        if (t.equals("1") || t.equals("pickup") || t.equals("pick up")) { place(x, cust, "PICKUP", null, wamid); return; }
        if (t.equals("2") || t.equals("delivery")) { askDelivery(x); return; }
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

    // ------------------------------------------------------------------ tap-to-order (buttons and lists)
    private static final int PAGE = 9;                                   // WhatsApp lists hold 10 rows: 9 items + one "More items" row

    private record Opt(String label, BigDecimal value, Unit unit, BigDecimal base) {}

    /** The quantities offered for a product. The customer's tap only carries an index into THIS list, never an amount. */
    private static List<Opt> options(UnitType t) {
        return switch (t) {
            case WEIGHT -> List.of(opt("250 g", "250", Unit.G, 250), opt("500 g", "500", Unit.G, 500), opt("750 g", "750", Unit.G, 750), opt("1 kg", "1", Unit.KG, 1000),
                    opt("1.5 kg", "1.5", Unit.KG, 1500), opt("2 kg", "2", Unit.KG, 2000), opt("3 kg", "3", Unit.KG, 3000), opt("5 kg", "5", Unit.KG, 5000));
            case VOLUME -> List.of(opt("250 ml", "250", Unit.ML, 250), opt("500 ml", "500", Unit.ML, 500), opt("1 litre", "1", Unit.L, 1000), opt("2 litres", "2", Unit.L, 2000));
            case COUNT -> List.of(opt("1 piece", "1", Unit.PIECE, 1), opt("2 pieces", "2", Unit.PIECE, 2), opt("3 pieces", "3", Unit.PIECE, 3), opt("4 pieces", "4", Unit.PIECE, 4),
                    opt("6 pieces", "6", Unit.PIECE, 6), opt("12 pieces", "12", Unit.PIECE, 12));
        };
    }
    private static Opt opt(String label, String v, Unit u, int base) { return new Opt(label, new BigDecimal(v), u, BigDecimal.valueOf(base)); }

    /** Main menu: one tap per category (buttons if there are two or fewer, otherwise a list) plus the cart. */
    private void menu(Ctx x) {
        String body = msg.get(x.lang, "greeting");
        var cats = catalogue.shopCategories(StoreContext.require());
        if (cats.isEmpty()) { x.out.add(body); return; }
        if (cats.size() <= 2) {
            List<Interactive.Button> bs = new ArrayList<>();
            for (var c : cats) bs.add(new Interactive.Button("c:" + c.id() + ":0", c.name()));
            bs.add(new Interactive.Button("m:cart", msg.get(x.lang, "btn_cart")));
            x.out.add(Interactive.buttons(body, bs));
            return;
        }
        List<Interactive.Row> rows = new ArrayList<>();
        for (var c : cats.subList(0, Math.min(cats.size(), 9))) rows.add(new Interactive.Row("c:" + c.id() + ":0", c.name(), null));
        rows.add(new Interactive.Row("m:cart", msg.get(x.lang, "btn_cart"), null));
        x.out.add(Interactive.list(body, msg.get(x.lang, "lbl_shop"), msg.get(x.lang, "lbl_categories"), rows));
    }

    /** A tap. Every id is validated here; an id we do not recognise (an old message, or a forged webhook body) just shows the menu. */
    private void tap(Ctx x, UUID cust, String id, String wamid) {
        try {
            String[] p = id.split(":");
            switch (p[0]) {
                case "c" -> { if (p.length == 3) { categoryPage(x, UUID.fromString(p[1]), Integer.parseInt(p[2])); return; } }
                case "p" -> { if (p.length == 2) { askQuantity(x, UUID.fromString(p[1])); return; } }
                case "q" -> { if (p.length == 3) { pickQuantity(x, cust, UUID.fromString(p[1]), Integer.parseInt(p[2])); return; } }
                case "m" -> { if (p.length == 2) switch (p[1]) {
                    case "menu" -> { reset(x); menu(x); return; }
                    case "cart" -> { showCart(x, cust); return; }
                    case "checkout" -> { startCheckout(x, cust); return; }
                    case "clear" -> { carts.clear(cust); reset(x); x.out.add(msg.get(x.lang, "cart_cleared")); menu(x); return; }
                    default -> { }
                } }
                case "f" -> { if (p.length == 2 && fulfilmentTap(x, cust, p[1], wamid)) return; }
                default -> { }
            }
        } catch (IllegalArgumentException e) { /* malformed id: fall through */ }
        menu(x);
    }

    private void categoryPage(Ctx x, UUID category, int page) {
        UUID store = StoreContext.require();
        if (page < 0 || page > 200) { menu(x); return; }
        var cat = catalogue.shopCategories(store).stream().filter(c -> c.id().equals(category)).findFirst();
        if (cat.isEmpty()) { menu(x); return; }
        var items = catalogue.shopCategoryPage(store, category, x.lang, page * PAGE, PAGE + 1);
        if (items.isEmpty()) { x.out.add(msg.get(x.lang, "category_empty")); menu(x); return; }
        List<Interactive.Row> rows = new ArrayList<>();
        for (var p : items.subList(0, Math.min(items.size(), PAGE)))
            rows.add(new Interactive.Row("p:" + p.id(), p.name(), "Rs " + p.price().toPlainString() + " per " + per(p)));
        if (items.size() > PAGE) rows.add(new Interactive.Row("c:" + category + ":" + (page + 1), msg.get(x.lang, "lbl_more_items"), null));
        x.out.add(Interactive.list(msg.get(x.lang, "pick_items"), msg.get(x.lang, "lbl_see_items"), cat.get().name(), rows));
    }

    private void askQuantity(Ctx x, UUID productId) {
        var p = catalogue.shopProducts(StoreContext.require(), List.of(productId), x.lang);
        if (p.isEmpty()) { x.out.add(msg.get(x.lang, "unknown")); menu(x); return; }
        var item = p.get(0);
        List<Interactive.Row> rows = new ArrayList<>();
        int i = 0;
        for (Opt o : options(item.unitType())) {
            BigDecimal est = item.price().multiply(o.base()).divide(item.priceUnitQty(), 2, RoundingMode.HALF_UP);
            rows.add(new Interactive.Row("q:" + item.id() + ":" + i++, o.label(), "Rs " + est.toPlainString()));
        }
        x.out.add(Interactive.list(msg.get(x.lang, "pick_qty", "name", item.name(), "price", item.price().toPlainString(), "per", per(item)),
                msg.get(x.lang, "lbl_choose_qty"), msg.get(x.lang, "lbl_quantity"), rows));
    }

    private void pickQuantity(Ctx x, UUID cust, UUID productId, int index) {
        var p = catalogue.shopProducts(StoreContext.require(), List.of(productId), x.lang);
        if (p.isEmpty()) { x.out.add(msg.get(x.lang, "unknown")); menu(x); return; }
        var item = p.get(0);
        var opts = options(item.unitType());
        if (index < 0 || index >= opts.size()) { menu(x); return; }
        Opt o = opts.get(index);
        addToCart(x, cust, item.id(), item.name(), item.unitType(), o.value(), o.unit());
    }

    private boolean fulfilmentTap(Ctx x, UUID cust, String what, String wamid) {
        switch (what) {
            case "pickup" -> {
                if (carts.view(cust).lines().isEmpty()) { x.out.add(msg.get(x.lang, "cart_empty")); return true; }
                place(x, cust, "PICKUP", null, wamid); return true;
            }
            case "delivery" -> {
                if (carts.view(cust).lines().isEmpty()) { x.out.add(msg.get(x.lang, "cart_empty")); return true; }
                askDelivery(x); return true;
            }
            case "place" -> { placePinned(x, cust, wamid); return true; }
            case "cancel" -> { reset(x); x.out.add(msg.get(x.lang, "checkout_cancelled")); menu(x); return true; }
            default -> { return false; }
        }
    }

    // ------------------------------------------------------------------ delivery by location pin
    private void askDelivery(Ctx x) {
        x.state = "AWAITING_ADDRESS";
        if (!delivery.enabled()) { x.out.add(msg.get(x.lang, "ask_address")); return; }
        x.out.add(Interactive.locationRequest(msg.get(x.lang, "ask_location", "free", delivery.freeKm().stripTrailingZeros().toPlainString(),
                "per", delivery.perKm().stripTrailingZeros().toPlainString(), "max", delivery.maxKm().stripTrailingZeros().toPlainString())));
    }

    private void location(Ctx x, UUID cust, String latLon, String wamid) {
        if (!"AWAITING_ADDRESS".equals(x.state) && !"CONFIRM_DELIVERY".equals(x.state)) { x.out.add(msg.get(x.lang, "location_not_now")); return; }
        double[] ll = parseLatLon(latLon);
        if (ll == null || !DeliveryPolicy.valid(ll[0], ll[1])) { x.out.add(msg.get(x.lang, "location_bad")); return; }
        if (!delivery.enabled()) { x.out.add(msg.get(x.lang, "ask_address")); return; }
        var q = delivery.quote(ll[0], ll[1]);
        if (q.isEmpty()) { x.out.add(msg.get(x.lang, "location_out_of_range", "max", delivery.maxKm().stripTrailingZeros().toPlainString())); return; }
        var keep = new HashMap<String, Object>();
        if (x.data != null) for (String k : List.of("coupon", "points")) if (x.data.containsKey(k)) keep.put(k, x.data.get(k));
        keep.put("lat", Double.toString(ll[0])); keep.put("lon", Double.toString(ll[1]));
        x.data = keep;
        x.state = "CONFIRM_DELIVERY";
        confirmDelivery(x, cust, q.get(), null);
    }

    private void confirmDelivery(Ctx x, UUID cust, DeliveryPolicy.Quote q, String noted) {
        BigDecimal fee = q.fee();
        String feeText = fee.signum() == 0 ? "FREE" : "Rs " + fee.toPlainString();
        String body = msg.get(x.lang, "delivery_quote", "km", q.distanceKm().toPlainString(), "subtotal", carts.view(cust).subtotal().toPlainString(), "fee", feeText);
        if (noted != null) body = msg.get(x.lang, "delivery_note_ack", "note", noted) + "\n" + body;
        x.out.add(Interactive.buttons(body, List.of(new Interactive.Button("f:place", msg.get(x.lang, "btn_place")), new Interactive.Button("f:pickup", msg.get(x.lang, "btn_pickup")),
                new Interactive.Button("f:cancel", msg.get(x.lang, "btn_cancel")))));
    }

    /** Free text after the pin is a landmark / house number for the delivery person. It is only ever shown as plain text. */
    private void deliveryNote(Ctx x, UUID cust, String text) {
        double[] ll = parseLatLon(x.data == null ? null : x.data.get("lat") + "," + x.data.get("lon"));
        if (ll == null) { x.out.add(msg.get(x.lang, "confirm_expired")); askDelivery(x); return; }
        String note = clip200(text.strip());
        x.data.put("note", note);
        confirmDelivery(x, cust, delivery.quote(ll[0], ll[1]).orElseThrow(() -> ApiException.conflict("NOT_DELIVERABLE", "That location is outside our delivery area.")), note);
    }

    private void placePinned(Ctx x, UUID cust, String wamid) {
        double[] ll = parseLatLon(x.data == null || !"CONFIRM_DELIVERY".equals(x.state) ? null : x.data.get("lat") + "," + x.data.get("lon"));
        if (ll == null || !DeliveryPolicy.valid(ll[0], ll[1])) { x.out.add(msg.get(x.lang, "confirm_expired")); askDelivery(x); return; }
        String note = x.data.get("note") instanceof String n ? n : null;
        String text = "Pinned location: https://maps.google.com/?q=" + ll[0] + "," + ll[1] + (note == null || note.isBlank() ? "" : "\nNote: " + note);
        UUID addr = customers.addPinnedAddress(cust, "Pinned location", text, ll[0], ll[1]);
        place(x, cust, "DELIVERY", addr, wamid);                                   // the fee is recomputed from the stored pin inside checkout
    }

    private static double[] parseLatLon(String s) {
        if (s == null) return null;
        String[] p = s.split(",");
        if (p.length != 2) return null;
        try { return new double[]{Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim())}; } catch (NumberFormatException e) { return null; }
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
