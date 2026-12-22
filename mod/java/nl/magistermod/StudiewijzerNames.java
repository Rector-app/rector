package nl.magistermod;

import java.text.Collator;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Studiewijzer titles -> subject + period, for the grouped Studiewijzers page
 * ("Biologie   [Periode 1] [Periode 2]").
 *
 * Schools name them in every possible way ("ABC 4wisB2 kwintaal 1 2627 DOEJ",
 * "ABC English form 3 term 2", "Biologie 4V P2 2026-2027", "H4 nask1 periode 1 en 2"),
 * so a title is taken apart step by step:
 *  1. period: a period word with its number(s) - periode, per, P2, kwintaal, kwartaal,
 *     trimester, term, blok, tijdvak, quarter, semester, "2e periode", "periode 2 & 3",
 *     "p1-p3". A number without such a word (as in "klas 5") is never a period.
 *  2. noise: school years (2627, 2026-2027, 26/27), class and level (klas 5, form 5,
 *     5V, V5, havo 4, 5vwo), words every title of the school starts with ("ABC"),
 *     teacher codes (known from the timetable, or a capital code at the end).
 *  3. subject: the first word (or words) that is a known subject, in Dutch or English
 *     or as a school code, also inside group codes like "4wisB2" -> Wiskunde B. Short
 *     codes only count in capitals ("EN", not the word "en"). Otherwise what is left
 *     of the title is the subject.
 *  4. one row per subject, alphabetical; inside a row the periods in order. Titles
 *     without a period get what tells them apart from the others in their row, or
 *     "Openen".
 */
final class StudiewijzerNames {
    static final class Entry {
        final int index;              // position in the app's list
        final String title;
        String key, name;             // subject: grouping key and how it's shown
        boolean known;                // a subject we recognised
        int[] periods = new int[0];
        String periodWord = "Periode";
        boolean ownWord;              // the user chose the period word (StudiewijzerOwn)
        boolean wordSure;             // the title spelled the word out (not "kw2", "P2")
        String rest = "";             // what's left after subject and noise (for labels)
        String label;
        Entry(int index, String title) { this.index = index; this.title = title == null ? "" : title; }
        int firstPeriod() { return periods.length == 0 ? Integer.MAX_VALUE : periods[0]; }
    }

    static final class Group {
        String name;
        final List<Entry> entries = new ArrayList<>();
    }

    // ---------------------------------------------------------------- subjects

    private static final Map<String, String> DISPLAY = new HashMap<>(), ENGLISH = new HashMap<>();
    private static void show(String abbr, String name) { DISPLAY.put(abbr, name); }
    static {
        show("NE", "Nederlands"); show("EN", "Engels"); show("DU", "Duits"); show("FA", "Frans"); show("SP", "Spaans");
        show("IT", "Italiaans"); show("CH", "Chinees"); show("TU", "Turks"); show("AR", "Arabisch"); show("RU", "Russisch");
        show("FRI", "Fries"); show("LA", "Latijn"); show("GR", "Grieks"); show("KCV", "KCV");
        show("WI", "Wiskunde"); show("WisA", "Wiskunde A"); show("WisB", "Wiskunde B"); show("WisC", "Wiskunde C"); show("WisD", "Wiskunde D");
        show("NA", "Natuurkunde"); show("SK", "Scheikunde"); show("BI", "Biologie"); show("AK", "Aardrijkskunde");
        show("GS", "Geschiedenis"); show("EC", "Economie"); show("BEC", "Bedrijfseconomie"); show("M&O", "M&O");
        show("MA", "Maatschappijleer"); show("MAW", "Maatschappijwetenschappen"); show("FI", "Filosofie");
        show("LO", "Lichamelijke opvoeding"); show("BSM", "BSM"); show("IN", "Informatica"); show("NLT", "NLT");
        show("CKV", "CKV"); show("KUA", "Kunst"); show("MU", "Muziek"); show("TE", "Tekenen"); show("BV", "Beeldende vorming");
        show("DR", "Drama"); show("DA", "Dans"); show("HV", "Handvaardigheid"); show("MEN", "Mentoraat");
        show("LEV", "Levensbeschouwing"); show("GD", "Godsdienst"); show("ANW", "ANW"); show("O&O", "O&O");
        show("SU", "Studie-uur"); show("TN", "Techniek"); show("SCI", "Science"); show("M&N", "Mens en natuur");
        show("M&M", "Mens en maatschappij"); show("RE", "Rekenen"); show("PWS", "Profielwerkstuk"); show("LOB", "LOB");
        show("NASK", "NaSk");

        String[][] en = {
            { "english", "EN" }, { "dutch", "NE" }, { "german", "DU" }, { "french", "FA" }, { "spanish", "SP" },
            { "latin", "LA" }, { "greek", "GR" }, { "mathematics", "WI" }, { "maths", "WI" }, { "math", "WI" },
            { "physics", "NA" }, { "chemistry", "SK" }, { "biology", "BI" }, { "geography", "AK" }, { "history", "GS" },
            { "economics", "EC" }, { "philosophy", "FI" }, { "music", "MU" }, { "arts", "KUA" }, { "art", "KUA" },
            { "physical education", "LO" }, { "computer science", "IN" }, { "social studies", "MA" },
            { "nask", "NASK" }, { "natuurscheikunde", "NASK" }, { "natuur en scheikunde", "NASK" }, { "natuur scheikunde", "NASK" },
        };
        for (String[] p : en) ENGLISH.put(p[0], p[1]);
    }

