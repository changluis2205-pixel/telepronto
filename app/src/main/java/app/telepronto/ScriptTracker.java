package app.telepronto;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ubica en el guion las palabras que se van reconociendo.
 * No usa nada de Android, así se puede probar en cualquier computador.
 */
public final class ScriptTracker {

    private static final int TAIL = 10;      // palabras recientes que se comparan
    private static final int AHEAD = 60;     // hasta dónde puede saltar hacia adelante
    private static final int NEAR = 5;       // avance que no necesita confirmación
    private static final int BACK = 80;      // hasta dónde puede volver si repites una frase

    private final List<String> words = new ArrayList<>();     // sin tildes, para comparar
    private final List<Integer> starts = new ArrayList<>();   // posición de cada palabra en el texto
    private final List<Boolean> mute = new ArrayList<>();     // el motor no la conoce: no se puede oír
    private final List<String> phrases = new ArrayList<>();   // con tildes, para el reconocedor

    private int cursor = -1;                 // última palabra dicha
    private final List<String> history = new ArrayList<>();
    private int skip = 0;                    // palabras de la frase actual que ya no cuentan
    private int lastCount = 0;

    // Un salto largo (repetiste o te saltaste una frase) se confirma antes de mover el texto
    private int spoken = 0;                  // palabras oídas en frases ya cerradas
    private int spokenAtMove = 0;            // cuántas se habían oído en el último avance
    private int maybe = -1, maybeFrom = -1, maybeSpoken = 0;

    /** Dice si el motor de voz conoce una palabra. */
    public interface Vocabulary { boolean has(String word); }

    // Tiempo de voz sin avanzar, para no quedarse pegado en una palabra que el motor no entiende
    private int voicedMs = 0;
    private boolean passed = false;

    public ScriptTracker(String text) { this(text, w -> true); }

