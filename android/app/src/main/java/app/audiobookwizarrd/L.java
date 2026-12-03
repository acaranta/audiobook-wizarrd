package app.audiobookwizarrd;

import android.content.Context;
import java.util.Locale;

/** Sprache der App-Texte (Dialoge, Download-Stand, Benachrichtigungen). Die Seite meldet die Sprache der Oberfläche
 *  über die Brücke; bis dahin gilt die Sprache des Geräts. */
final class L {
    private static volatile String lang;
    private static volatile String order = "dmy";

    private L() {}

    static void load(Context c) {
        if (lang == null) {
            lang = c.getSharedPreferences("abw", Context.MODE_PRIVATE).getString("lang", null);
            order = c.getSharedPreferences("abw", Context.MODE_PRIVATE).getString("date_order", "dmy");
        }
    }

    /** Neue Sprache merken. Liefert true, wenn sie sich geändert hat. */
    static boolean set(Context c, String value) {
        if (!"de".equals(value) && !"en".equals(value) && !"fr".equals(value)) return false;
        load(c);
        boolean changed = !value.equals(code());
        lang = value;
        c.getSharedPreferences("abw", Context.MODE_PRIVATE).edit().putString("lang", value).apply();
        return changed;
    }

    static String code() {
        String l = lang;
        if (l != null) return l;
        String device = Locale.getDefault().getLanguage();
        return "de".equals(device) || "fr".equals(device) ? device : "en";
    }

    /** Text in der Sprache der App; ohne französische Fassung gilt auf Französisch die englische. */
    static String t(String de, String en) { return t(de, en, en); }

    static String t(String de, String en, String fr) {
        String l = code();
        return "de".equals(l) ? de : "fr".equals(l) ? fr : en;
    }

    /** Reihenfolge im Datum, wie die Oberfläche sie gewählt hat (dmy, mdy, ymd), für Daten in Push-Meldungen. */
    static String dateOrder() { return order; }

    /** Neue Reihenfolge merken. Liefert true, wenn sie sich geändert hat. */
    static boolean setDateOrder(Context c, String value) {
        if (!"dmy".equals(value) && !"mdy".equals(value) && !"ymd".equals(value)) return false;
        load(c);
        boolean changed = !value.equals(order);
        order = value;
        c.getSharedPreferences("abw", Context.MODE_PRIVATE).edit().putString("date_order", value).apply();
        return changed;
    }
}
