package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Stock and crypto prices for the idle screen. Off until turned on; nothing is asked before that. */
final class Market {
    static final int MAX = 6;
    static final String STOCKS = "^GSPC,^DJI,^IXIC", CRYPTO = "BTC,ETH,SOL";
    private static final long EVERY = 5 * 60_000L, RETRY = 60_000L, OLD = 60 * 60_000L;
    // Symbol, what the owner types for it, English and Arabic names.
    private static final String[][] NAMES = {
            {"^GSPC", "SPX", "S&P 500", "إس آند بي 500"}, {"^DJI", "DJI", "Dow", "داو جونز"}, {"^IXIC", "IXIC", "Nasdaq", "ناسداك"},
            {"BTC", "BTC", "Bitcoin", "بيتكوين"}, {"ETH", "ETH", "Ethereum", "إيثريوم"}, {"SOL", "SOL", "Solana", "سولانا"}};
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static long tried;
    private static boolean busy;

    private Market() {}

    static final class Quote {
        final String symbol;
        final double price, change;

        Quote(String symbol, double price, double change) {
            this.symbol = symbol;
            this.price = price;
            this.change = change;
        }
    }

    static boolean on(Context c, boolean crypto) { return Prefs.of(c).getBoolean(crypto ? "crypto" : "stocks", false); }

    static List<String> list(Context c, boolean crypto) {
        return parse(Prefs.of(c).getString(crypto ? "crypto_list" : "stocks_list", ""), crypto);
    }

    /** The owner's list, or the usual one when it is empty. */
    static List<String> parse(String text, boolean crypto) {
        List<String> out = new ArrayList<>();
        for (String s : text.toUpperCase(Locale.ROOT).split("[,،;\\s]+")) {
            for (String[] n : NAMES) if (n[1].equals(s)) s = n[0];
            if (s.matches(crypto ? "[A-Z0-9]{1,10}" : "\\^?[A-Z0-9][A-Z0-9.=-]{0,11}") && !out.contains(s) && out.size() < MAX) out.add(s);
        }
        if (out.isEmpty()) for (String s : (crypto ? CRYPTO : STOCKS).split(",")) out.add(s);
        return out;
    }

    /** The list as the owner would type it. */
    static String typed(List<String> l) {
        List<String> out = new ArrayList<>();
        for (String s : l) out.add(name(s, 1));
        return String.join(", ", out);
    }

    static String name(Context c, String symbol) { return name(symbol, Prefs.arabic(c) ? 3 : 2); }

    private static String name(String symbol, int column) {
        for (String[] n : NAMES) if (n[0].equals(symbol)) return n[column];
        return symbol;
    }

    static String price(Quote q, boolean crypto) {
        String s = String.format(Locale.US, q.price >= 1000 ? "%,.0f" : q.price >= 1 ? "%,.2f" : q.price >= 0.01 ? "%.4f" : "%.8f", q.price);
        return crypto || !q.symbol.matches("\\^.*|.*[.=].*") ? "$" + s : s;
    }

    static String change(Quote q) {
        return (q.change >= 0.005 ? "▲" : q.change <= -0.005 ? "▼" : "") + String.format(Locale.US, "%.2f%%", Math.abs(q.change));
    }