    /** Two-letter words that are real words too: as a subject code only in capitals. */
    private static final Set<String> SHORT_WORDS = new HashSet<>(Arrays.asList(
        "en", "in", "de", "te", "op", "na", "ma", "la", "re", "da", "is", "of", "om", "al", "as", "at", "on", "to",
        "it", "me", "we", "he", "ze", "je", "af", "er", "do", "ga", "zo", "nu"));

    /** A known subject in these words (lower case, plain): its abbreviation and how many words it took. */
    private static String[] subjectAt(List<String> lower, List<String> orig, int i) {
        // phrases first (longest), then one word
        for (int n = Math.min(4, lower.size() - i); n >= 1; n--) {
            String p = String.join(" ", lower.subList(i, i + n));
            String a = Abbr.NAMES.get(p);
            if (a == null) a = ENGLISH.get(p);
            if (a == null && n == 1) a = Abbr.NAMES.get(p.replaceAll("se$", "s"));      // "engelse" -> "engels"
            if (a != null) {
                // "Wiskunde B", "wis b"
                if ("WI".equals(a) && i + n < lower.size() && lower.get(i + n).matches("[a-d]")) return new String[] { "Wis" + lower.get(i + n).toUpperCase(Locale.ROOT), String.valueOf(n + 1) };
                return new String[] { a, String.valueOf(n) };
            }
        }
        // a code, maybe inside a group code: "4wisB2" -> "wisb", "nat", "LTC"
        String w = lower.get(i), o = orig.get(i);
        String core = w.replaceAll("^\\d+", "").replaceAll("\\d+$", "");
        boolean attached = !core.equals(w);
        if (core.isEmpty() || core.matches(".*\\d.*")) return null;
        String a = Abbr.CODES.get(core);
        if (a == null && core.length() >= 4) a = Abbr.NAMES.get(core);                      // "5biologie2"
        if (a == null && core.length() >= 4) a = ENGLISH.get(core);
        if (a == null) return null;
        if (core.length() <= 2 && !attached && SHORT_WORDS.contains(core) && !o.equals(o.toUpperCase(Locale.ROOT))) return null;   // "en", "na" as words
        if ("WI".equals(a) && i + 1 < lower.size() && lower.get(i + 1).matches("[a-d]")) return new String[] { "Wis" + lower.get(i + 1).toUpperCase(Locale.ROOT), "2" };
        return new String[] { a, "1" };
    }

    // ---------------------------------------------------------------- periods

