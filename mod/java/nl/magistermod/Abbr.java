package nl.magistermod;

import android.content.Context;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Short names for subjects ("SK") and teachers ("DOEJ"), used by the school week view,
 * the notifications and the widget.
 *
 * Subjects, first match wins:
 *  1. your own abbreviation (Instellingen -> Afkortingen -> Vakken)
 *  2. the usual Dutch school abbreviation of the subject's name (Scheikunde -> SK,
 *     Engelse taal en literatuur -> EN, Wiskunde B -> WisB, Lichamelijke opvoeding -> LO)
 *  3. lessons without a subject are named like "biolv - doej - g1.biolv1" (subject code,
 *     teacher, group): the school's subject code, mapped to the usual one if known
 *     (schk -> SK), otherwise as is (BIOLV)
 *  4. otherwise made up: one word -> its first three letters (Filosofie -> FIL), more
 *     words -> their initials without "en", "taal", ... (Culturele en kunstzinnige
 *     vorming -> CKV)
 * Teachers: your own abbreviation, else the first three letters of the last name
 * (without "van", "de", ...; the first part of a double name) and the first initial:
 * J. Doe -> DOEJ, A.B. van der Doe -> DOEA, J. Doe - Smith -> DOEJ.
 *
 * Names are collected as they are seen (files/mmplus/abbr_seen.json) for the settings
 * page and for the agenda page, which gets the whole table as window.__mmAbbr.
 */
final class Abbr {
    static final String OWN = "abbr.json", SEEN = "abbr_seen.json";
    static final String SUBJECTS = "s", TEACHERS = "t";

    private static final Pattern LESSON_CODE = Pattern.compile("^\\s*(\\S+)\\s+-\\s+\\S+.*\\s-\\s+\\S+\\s*$");

    // ---------------------------------------------------------------- keys

    /** What a subject is known as: the school's code for "code - teacher - group" names, else the name. */
    static String subjectKey(String raw) {
        if (raw == null) return "";
        Matcher m = LESSON_CODE.matcher(raw);
        if (m.matches()) return m.group(1).toLowerCase(Locale.ROOT);
        return Checker.cap(raw.trim());
    }

    static boolean isCode(String key) { return !key.isEmpty() && !key.contains(" ") && key.equals(key.toLowerCase(Locale.ROOT)); }

    static String teacherKey(String raw) { return raw == null ? "" : raw.trim(); }

    // ---------------------------------------------------------------- automatic subjects

    static final Map<String, String> NAMES = new HashMap<>(), CODES = new HashMap<>();
    private static void names(String abbr, String... ns) { for (String n : ns) NAMES.put(n, abbr); }
    private static void codes(String abbr, String... cs) { for (String c : cs) CODES.put(c, abbr); }
    static {
        names("NE", "nederlands", "nederlandse");
        names("EN", "engels", "engelse");
        names("DU", "duits", "duitse");
        names("FA", "frans", "franse");
        names("SP", "spaans", "spaanse");
        names("IT", "italiaans", "italiaanse");
        names("CH", "chinees", "chinese");
        names("TU", "turks", "turkse");
        names("AR", "arabisch", "arabische");
        names("RU", "russisch", "russische");
        names("FRI", "fries", "friese");
        names("LA", "latijn", "latijnse");
        names("GR", "grieks", "griekse");
        names("KCV", "klassieke culturele vorming");
        names("WI", "wiskunde");
        names("NA", "natuurkunde");
        names("SK", "scheikunde");
        names("BI", "biologie");
        names("AK", "aardrijkskunde");
        names("GS", "geschiedenis");
        names("EC", "economie");
        names("BEC", "bedrijfseconomie");
        names("M&O", "management en organisatie");
        names("MA", "maatschappijleer");
        names("MAW", "maatschappijwetenschappen");
        names("FI", "filosofie");
        names("LO", "lichamelijke opvoeding", "gym");
        names("BSM", "bewegen sport en maatschappij");
        names("IN", "informatica");
        names("NLT", "natuur leven en technologie");
        names("CKV", "culturele en kunstzinnige vorming");
        names("KUA", "kunst", "kunst algemeen");
        names("MU", "muziek");
        names("TE", "tekenen");
        names("BV", "beeldende vorming");
        names("DR", "drama");
        names("DA", "dans");
        names("HV", "handvaardigheid");
        names("MEN", "mentorles", "mentoruur", "mentor");
        names("LEV", "levensbeschouwing");
        names("GD", "godsdienst");
        names("ANW", "algemene natuurwetenschappen");
        names("O&O", "onderzoeken en ontwerpen", "onderzoek en ontwerpen");
        names("SU", "studieuur", "studie uur", "studiemiddag");
        names("TN", "techniek");
        names("SCI", "science");
        names("M&N", "mens en natuur");
        names("M&M", "mens en maatschappij");
        names("RE", "rekenen");
        names("PWS", "profielwerkstuk");
        names("LOB", "loopbaanorientatie en begeleiding", "loopbaanbegeleiding", "loopbaanorientatie");

        codes("NE", "ne", "ned", "netl", "nltl");
        codes("EN", "en", "eng", "entl");
        codes("DU", "du", "dutl");
        codes("FA", "fa", "fr", "fatl");
        codes("SP", "sp", "sptl");
        codes("LA", "la", "lat", "latc", "ltc");
        codes("GR", "gr", "grc", "grtc", "gtc");
        codes("WisA", "wa", "wisa");
        codes("WisB", "wb", "wisb");
        codes("WisC", "wc", "wisc");
        codes("WisD", "wd", "wisd");
        codes("WI", "wi", "wis");
        codes("NA", "na", "nat");
        codes("SK", "sk", "schk");
        codes("BI", "bi", "bio", "biol");
        codes("AK", "ak");
        codes("GS", "gs", "ges", "gesch");
        codes("EC", "ec", "eco", "econ");
        codes("BEC", "bec", "beco");
        codes("MA", "ma", "maat");
        codes("MAW", "maw");
        codes("FI", "fi", "fil", "filo");
        codes("LO", "lo");
        codes("IN", "in", "inf", "info");
        codes("NLT", "nlt");
        codes("CKV", "ckv");
        codes("KCV", "kcv");
        codes("MU", "mu", "muz");
        codes("TE", "te", "tek");
        codes("DR", "dr");
        codes("MEN", "men", "ment", "mentor");
    }

