package nl.magistermod;

import static org.junit.Assert.*;
import android.content.Context;
import java.io.File;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

/** Which account Rector uses, with a made-up accounts file like the app's. */
@RunWith(RobolectricTestRunner.class)
public class AccountsTest {
    private static final String A = "11111111-aaaa-bbbb-cccc-000000000001", B = "22222222-aaaa-bbbb-cccc-000000000002", CHILD = "33333333-aaaa-bbbb-cccc-000000000003";
    private final Context c = RuntimeEnvironment.getApplication();

    private static JSONObject account(String id, int person, JSONObject child) throws Exception {
        return new JSONObject().put("Id", id).put("SchoolHost", "https://school.invalid/").put("PersonId", person).put("Kind", child == null ? JSONObject.NULL : child)
            .put("NFYEA", Accounts.encrypt("token" + person, id)).put("NFYER", Accounts.encrypt("refresh" + person, id))
            .put("IAMAccessTokenExpiryDate", "2099-01-01T00:00:00Z").put("ExternePersoonId", "ext" + person);
    }

    private void choose(String id) { c.getSharedPreferences(c.getPackageName() + "_preferences", 0).edit().putString("UserAccountId", id).commit(); }

    @Before public void setUp() throws Exception {
        Store.writeFile(new File(c.getFilesDir(), "M6Cachetest.json"), new JSONObject().put("UserAccounts", new JSONArray()
            .put(account(A, 1, null)).put(account(B, 2, null)).put(account(CHILD, 9, new JSONObject().put("PersoonId", 77).put("ExterneId", "extchild")))).toString());
    }

    @Test public void theChosenOne() {
        choose(B);
        Accounts.Session s = Accounts.current(c);
        assertEquals(2, s.personId);
        assertEquals("token2", s.token);
        assertEquals("school.invalid", s.host);
    }

    @Test public void aParentSeesTheChild() {
        choose(CHILD);
        Accounts.Session s = Accounts.current(c);
        assertEquals(77, s.personId);
        assertEquals("extchild", s.externeId);
        assertEquals("token9", s.token);
    }

    @Test public void neverAnotherOneInstead() {
        choose("44444444-0000-0000-0000-000000000009");
        assertNull(Accounts.current(c));
        choose("00000000-0000-0000-0000-000000000000");
        assertNull(Accounts.current(c));
    }

    @Test public void switchingClearsTheOther() throws Exception {
        choose(A);
        Accounts.follow(c);
        Store.write(c, Grades.FILE, new JSONObject().put("t", 1));
        Store.write(c, Store.SETTINGS, new JSONObject().put("black", true));
        assertFalse(Accounts.follow(c));
        assertTrue(Store.exists(c, Grades.FILE));
        choose(B);
        assertTrue(Accounts.follow(c));
        assertFalse(Store.exists(c, Grades.FILE));
        assertTrue(Store.exists(c, Store.SETTINGS));
    }

    @Test public void honestErrors() {
        assertEquals("Geen verbinding", Accounts.problem(new java.net.UnknownHostException("x")));
        assertEquals("Magister heeft een storing", Accounts.problem(new Accounts.HttpError(503, null)));
        assertEquals("Je inlog is verlopen", Accounts.problem(new Accounts.NoSession(Accounts.NoSession.LOGIN)));
    }
}