    private static final String PWORD = "periode|per|kwintaal|kwartaal|kwart|trimester|tri|semester|sem|term|blok|tijdvak|quarter|qtr|kw|tv";
    private static final String JOIN = "\\s*(?:&|\\+|/|,|-|–|en|and|t/m|tm|tot en met)\\s*(?:(?:" + PWORD + "|p|q|t)\\s*\\.?\\s*)?";
    private static final Pattern PERIOD = Pattern.compile(
        "(?<![\\p{L}])(" + PWORD + ")\\s*\\.?\\s*(\\d{1,2})((?:" + JOIN + "\\d{1,2})*)(?![\\p{L}\\d])"
        + "|(?<![\\p{L}\\d])([pqt])\\.?\\s?(\\d)((?:" + JOIN + "\\d)*)(?![\\p{L}\\d])", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORDINAL = Pattern.compile(
        "(?<![\\p{L}\\d])(eerste|tweede|derde|vierde|vijfde|zesde|first|second|third|fourth|fifth|1e|2e|3e|4e|5e|6e|1ste|2de|3de|4de|5de)\\s+(" + PWORD + ")(?![\\p{L}])",
        Pattern.CASE_INSENSITIVE);
    private static final List<String> ORD = Arrays.asList("eerste", "tweede", "derde", "vierde", "vijfde", "zesde");
    private static final List<String> ORD_EN = Arrays.asList("first", "second", "third", "fourth", "fifth");

    /** Takes the period(s) out of s (into e); returns the rest. */
    private static String takePeriods(String s, Entry e) {
        TreeSet<Integer> ps = new TreeSet<>();
        String word = null;
        Matcher m = PERIOD.matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String w = m.group(1) != null ? m.group(1) : m.group(4);
            String first = m.group(1) != null ? m.group(2) : m.group(5);
            String more = m.group(1) != null ? m.group(3) : m.group(6);
            int a = Integer.parseInt(first);
            if (a < 1 || a > 12) { m.appendReplacement(out, Matcher.quoteReplacement(m.group())); continue; }
            ps.add(a);
            int prev = a;
            if (more != null && !more.isEmpty()) {
                Matcher n = Pattern.compile("([^\\d]*?)(\\d{1,2})").matcher(more);
                while (n.find()) {
                    int b = Integer.parseInt(n.group(2));
                    if (b < 1 || b > 12) continue;
                    boolean range = n.group(1).matches(".*(-|–|t/m|tm|tot).*");
                    if (range && b > prev) for (int k = prev + 1; k <= b; k++) ps.add(k);   // "1 t/m 3", "p1-p3"
                    ps.add(b);
                    prev = b;
                }
            }
            if (word == null) word = w.toLowerCase(Locale.ROOT);
            m.appendReplacement(out, " ");
        }
        m.appendTail(out);
        s = out.toString();
        m = ORDINAL.matcher(s);
        out = new StringBuffer();
        while (m.find()) {
            String o = m.group(1).toLowerCase(Locale.ROOT);
            int a = o.matches("\\d.*") ? Integer.parseInt(o.replaceAll("\\D", "")) : ORD.contains(o) ? ORD.indexOf(o) + 1 : ORD_EN.indexOf(o) + 1;
            if (a >= 1) ps.add(a);
            if (word == null) word = m.group(2).toLowerCase(Locale.ROOT);
            m.appendReplacement(out, " ");
        }
        m.appendTail(out);
        if (!ps.isEmpty()) {
            e.periods = ps.stream().mapToInt(Integer::intValue).toArray();
            e.periodWord = word == null ? "Periode" : word.startsWith("sem") ? "Semester" : word.startsWith("kwint") ? "Kwintaal" : "Periode";
            // "kw" (kwintaal or kwartaal?), "p2", "term", "blok": a guess, the list's main word wins
            e.wordSure = word != null && !word.equals("kw") && word.length() > 1;
        }
        return out.toString();
    }