    public ScriptTracker(String text, Vocabulary vocab) {
        StringBuilder phrase = new StringBuilder();
        int inPhrase = 0;
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                if (c == '.' || c == '?' || c == '!' || c == ';' || c == ':') {
                    addPhrase(phrase); inPhrase = 0;
                }
                i++;
                continue;
            }
            int s = i;
            boolean digit = Character.isDigit(c);
            while (i < n) {
                char k = text.charAt(i);
                if (digit) {
                    boolean thousands = k == '.' && i + 3 < n && isDigits(text, i + 1, i + 4)
                            && (i + 4 >= n || !Character.isDigit(text.charAt(i + 4)));
                    if (!Character.isDigit(k) && !thousands) break;
                } else if (!Character.isLetter(k) && Character.getType(k) != Character.NON_SPACING_MARK) break;
                i++;
            }
            String raw = Normalizer.normalize(text.substring(s, i), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
            for (String w : digit ? numberWords(raw.replace(".", "")) : pieces(raw, vocab)) {
                words.add(plain(w));
                mute.add(!vocab.has(w));
                starts.add(s);
                if (phrase.length() > 0) phrase.append(' ');
                phrase.append(w);
                if (++inPhrase >= 40) { addPhrase(phrase); inPhrase = 0; }
            }
        }
        addPhrase(phrase);
    }

    /** Una palabra desconocida se busca en pedazos: "ideomotor" se oye como "ideo motor". */
    static String[] pieces(String w, Vocabulary v) {
        if (v.has(w) || w.length() < 6) return new String[]{w};
        int n = w.length(), bestMin = 0;
        String[] best = null;
        for (int i = 3; i <= n - 3; i++) {
            String a = w.substring(0, i), b = w.substring(i);
            if (v.has(a) && v.has(b) && Math.min(i, n - i) > bestMin) {
                bestMin = Math.min(i, n - i);
                best = new String[]{a, b};
            }
        }
        if (best != null) return best;
        for (int i = 3; i <= n - 6; i++) {
            if (!v.has(w.substring(0, i))) continue;
            for (int j = i + 3; j <= n - 3; j++) {
                int min = Math.min(i, Math.min(j - i, n - j));
                if (min > bestMin && v.has(w.substring(i, j)) && v.has(w.substring(j))) {
                    bestMin = min;
                    best = new String[]{w.substring(0, i), w.substring(i, j), w.substring(j)};
                }
            }
        }
        return best != null ? best : new String[]{w};
    }

    /**
     * Avisa cuánto tiempo de voz se oyó. Si toca una palabra que el motor no conoce, se da por dicha
     * cuando pasó el tiempo de pronunciarla. Una palabra larga mal entendida también se deja pasar, una sola vez.
     */
    public synchronized boolean voiced(int ms) {
        int next = cursor + 1;
        if (next >= words.size()) return false;
        voicedMs += ms;
        int len = words.get(next).length();
        boolean unknown = mute.get(next);
        if (unknown ? voicedMs < 250 + len * 65 : passed || len < 7 || voicedMs < 2200) return false;
        cursor = next;
        voicedMs = 0;
        if (!unknown) passed = true;
        maybe = -1;
        return true;
    }

    /** Palabras de distancia, sin contar las que no se pueden oír. */
    private int distance(int to) {
        if (to <= cursor) return to - cursor;
        int d = 0;
        for (int k = cursor + 1; k <= to; k++) if (!mute.get(k) || k == to) d++;
        return d;
    }

    private void addPhrase(StringBuilder b) {
        if (b.length() > 0) phrases.add(b.toString());
        b.setLength(0);
    }

    private static boolean isDigits(String t, int a, int b) {
        for (int k = a; k < b; k++) if (!Character.isDigit(t.charAt(k))) return false;
        return true;
    }

    public int size() { return words.size(); }

    /** Última palabra dicha (-1 si aún no empieza). */
    public synchronized int cursor() { return cursor; }

    /** Posición en el texto de la palabra que toca decir ahora. */
    public synchronized int nextOffset() {
        if (words.isEmpty()) return 0;
        return starts.get(Math.min(cursor + 1, words.size() - 1));
    }

    /** Lista de frases del guion, en el formato que espera Vosk. */
    public String grammar() {
        StringBuilder b = new StringBuilder("[");
        for (String p : new java.util.LinkedHashSet<>(phrases)) b.append('"').append(p).append("\", ");
        return b.append("\"[unk]\"]").toString();
    }

    /** Empieza una toma nueva: el reconocedor parte sin palabras. */
    public synchronized void newTake() {
        lastCount = 0;
        skip = 0;
        history.clear();
        spoken = 0;
        spokenAtMove = 0;
        maybe = -1;
        voicedMs = 0;
        passed = false;
    }

    /** El usuario movió el texto: se sigue desde la palabra que está en esa posición. */
    public synchronized void moveTo(int offset) {
        int k = 0;
        while (k < starts.size() && starts.get(k) < offset) k++;
        cursor = k - 1;
        history.clear();
        skip = lastCount;
        spokenAtMove = spoken + lastCount;
        maybe = -1;
        voicedMs = 0;
        passed = false;
    }

    /** Recibe lo reconocido en la frase actual. Devuelve true si cambió la posición. */
    public synchronized boolean hear(String heard, boolean isFinal) {
        List<String> now = new ArrayList<>();
        for (String w : heard.trim().split("\\s+")) if (!w.isEmpty() && !w.startsWith("[")) now.add(plain(w));
        lastCount = now.size();
        List<String> fresh = now.subList(Math.min(skip, now.size()), now.size());
        boolean moved = false;
        if (!fresh.isEmpty()) {
            List<String> all = new ArrayList<>(history);
            all.addAll(fresh);
            moved = locate(all.subList(Math.max(0, all.size() - TAIL), all.size()));
        }
        if (isFinal) {
            history.addAll(fresh);
            while (history.size() > TAIL) history.remove(0);
            skip = 0;
            spoken += now.size();
            lastCount = 0;
        }
        return moved;
    }

    /** Texto en pausa: esas palabras no cuentan cuando se reanude. */
    public synchronized void ignore(String heard, boolean isFinal) {
        String h = heard.trim();
        int n = 0;
        if (!h.isEmpty()) for (String w : h.split("\\s+")) if (!w.startsWith("[")) n++;
        lastCount = isFinal ? 0 : n;
        skip = lastCount;
    }

    private boolean locate(List<String> h) {
        int m = h.size();
        int from = Math.max(0, cursor - BACK), to = Math.min(words.size(), cursor + 1 + AHEAD);
        int n = to - from;
        if (n <= 0) return false;
        float[][] s = new float[m + 1][n + 1];
        int[][] hits = new int[m + 1][n + 1];
        float best = 0f;
        int bestJ = -1;
        for (int i = 1; i <= m; i++) {
            String w = h.get(i - 1);
            for (int j = 1; j <= n; j++) {
                float like = similarity(w, words.get(from + j - 1));
                float weight = w.length() <= 3 ? 1f : 2f;
                float diag = s[i - 1][j - 1] + (like > 0 ? like * weight : -0.7f);
                float extra = s[i - 1][j] - 0.6f;       // dijo una palabra que no está
                float jump = s[i][j - 1] - (mute.get(from + j - 1) ? 0f : 0.5f);        // se saltó una del guion
                float v = Math.max(0f, Math.max(diag, Math.max(extra, jump)));
                s[i][j] = v;
                if (v == 0f) continue;
                if (v == diag) hits[i][j] = hits[i - 1][j - 1] + (like > 0 ? 1 : 0);
                else if (v == extra) hits[i][j] = hits[i - 1][j];
                else hits[i][j] = hits[i][j - 1];

                // Solo cuenta si termina calzando en una de las dos últimas palabras dichas
                if (i < m - 1 || like <= 0 || v != diag) continue;
                int d = distance(from + j - 1);
                if (!enough(d, hits[i][j], v, w.length())) continue;
                float rank = v - 0.15f * Math.abs(d - 1) - (d < 0 ? 2f : 0f) - (m - i) * 0.5f;
                if (rank > best) { best = rank; bestJ = from + j - 1; }
            }
        }
        if (bestJ < 0) return false;
        int d = distance(bestJ);
        int total = spoken + lastCount;
        // El reconocedor corrige palabras sobre la marcha: eso no es volver atrás
        if (d <= 0 && d >= -4) { maybe = -1; return false; }
        if (d < 0 || d > NEAR) {
            if (d < 0 && total < spokenAtMove + 4) { maybe = -1; return false; }
            boolean same = maybe >= 0 && bestJ >= maybe && bestJ - maybe <= 4;
            if (!same) { maybeFrom = bestJ; maybeSpoken = total; }
            maybe = bestJ;
            if (bestJ < maybeFrom + 2 || total < maybeSpoken + 2) return false;
        }
        maybe = -1;
        cursor = bestJ;
        voicedMs = 0;
        passed = false;
        spokenAtMove = total;
        return true;
    }

    /** Mientras más lejos el salto, más palabras seguidas tienen que calzar. */
    private static boolean enough(int d, int hits, float score, int len) {
        if (d == 0) return true;
        if (d < 0) return hits >= 6 && score >= 9f;   // volver atrás por error molesta más que no volver
        if (d == 1) return hits >= 2 || len >= 4;
        if (d == 2) return hits >= 2 || len >= 5;
        if (d > 2 && d <= 5) return hits >= 2 && score >= 2.5f;
        if (d > 5 && d <= 14) return hits >= 3 && score >= 4f;
        return hits >= 4 && score >= 6f;
    }

    /** Calce de toda la toma con el guion (permite saltos y repeticiones). -1: no está en el guion. */
    private int[] bestFit(List<String> h) {
        int m = h.size(), n = words.size();
        int[] out = new int[m];
        Arrays.fill(out, -1);
        if (m == 0 || n == 0) return out;
        float[] prev = new float[n];                  // mejor puntaje estando en cada palabra
        Arrays.fill(prev, Float.NEGATIVE_INFINITY);
        int[][] from = new int[m][n];                 // -2: palabra suelta; si no, posición anterior (-1: inicio)
        float start = 0f;
        for (int i = 0; i < m; i++) {
            int top = -1;
            float topScore = start;
            for (int j = 0; j < n; j++) if (prev[j] > topScore) { topScore = prev[j]; top = j; }
            float[] now = new float[n];
            String w = h.get(i);
            for (int j = 0; j < n; j++) {
                now[j] = prev[j] - 0.5f;
                from[i][j] = -2;
                float like = similarity(w, words.get(j));
                if (like <= 0) continue;
                float gain = like * (w.length() <= 3 ? 1f : 2f);
                float best = topScore - 5f;           // salto a otra parte del guion
                int at = top;
                float near = 0f;
                for (int g = 1; g <= 8 && j - g >= -1; g++) {
                    float p = j - g >= 0 ? prev[j - g] : start;
                    if (p - near > best) { best = p - near; at = j - g; }
                    if (j - g >= 0 && !mute.get(j - g)) near += 0.4f;
                }
                if (best + gain > now[j]) { now[j] = best + gain; from[i][j] = at; }
            }
            prev = now;
            start -= 0.5f;
        }
        int j = 0;
        for (int k = 1; k < n; k++) if (prev[k] > prev[j]) j = k;
        if (prev[j] <= start) return out;
        for (int i = m - 1; i >= 0 && j >= 0; i--) {
            if (from[i][j] == -2) continue;
            out[i] = j;
            j = from[i][j];
        }
        return out;
    }

    /** Para tomas larguísimas: usa menos memoria, siguiendo palabra por palabra. */
    private int[] liveFit(List<String> h) {
        int[] out = new int[h.size()];
        Arrays.fill(out, -1);
        for (int i = 0; i < h.size(); i++)
            if (hear(h.get(i), true)) out[i] = cursor;
        return out;
    }

    // ---- Subtítulos: texto del guion con el momento en que se dijo cada palabra ----

    /** Una frase corta en pantalla. from/to marcan cada palabra dentro de text; at, cuándo empieza (ms). */
    public static final class Cue {
        public long start, end;
        public String text = "";
        public final List<int[]> spans = new ArrayList<>();
        public final List<Long> at = new ArrayList<>();
    }

    /** heard: palabras reconocidas en orden; s y e: inicio y fin en milisegundos. */
    public static List<Cue> subtitles(String text, Vocabulary vocab, List<String> heard, long[] s, long[] e) {
        ScriptTracker t = new ScriptTracker(text, vocab);
        List<String> h = new ArrayList<>();
        List<Integer> src = new ArrayList<>();
        List<long[]> said = new ArrayList<>();            // {palabra del guion, inicio, fin}
        for (int i = 0; i < heard.size(); i++) {
            if (heard.get(i).startsWith("[")) continue;
            h.add(plain(heard.get(i)));
            src.add(i);
        }
        int[] fit = (long) h.size() * t.words.size() <= 9_000_000L ? t.bestFit(h) : t.liveFit(h);
        for (int i = 0; i < fit.length; i++)
            if (fit[i] >= 0) said.add(new long[]{fit[i], s[src.get(i)], e[src.get(i)]});

        // Rellena las palabras que el motor no conoce o no oyó, si el hueco es corto
        List<long[]> all = new ArrayList<>();
        for (long[] x : said) {
            if (!all.isEmpty()) {
                long[] p = all.get(all.size() - 1);
                int gap = (int) (x[0] - p[0]) - 1;
                if (gap > 0 && gap <= 5 && x[1] - p[2] < 4000) {
                    long a = p[2], b = Math.max(x[1], a);
                    for (int g = 1; g <= gap; g++)
                        all.add(new long[]{p[0] + g, a + (b - a) * (g - 1) / gap, a + (b - a) * g / gap});
                }
            }
            all.add(x);
        }

        List<Cue> out = new ArrayList<>();
        Cue c = null;
        long prevWord = -9, prevEnd = 0;
        int prevChunk = -1;
        for (long[] x : all) {
            int a = t.starts.get((int) x[0]), b = a;
            while (a > 0 && !Character.isWhitespace(text.charAt(a - 1))) a--;
            while (b < text.length() && !Character.isWhitespace(text.charAt(b))) b++;
            boolean next = x[0] == prevWord + 1;
            if (c != null && next && a == prevChunk) {    // otro pedazo de la misma palabra
                c.end = x[2];
            } else {
                String word = text.substring(a, b);
                if (c == null || !next || x[1] - prevEnd > 700 || c.text.length() + 1 + word.length() > 28
                        || c.spans.size() >= 6 || c.text.matches("(?s).*[.?!…:;][\"»)]?$")
                        || (c.text.endsWith(",") && c.text.length() > 12)) {
                    c = new Cue();
                    c.start = x[1];
                    out.add(c);
                }
                if (!c.text.isEmpty()) c.text += " ";
                c.spans.add(new int[]{c.text.length(), c.text.length() + word.length()});
                c.at.add(x[1]);
                c.text += word;
                c.end = x[2];
            }
            prevChunk = a;
            prevWord = x[0];
            prevEnd = x[2];
        }
        for (int i = 0; i < out.size(); i++) {
            long limit = i + 1 < out.size() ? out.get(i + 1).start : Long.MAX_VALUE;
            Cue q = out.get(i);
            q.end = Math.max(q.start + 1, Math.min(q.end + 350, limit));
        }
        return out;
    }

    static float similarity(String a, String b) {
        if (a.equals(b)) return 1f;
        int max = Math.max(a.length(), b.length());
        if (Math.min(a.length(), b.length()) < 4) return 0f;
        int e = edits(a, b);
        if (e == 1 || (e == 2 && max >= 8)) return 0.7f;
        return 0f;
    }

    private static int edits(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 2) return 9;
        int[] p = new int[b.length() + 1];
        for (int j = 0; j < p.length; j++) p[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int prev = p[0];
            p[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int t = p[j];
                p[j] = Math.min(Math.min(p[j], p[j - 1]) + 1, prev + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                prev = t;
            }
        }
        return p[b.length()];
    }

    static String plain(String w) {
        return Normalizer.normalize(w.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }

    // ---- Números escritos con cifras: "6.990" se dice "seis mil novecientos noventa" ----

    private static final String[] UNITS = ("cero uno dos tres cuatro cinco seis siete ocho nueve diez once doce trece "
            + "catorce quince dieciséis diecisiete dieciocho diecinueve veinte veintiuno veintidós veintitrés "
            + "veinticuatro veinticinco veintiséis veintisiete veintiocho veintinueve").split(" ");
    private static final String[] TENS = "x x x treinta cuarenta cincuenta sesenta setenta ochenta noventa".split(" ");
    private static final String[] HUNDREDS = ("x ciento doscientos trescientos cuatrocientos quinientos seiscientos "
            + "setecientos ochocientos novecientos").split(" ");

    static String[] numberWords(String digits) {
        if (digits.length() > 6) return new String[]{digits};
        return number(Integer.parseInt(digits)).split(" ");
    }

    private static String number(int v) {
        if (v < 30) return UNITS[v];
        if (v < 100) return TENS[v / 10] + (v % 10 == 0 ? "" : " y " + UNITS[v % 10]);
        if (v == 100) return "cien";
        if (v < 1000) return HUNDREDS[v / 100] + (v % 100 == 0 ? "" : " " + number(v % 100));
        String k = v / 1000 == 1 ? "mil" : number(v / 1000).replaceAll("uno$", "un") + " mil";
        return k + (v % 1000 == 0 ? "" : " " + number(v % 1000));
    }

    // ---- ¿El guion está en español? El reconocedor por ahora solo sabe español ----

    private static Set<String> set(String s) { return new HashSet<>(Arrays.asList(s.split(" "))); }

    private static final Set<String> ES = set("el los las y en una con por para es lo del al pero muy hay como más está esto eso cuando porque también si ya tu su mi yo hola");
    private static final List<Set<String>> OTHERS = Arrays.asList(
            set("the and of to in is you that it for with this are on your my we have not"),
            set("o os as e em um uma com por para é do da não mais mas você isso está muito seu ao no na"),
            set("le les et en un une avec pour est du des dans pas vous je nous ce qui sur il"),
            set("il lo gli e in un una con per è del della non più ma che di sono questo si"),
            set("der die das und in ein eine mit für ist nicht ich sie wir zu den auf es von"));

    public static boolean isSpanish(String text) {
        int es = 0;
        int[] o = new int[OTHERS.size()];
        for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}]+")) {
            if (ES.contains(w)) es++;
            for (int i = 0; i < o.length; i++) if (OTHERS.get(i).contains(w)) o[i]++;
        }
        for (int v : o) if (v > es) return false;
        return true;
    }
}