    private static final HashSet<String> STOP = new HashSet<>(Arrays.asList(
        "en", "de", "het", "van", "voor", "in", "op", "met", "der", "taal", "cultuur", "literatuur"));

    static String plain(String s) {
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9&]+", " ").trim();
    }

    static String autoSubject(String key) {
        if (key == null || key.trim().isEmpty()) return "";
        if (isCode(key) && !key.matches(".*[^a-z0-9].*")) {                 // the school's own code
            String c = CODES.get(key);
            if (c == null) c = CODES.get(key.replaceAll("\\d+$", ""));
            if (c != null) return c;
            if (key.length() <= 6) return key.toUpperCase(Locale.ROOT);
        }
        String p = plain(key);
        String[] w = p.split(" ");
        // "Wiskunde B", "Frans 2": a level at the end
        String variant = "";
        if (w.length > 1 && w[w.length - 1].matches("[a-d]|\\d")) {
            variant = w[w.length - 1].toUpperCase(Locale.ROOT);
            p = p.substring(0, p.lastIndexOf(' ')).trim();
            w = p.split(" ");
        }
        String stem = p.replaceAll(" (taal )?(en|&) (literatuur|cultuur)$", "").replaceAll(" taal$", "");
        String a = NAMES.get(stem);
        if (a == null) a = NAMES.get(p);
        if (a == null) a = NAMES.get(w[0]);                                   // "Biologie (verrijking)"
        if (a != null) return "WI".equals(a) && !variant.isEmpty() ? "Wis" + variant : a + variant;
        // made up
        List<String> words = new ArrayList<>();
        for (String x : w) if (!x.isEmpty() && !STOP.contains(x)) words.add(x);
        if (words.isEmpty()) words.add(w[0]);
        String first = words.get(0);
        if (words.size() == 1 || (!key.contains(" ") && first.length() <= 4)) {
            return (first.length() <= 3 ? first : first.substring(0, 3)).toUpperCase(Locale.ROOT) + variant;
        }
        StringBuilder sb = new StringBuilder();
        for (String x : words) if (sb.length() < 4) sb.append(x.charAt(0));
        return sb.toString().toUpperCase(Locale.ROOT) + variant;
    }

    // ---------------------------------------------------------------- automatic teachers

    private static final HashSet<String> PREFIX = new HashSet<>(Arrays.asList(
        "van", "de", "der", "den", "het", "'t", "t", "ten", "ter", "te", "in", "op", "von", "la", "le", "du", "d'", "l'", "da", "di", "del", "dos", "el", "al", "vd", "v.d."));

    static String autoTeacher(String name) {
        if (name == null) return "";
        String n = name.trim();
        if (n.isEmpty()) return "";
        String initial = "", last;
        int comma = n.indexOf(',');
        if (comma > 0) {                                           // "Doe, J."
            String rest = n.substring(comma + 1).trim();
            initial = rest.isEmpty() ? "" : rest.substring(0, 1);
            n = n.substring(0, comma).trim();
        }
        int dash = n.indexOf(" - ");
        if (dash > 0) n = n.substring(0, dash).trim();             // double name: the first one
        String[] t = n.split("\\s+");
        int i = 0;
        if (comma < 0) {
            while (i < t.length - 1 && (t[i].contains(".") || t[i].length() == 1)) {
                if (initial.isEmpty()) initial = t[i].replace(".", "").isEmpty() ? "" : t[i].substring(0, 1);
                i++;
            }
            if (initial.isEmpty() && t.length > 1 && Character.isUpperCase(t[0].charAt(0)) && !PREFIX.contains(t[0].toLowerCase(Locale.ROOT))) {
                initial = t[0].substring(0, 1);                    // "John Doe"
                i = 1;
            }
        }
        while (i < t.length - 1 && PREFIX.contains(t[i].toLowerCase(Locale.ROOT))) i++;
        last = t[i].split("-")[0];
        String letters = Normalizer.normalize(last, Normalizer.Form.NFD).replaceAll("[^\\p{L}]", "");
        if (letters.isEmpty()) return n.toUpperCase(Locale.ROOT);
        String a = letters.substring(0, Math.min(3, letters.length())) + initial;
        return Normalizer.normalize(a, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- with your own ones

    /** Your abbreviations plus the automatic ones; read once, use for many names. */
    static final class Table {
        final JSONObject own;
        Table(JSONObject own) { this.own = own; }

        String subjectOne(String raw) {
            String k = subjectKey(raw);
            JSONObject o = own.optJSONObject(SUBJECTS);
            String v = o == null ? "" : o.optString(k, "");
            return v.isEmpty() ? autoSubject(k) : v;
        }

        String subjects(List<String> raws) {
            StringBuilder sb = new StringBuilder();
            for (String r : raws) { String a = subjectOne(r); if (!a.isEmpty()) sb.append(sb.length() > 0 ? "/" : "").append(a); }
            return sb.toString();
        }

        String teacher(String raw) {
            String k = teacherKey(raw);
            JSONObject o = own.optJSONObject(TEACHERS);
            String v = o == null ? "" : o.optString(k, "");
            return v.isEmpty() ? autoTeacher(k) : v;
        }

        String teachers(List<String> raws) {
            StringBuilder sb = new StringBuilder();
            for (String r : raws) { String a = teacher(r); if (!a.isEmpty()) sb.append(sb.length() > 0 ? ", " : "").append(a); }
            return sb.toString();
        }
    }

    static Table table(Context c) { return new Table(Store.read(c, OWN)); }

    /** Your own abbreviation for this key, "" if none. */
    static String own(Context c, String kind, String key) {
        JSONObject o = Store.read(c, OWN).optJSONObject(kind);
        return o == null ? "" : o.optString(key, "");
    }

    static void setOwn(Context c, String kind, String key, String value, String auto) {
        synchronized (Abbr.class) {
            try {
                JSONObject all = Store.read(c, OWN);
                JSONObject o = all.optJSONObject(kind);
                if (o == null) { o = new JSONObject(); all.put(kind, o); }
                String v = value == null ? "" : value.trim();
                if (v.isEmpty() || v.equals(auto)) o.remove(key); else o.put(key, v);
                Store.write(c, OWN, all);
            } catch (Throwable ignored) { }
        }
    }

    // ---------------------------------------------------------------- names seen

    /** Remember these names (for the settings page and the agenda). True if any was new. */
    static boolean see(Context c, Collection<String> subjects, Collection<String> teachers) {
        synchronized (Abbr.class) {
            try {
                JSONObject seen = Store.read(c, SEEN);
                boolean added = add(seen, SUBJECTS, subjects) | add(seen, TEACHERS, teachers);
                if (added) Store.write(c, SEEN, seen);
                return added;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    private static boolean add(JSONObject seen, String kind, Collection<String> names) throws Exception {
        if (names == null || names.isEmpty()) return false;
        JSONObject o = seen.optJSONObject(kind);
        if (o == null) { o = new JSONObject(); seen.put(kind, o); }
        boolean added = false;
        long now = System.currentTimeMillis();
        for (String n : names) {
            if (n == null || n.trim().isEmpty() || o.has(n)) continue;
            o.put(n, now);
            added = true;
        }
        return added;
    }

    /** Every name seen of this kind (as it came from Magister). */
    static List<String> seen(Context c, String kind) {
        JSONObject o = Store.read(c, SEEN).optJSONObject(kind);
        List<String> out = new ArrayList<>();
        if (o != null) for (Iterator<String> it = o.keys(); it.hasNext(); ) out.add(it.next());
        return out;
    }

    /** {"s": {name: abbreviation}, "t": {...}} for every name seen: window.__mmAbbr. */
    static String jsMap(Context c) {
        synchronized (JS) {
            String stamp = Store.stamp(c, OWN, SEEN);
            if (!stamp.equals(JS[0])) { JS[1] = makeJsMap(c); JS[0] = stamp; }
            return JS[1];
        }
    }

    private static final String[] JS = new String[2];         // for which files, the answer

    private static String makeJsMap(Context c) {
        try {
            Table t = table(c);
            JSONObject s = new JSONObject(), d = new JSONObject();
            for (String n : seen(c, SUBJECTS)) s.put(n, t.subjectOne(n));
            for (String n : seen(c, TEACHERS)) d.put(n, t.teacher(n));
            JSONObject all = new JSONObject();
            all.put(SUBJECTS, s);
            all.put(TEACHERS, d);
            return all.toString();
        } catch (Throwable e) {
            return "{\"s\":{},\"t\":{}}";
        }
    }

    /** Abbreviations changed: tell the open agenda and the widget. */
    static void changed(Context c) {
        Inject.pushAbbr(c);
        NextLessonWidget.refresh(c);
        DayWidget.refresh(c);
    }

    private Abbr() { }
}