    static String periodLabel(Entry e) {
        int[] p = e.periods;
        if (p.length == 0) return null;
        if (p.length == 1) return e.periodWord + " " + p[0];
        boolean run = true;
        for (int i = 1; i < p.length; i++) if (p[i] != p[i - 1] + 1) run = false;
        if (run && p.length >= 3) return e.periodWord + " " + p[0] + "–" + p[p.length - 1];
        StringBuilder sb = new StringBuilder(e.periodWord).append(' ');
        for (int i = 0; i < p.length; i++) sb.append(i == 0 ? "" : i == p.length - 1 ? " & " : ", ").append(p[i]);
        return sb.toString();
    }

    // ---------------------------------------------------------------- noise

    private static final Pattern YEARS = Pattern.compile(
        "(?<!\\d)(?:(?:19|20)\\d\\d\\s*[-/–]\\s*(?:(?:19|20)?\\d\\d)|\\d\\d\\s*[-/–]\\s*\\d\\d(?=\\D|$)|(?:sj|schooljaar)\\s*\\d{2,4}(?:\\s*[-/]\\s*\\d{2,4})?)(?!\\d)",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern CLASS = Pattern.compile(
        "(?<![\\p{L}\\d])(?:(?:klas|klassen|leerjaar|jaar|form|year|grade|groep|lj|kl)\\s*\\.?\\s*\\d{1,2}[a-z]?"
        + "|\\d{1,2}\\s*(?:vwo|havo|mavo|vmbo|gym|gymnasium|atheneum|tto|tl|kb|bb|gt|ath|v|h|a|g|m)"
        + "|(?:vwo|havo|mavo|vmbo|gym|gymnasium|atheneum|tto|tl|kb|bb|gt|ath|v|h|a|g|m)\\s*\\d{1,2}"
        + "|\\d{1,2}[a-z]{1,2}\\d?"
        + "|vwo|havo|mavo|vmbo|gymnasium|atheneum|tto|bovenbouw|onderbouw|tweede fase)(?![\\p{L}\\d])",
        Pattern.CASE_INSENSITIVE);

    private static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : s.split("[^\\p{L}\\p{N}&]+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    private static String plainWord(String w) {
        return Normalizer.normalize(w, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- all titles

    /**
     * Titles in the app's order -> rows to show. teachers: known teacher codes (any case),
     * so "DOEJ" in a title isn't taken for a subject name.
     */
    static List<Group> group(List<String> titles, Collection<String> teachers) { return group(titles, teachers, null); }

    /** As above, with your own subject/period for some titles (StudiewijzerOwn). */
    static List<Group> group(List<String> titles, Collection<String> teachers, Map<String, StudiewijzerOwn.Own> own) {
        Set<String> teacherCodes = new HashSet<>();
        if (teachers != null) for (String t : teachers) teacherCodes.add(t.toUpperCase(Locale.ROOT));

        // words most titles share (the school's name or prefix): not part of any subject
        Map<String, Integer> firstCount = new HashMap<>(), anyCount = new HashMap<>();
        for (String t : titles) {
            List<String> ws = words(t == null ? "" : t);
            if (!ws.isEmpty()) firstCount.merge(plainWord(ws.get(0)), 1, Integer::sum);
            for (String w : new HashSet<>(ws)) anyCount.merge(plainWord(w), 1, Integer::sum);
        }
        Set<String> common = new HashSet<>();
        int n = titles.size();
        if (n >= 3) {
            for (Map.Entry<String, Integer> c : firstCount.entrySet()) if (c.getValue() >= Math.max(2, Math.ceil(n * 0.5))) common.add(c.getKey());
            for (Map.Entry<String, Integer> c : anyCount.entrySet()) if (c.getValue() >= Math.ceil(n * 0.8) && !c.getKey().matches("\\d+")) common.add(c.getKey());
        }

        // a subject is never the school's name, also when most titles start with it (a short list)
        common.removeIf(w -> w.length() >= 3 && (Abbr.NAMES.containsKey(w) || ENGLISH.containsKey(w) || Abbr.CODES.containsKey(w)
            || Abbr.NAMES.keySet().stream().anyMatch(n2 -> n2.startsWith(w + " "))));

        List<Entry> all = new ArrayList<>();
        for (int i = 0; i < titles.size(); i++) {
            Entry e = parse(i, titles.get(i), common, teacherCodes);
            StudiewijzerOwn.Own o = own == null ? null : own.get(e.title);
            if (o != null) {
                if (o.subject != null && !o.subject.trim().isEmpty()) {
                    e.name = Character.toUpperCase(o.subject.trim().charAt(0)) + o.subject.trim().substring(1);
                    e.known = true;
                    e.rest = "";
                }
                if (o.periods != null) {
                    e.periods = o.periods.clone();
                    java.util.Arrays.sort(e.periods);
                    e.periodWord = "Semester".equals(o.word) || "Periode".equals(o.word) ? o.word : "Kwintaal";
                    e.ownWord = true;
                }
            }
            all.add(e);
        }

        // one period word for the whole list: a school says "kwintaal" in most titles and
        // "term 2" or "kw2" in a few; show the word most titles use everywhere (what you set
        // yourself stays)
        Map<String, Integer> wordCount = new HashMap<>();
        for (Entry e : all) if (e.periods.length > 0 && !e.ownWord && e.wordSure) wordCount.merge(e.periodWord, 1, Integer::sum);
        String mainWord = null;
        int best = 0;
        for (Map.Entry<String, Integer> w : wordCount.entrySet()) {
            int c = w.getValue();
            if (c > best || c == best && "Periode".equals(mainWord)) { mainWord = w.getKey(); best = c; }   // a tie: the specific word
        }
        if (mainWord != null) for (Entry e : all) if (e.periods.length > 0 && !e.ownWord) e.periodWord = mainWord;

        // rows by subject (by its name, so a studiewijzer you moved joins that row), alphabetical
        LinkedHashMap<String, Group> byKey = new LinkedHashMap<>();
        for (Entry e : all) {
            String k = plainWord(e.name);
            Group g = byKey.get(k);
            if (g == null) { g = new Group(); g.name = e.name; byKey.put(k, g); }
            g.entries.add(e);
        }
        List<Group> groups = new ArrayList<>(byKey.values());
        Collator col = Collator.getInstance(new Locale("nl", "NL"));
        col.setStrength(Collator.SECONDARY);
        groups.sort((a, b) -> col.compare(a.name, b.name));
        for (Group g : groups) {
            g.entries.sort((a, b) -> a.firstPeriod() != b.firstPeriod() ? Integer.compare(a.firstPeriod(), b.firstPeriod())
                : col.compare(a.title, b.title));
            labels(g);
        }
        return groups;
    }

    private static Entry parse(int index, String title, Set<String> common, Set<String> teacherCodes) {
        Entry e = new Entry(index, title);
        String s = takePeriods(" " + e.title + " ", e);
        s = YEARS.matcher(s).replaceAll(" ");
        s = CLASS.matcher(s).replaceAll(" ");
        List<String> orig = new ArrayList<>(), lower = new ArrayList<>();
        List<String> ws = words(s);
        for (int i = 0; i < ws.size(); i++) {
            String w = ws.get(i), p = plainWord(w);
            if (common.contains(p) && (i == 0 || p.length() > 1)) continue;          // the school's prefix
            if (p.matches("\\d{4}")) continue;                                      // 2627, 2026: school years
            orig.add(w);
            lower.add("&".equals(p) ? "en" : p);                                     // "Mens & Maatschappij"
        }
        // teacher codes: known ones anywhere; an unknown capital code only at the end
        for (int i = orig.size() - 1; i >= 0; i--) {
            String w = orig.get(i);
            boolean caps = w.length() >= 3 && w.length() <= 5 && w.equals(w.toUpperCase(Locale.ROOT)) && w.matches("\\p{L}+");
            boolean known = teacherCodes.contains(w.toUpperCase(Locale.ROOT)) && !Abbr.CODES.containsKey(lower.get(i));
            boolean last = i == orig.size() - 1 && orig.size() > 1 && caps && Abbr.CODES.get(lower.get(i)) == null && !DISPLAY.containsKey(w);
            if (known || last) { orig.remove(i); lower.remove(i); }
        }
        // the subject
        for (int i = 0; i < lower.size(); i++) {
            String[] hit = subjectAt(lower, orig, i);
            if (hit == null) continue;
            e.key = hit[0];
            e.known = true;
            e.name = DISPLAY.getOrDefault(hit[0], hit[0]);
            int used = Integer.parseInt(hit[1]);
            List<String> rest = new ArrayList<>(orig.subList(0, i));
            rest.addAll(orig.subList(Math.min(orig.size(), i + used), orig.size()));
            e.rest = String.join(" ", rest);
            return e;
        }
        List<String> named = new ArrayList<>();
        for (String w : orig) if (!w.matches("\\d+")) named.add(w);
        String name = String.join(" ", named).trim();
        if (name.isEmpty()) {
            // only a class and a period ("ABC form 6 term 2"): keep the class, drop the rest
            List<String> keep = new ArrayList<>();
            List<String> tw = words(YEARS.matcher(takePeriods(" " + e.title + " ", new Entry(0, ""))).replaceAll(" "));
            for (int i = 0; i < tw.size(); i++) {
                String p = plainWord(tw.get(i));
                if (common.contains(p) && (i == 0 || p.length() > 1) || p.matches("\\d{4}")) continue;
                keep.add(tw.get(i));
            }
            name = String.join(" ", keep).trim();
        }
        if (name.isEmpty()) name = e.title.trim();
        e.name = name.isEmpty() ? "Studiewijzer" : Character.toUpperCase(name.charAt(0)) + name.substring(1);
        e.key = "?" + plainWord(e.name);
        return e;
    }

    /** Chip texts: the period, else what tells this one apart within its row. */
    private static void labels(Group g) {
        for (Entry e : g.entries) {
            String p = periodLabel(e);
            if (p != null) { e.label = p; continue; }
            String own = "";
            if (g.entries.size() > 1 && !e.rest.isEmpty()) {
                // words of this one that not every other one in the row has ("Hoofdstuk 3")
                String[] ws = e.rest.split(" ");
                List<String> mine = new ArrayList<>();
                for (int i = 0; i < ws.length; i++) {
                    String w = ws[i];
                    boolean everywhere = true;
                    for (Entry o : g.entries) if (o != e && !(" " + o.rest.toLowerCase(Locale.ROOT) + " ").contains(" " + w.toLowerCase(Locale.ROOT) + " ")) everywhere = false;
                    if (everywhere) continue;
                    if (w.matches("\\d+") && i > 0 && (mine.isEmpty() || !mine.get(mine.size() - 1).equals(ws[i - 1]))) mine.add(ws[i - 1]);
                    mine.add(w);
                }
                own = String.join(" ", mine);
            }
            if (own.length() > 24) own = own.substring(0, 23) + "…";
            e.label = own.isEmpty() ? (g.entries.size() > 1 ? "Deel " + (g.entries.indexOf(e) + 1) : "Openen")
                : Character.toUpperCase(own.charAt(0)) + own.substring(1);
        }
    }

    /**
     * A subject as the school names it ("Nederlandse taal en literatuur", "wiskunde D", "biol")
     * -> how we show it ("Nederlands", "Wiskunde D", "Biologie"); only when the name starts with
     * the subject, otherwise just with a capital ("Beproeving Maatschappijleer").
     */
    static String subjectName(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        List<String> orig = words(raw.trim()), lower = new ArrayList<>();
        for (String w : orig) lower.add(plainWord(w));
        if (!lower.isEmpty()) {
            String[] hit = subjectAt(lower, orig, 0);
            if (hit != null) return DISPLAY.getOrDefault(hit[0], hit[0]);
        }
        String t = raw.trim();
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    private StudiewijzerNames() { }
}
