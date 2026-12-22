package nl.magistermod;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Titles of studiewijzers -> subject and period. */
@RunWith(RobolectricTestRunner.class)
public class StudiewijzerTest {
    /** "Subject | period" of the first title, in a list with the others. */
    private static String read(String... titles) {
        for (StudiewijzerNames.Group g : StudiewijzerNames.group(Arrays.asList(titles), Set.of("DOEJ")))
            for (StudiewijzerNames.Entry e : g.entries) if (e.title.equals(titles[0])) return g.name + " | " + StudiewijzerNames.periodLabel(e);
        return null;
    }

    @Test public void kwintaalAndGroupCode() { assertEquals("Wiskunde B | Kwintaal 1", read("ABC 4wisB2 kwintaal 1 2627 DOEJ")); }
    @Test public void shortPeriod() { assertEquals("Biologie | Periode 2", read("Biologie 4V P2 2026-2027")); }
    @Test public void severalPeriods() { assertEquals("NaSk | Periode 1 & 2", read("H4 nask1 periode 1 en 2")); }
    @Test public void classNumberIsNoPeriod() { assertEquals("Engels | null", read("Engels klas 5")); }
    @Test public void sameSubjectTogether() {
        List<StudiewijzerNames.Group> g = StudiewijzerNames.group(Arrays.asList("Biologie 4V P2", "Biologie 4V P1", "Engels P1"), Set.of());
        assertEquals(2, g.size());
        assertEquals("Biologie", g.get(0).name);
        assertArrayEquals(new int[] { 1 }, g.get(0).entries.get(0).periods);
    }
}
