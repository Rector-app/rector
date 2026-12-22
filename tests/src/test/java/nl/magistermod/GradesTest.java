package nl.magistermod;

import static org.junit.Assert.*;
import android.content.Context;
import java.util.List;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

/** Reading grades, weights and "wat moet ik halen?". */
@RunWith(RobolectricTestRunner.class)
public class GradesTest {
    private final Context c = RuntimeEnvironment.getApplication();

    @Test public void needed() {
        assertEquals(7.0, GradeCard.need(6.5, 6.0, 1, 1), 1e-9);
        assertEquals(5.5, GradeCard.need(5.5, 0, 0, 2), 1e-9);              // no grades yet
        assertEquals(6.3, GradeCard.need(5.5, 5.1, 2, 1), 1e-9);
        assertEquals(5.8, GradeCard.need(5.5, 5.4, 5, 2), 1e-9);             // 5,75: rounded up, never down
        assertTrue(GradeCard.need(9, 5, 4, 1) > 10);                        // not possible
    }

    @Test public void values() {
        assertEquals(7.5, GradeColors.value("7,5"), 0);
        assertEquals(10, GradeColors.value(" 10 "), 0);
        for (String s : new String[] { "V", "Inh", "", "11,0", "0,5" }) assertTrue(s, Double.isNaN(GradeColors.value(s)));
        assertEquals((Integer) GradeColors.RED, GradeColors.colorFor("5,4", false));
        assertNull(GradeColors.colorFor("5,5", false));
        assertEquals((Integer) GradeColors.GREEN, GradeColors.colorFor("8,0", false));
    }

    @Test public void onlyRealGradesCount() throws Exception {
        JSONArray a = new JSONArray()
            .put(new JSONObject().put("Kolomnaam", "T1").put("Cijfer", "6,0").put("Weegfactor", 2).put("SoortKolom", 1))
            .put(new JSONObject().put("Kolomnaam", "T2").put("Cijfer", "V").put("Weegfactor", 1).put("SoortKolom", 1))
            .put(new JSONObject().put("Kolomnaam", "T3").put("Cijfer", "7,0").put("Weegfactor", 1).put("SoortKolom", 1).put("TeltMee", false));
        List<Grades.R> r = Grades.related(new JSONObject().put("9", a), c, 9, false);
        assertEquals(3, r.size());
        assertTrue(r.get(0).counts);
        assertFalse(r.get(1).counts);
        assertFalse(r.get(2).counts);
    }

    @Test public void newGradeMakesOldDataStale() throws Exception {
        long now = System.currentTimeMillis();
        assertTrue(Grades.recent(c, now - 60_000));
        assertFalse(Grades.recent(c, now - 11 * 60_000));
        Store.write(c, Grades.NEW, new JSONObject().put("t", now));
        assertFalse(Grades.recent(c, now - 60_000));
    }
}
