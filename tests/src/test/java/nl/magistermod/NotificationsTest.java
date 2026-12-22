package nl.magistermod;

import static org.junit.Assert.*;
import android.app.*;
import android.content.Context;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;

/** Timetable changes, cancelled lessons and grades -> exactly the right notifications. */
@RunWith(RobolectricTestRunner.class)
public class NotificationsTest {
    private final Context c = RuntimeEnvironment.getApplication();
    private final NotificationManager nm = c.getSystemService(NotificationManager.class);

    private static JSONArray lesson(int days, String room, int status) throws Exception {
        Instant s = Instant.now().plus(days, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.HOURS);
        return new JSONArray().put(new JSONObject().put("Id", 5).put("Start", s.toString()).put("Einde", s.plusSeconds(3000).toString())
            .put("Status", status).put("Lokatie", room).put("Omschrijving", "Biologie"));
    }

    private static void call(Class<?> k, String name, Context c, Object arg) throws Exception {
        Method m = k.getDeclaredMethod(name, Context.class, arg.getClass());
        m.setAccessible(true);
        m.invoke(null, c, arg);
    }

    private void rooster(JSONArray l) throws Exception { call(Notify.class, "changes", c, l); }
    private void cancelled(JSONArray l) throws Exception { call(Checker.class, "cancelled", c, l); }
    private void grades(String... values) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = 0; i < values.length; i++) a.put(new JSONObject().put("kolomId", i + 1).put("waarde", values[i]).put("vak", new JSONObject().put("omschrijving", "Engels")));
        call(Checker.class, "grades", c, new JSONObject().put("items", a));
    }
    private int shown() { return nm.getActiveNotifications().length; }

    @Before public void allow() { Shadows.shadowOf(nm).setNotificationsEnabled(true); }

    @Test public void roomChangeOnce() throws Exception {
        rooster(lesson(1, "A1", 1));
        assertEquals(0, shown());                                 // the first check only remembers
        rooster(lesson(1, "B2", 1));
        assertEquals(1, shown());
        assertEquals("Ander lokaal: BI", nm.getActiveNotifications()[0].getNotification().extras.getString("android.title"));
        nm.cancelAll();
        rooster(lesson(1, "B2", 1));
        assertEquals(0, shown());
    }

    @Test public void changeFarAheadIsToldOnceItIsNear() throws Exception {
        rooster(lesson(6, "A1", 1));
        rooster(lesson(6, "B2", 1));
        assertEquals(0, shown());
        assertEquals("A1", Store.read(c, Notify.seenFile("changes")).getJSONObject("5").getString("l"));
        rooster(lesson(2, "B2", 1));
        assertEquals(1, shown());
    }

    @Test public void cancelledOnce() throws Exception {
        cancelled(lesson(1, "A1", 1));
        cancelled(lesson(1, "A1", 5));
        assertEquals(1, shown());
        nm.cancelAll();
        cancelled(lesson(1, "A1", 5));
        assertEquals(0, shown());
    }

    @Test public void onlyNewGrades() throws Exception {
        grades("6,0");
        assertEquals(0, shown());
        grades("6,0", "7,5");
        assertEquals(1, shown());
    }

    @Test public void offAndOnAgainGivesNoPile() throws Exception {
        grades("6,0");
        Store.putSetting(c, "grades", Store.GRADES_OFF);
        Checker.forgetWhatIsOff(c);
        Store.putSetting(c, "grades", Store.GRADES_ON);
        grades("6,0", "7,5", "8,0", "5,0");
        assertEquals(0, shown());
    }

    @Test public void notAllowedMeansNone() throws Exception {
        Shadows.shadowOf(nm).setNotificationsEnabled(false);
        rooster(lesson(1, "A1", 1));
        rooster(lesson(1, "B2", 1));
        assertEquals(0, shown());
    }

    private static long at(int days, int h, int m) {
        return java.time.LocalDate.of(2026, 12, 22).plusDays(days).atTime(h, m).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    @Test public void tomorrowIsOnlyTomorrow() {
        assertEquals("Inleveren vóór 23:59", Notify.opdrachtDeadlineNote("", "Verslag", at(0, 23, 59), at(0, 6, 0))[0]);
        assertEquals("Inleveren vóór 08:00 morgen", Notify.opdrachtDeadlineNote("", "Verslag", at(1, 8, 0), at(0, 21, 0))[0]);
        assertEquals("Inschrijven sluit morgen om 16:00", Notify.activiteitClosingNote("Sportdag", at(1, 16, 0), at(0, 16, 30))[0]);
    }

    @Test public void fewerChecksOnDaysWithoutLessons() {
        java.time.LocalDateTime tue = java.time.LocalDateTime.of(2026, 12, 22, 6, 0);
        int school = 0, free = 0;
        for (java.time.LocalDateTime t = tue; t.toLocalDate().equals(tue.toLocalDate()); t = t.plusMinutes(Checker.nextDelayMinutes(t, true))) school++;
        for (java.time.LocalDateTime t = tue; t.toLocalDate().equals(tue.toLocalDate()); t = t.plusMinutes(Checker.nextDelayMinutes(t, false))) free++;
        assertTrue(school + " / " + free, school > 25 && free <= 9 && free >= 7);
    }

    @Test public void aPartRunsUpToItsLastDay() {
        java.util.TimeZone was = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Amsterdam"));
            assertEquals("2026-12-18", StudiewijzerWeek.day("2026-12-17T23:00:00Z"));
            assertEquals("2026-12-18", StudiewijzerWeek.day("2026-12-18T00:00:00"));
        } finally { java.util.TimeZone.setDefault(was); }
    }
}