    /** What is known now, in the owner's order; empty when it is off or older than an hour. */
    static List<Quote> quotes(Context c, boolean crypto) {
        List<Quote> out = new ArrayList<>();
        if (!on(c, crypto)) return out;
        try {
            String k = crypto ? "crypto" : "stocks";
            SharedPreferences p = Prefs.of(c);
            if (Math.abs(System.currentTimeMillis() - p.getLong(k + "_at", 0)) > OLD) return out;
            JSONObject o = new JSONObject(p.getString(k + "_data", "{}"));
            for (String s : list(c, crypto)) {
                JSONArray a = o.optJSONArray(s);
                if (a != null) out.add(new Quote(s, a.getDouble(0), a.getDouble(1)));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Asks again when it is time to; changed runs on the main thread if something new came. */
    static void refresh(Context context, boolean now, Runnable changed) {
        Context c = context.getApplicationContext();
        long t = System.currentTimeMillis();
        boolean any = false, stale = false;
        for (boolean crypto : new boolean[]{false, true}) {
            if (!on(c, crypto)) continue;
            any = true;
            if (Math.abs(t - Prefs.of(c).getLong((crypto ? "crypto" : "stocks") + "_at", 0)) > EVERY) stale = true;
        }
        if (!any || busy || !now && (!stale || Math.abs(t - tried) < RETRY)) return;
        tried = t;
        busy = true;
        worker.execute(() -> {
            boolean dirty = false;
            for (boolean crypto : new boolean[]{false, true}) {
                if (!on(c, crypto)) continue;
                List<String> want = list(c, crypto);
                Map<String, Quote> got = crypto ? crypto(want) : stocks(want);
                // Asked again: the owner may have changed the list meanwhile.
                if (got.isEmpty() || !want.equals(list(c, crypto))) continue;
                JSONObject o = new JSONObject();
                try {
                    for (Quote q : got.values()) o.put(q.symbol, new JSONArray().put(q.price).put(q.change));
                } catch (Exception e) {
                    continue;
                }
                String k = crypto ? "crypto" : "stocks";
                Prefs.of(c).edit().putString(k + "_data", o.toString()).putLong(k + "_at", System.currentTimeMillis()).apply();
                dirty = true;
            }
            boolean d = dirty;
            main.post(() -> {
                busy = false;
                if (d || now) changed.run();
            });
        });
    }

    static Map<String, Quote> stocks(List<String> want) {
        Map<String, Quote> out = new LinkedHashMap<>();
        try {
            JSONObject o = Net.json("https://query1.finance.yahoo.com/v8/finance/spark?range=1d&interval=1d&symbols=" + enc(String.join(",", want)));
            for (String s : want) {
                JSONObject q = o.optJSONObject(s);
                JSONArray close = q == null ? null : q.optJSONArray("close");
                double price = q == null ? Double.NaN : q.optDouble("fulldayPrice", close == null ? Double.NaN : close.optDouble(close.length() - 1));
                double before = q == null ? Double.NaN : q.optDouble("chartPreviousClose");
                put(out, s, price, q == null ? Double.NaN : q.optDouble("fulldayChangePercent", (price / before - 1) * 100));
            }
        } catch (Exception ignored) {
        }
        if (!out.isEmpty()) return out;
        try {
            List<String> l = new ArrayList<>();
            for (String s : want) l.add(cnbc(s));
            JSONObject o = Net.json("https://quote.cnbc.com/quote-html-webservice/restQuote/symbolType/symbol?requestMethod=itv&noform=1"
                    + "&partnerId=2&fund=0&exthrs=0&output=json&symbols=" + enc(String.join("|", l)));
            JSONArray a = o.getJSONObject("FormattedQuoteResult").getJSONArray("FormattedQuote");
            for (String s : want) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject q = a.getJSONObject(i);
                    if (cnbc(s).equals(q.optString("symbol")) && !out.containsKey(s)) put(out, s, number(q.optString("last")), number(q.optString("change_pct")));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static Map<String, Quote> crypto(List<String> want) {
        Map<String, Quote> out = new LinkedHashMap<>();
        try {
            JSONObject o = Net.json("https://api.coingecko.com/api/v3/simple/price?vs_currencies=usd&include_24hr_change=true&symbols="
                    + enc(String.join(",", want).toLowerCase(Locale.ROOT)));
            for (String s : want) {
                JSONObject q = o.optJSONObject(s.toLowerCase(Locale.ROOT));
                if (q != null) put(out, s, q.optDouble("usd"), q.optDouble("usd_24h_change"));
            }
        } catch (Exception ignored) {
        }
        for (String s : want) {
            if (out.containsKey(s)) continue;
            try {
                JSONObject q = Net.json("https://api.exchange.coinbase.com/products/" + s + "-USD/stats");
                double last = q.optDouble("last");
                put(out, s, last, (last / q.optDouble("open") - 1) * 100);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static void put(Map<String, Quote> out, String s, double price, double change) {
        if (price > 0 && !Double.isInfinite(price) && !Double.isNaN(change) && !Double.isInfinite(change)) out.put(s, new Quote(s, price, change));
    }

    private static String cnbc(String s) { return "^GSPC".equals(s) ? ".SPX" : "^DJI".equals(s) ? ".DJI" : "^IXIC".equals(s) ? ".IXIC" : s; }

    private static double number(String s) {
        try {
            return "UNCH".equals(s) ? 0 : Double.parseDouble(s.replaceAll("[,%+]", ""));
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }
}
