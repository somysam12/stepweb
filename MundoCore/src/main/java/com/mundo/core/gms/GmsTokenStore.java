package com.mundo.core.gms;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Account + token storage for virtual Google accounts.
 *
 * IMPORTANT: this class is only used inside {@link GmsAuthService}, i.e. in the
 * single host process that owns MundoCore's system services. Guest processes and
 * GoogleLoginActivity never touch it directly; they go through {@link GmsAuthClient}.
 * That keeps one coherent copy of the data (SharedPreferences is not multi-process
 * safe, and guest processes would otherwise get their own redirected data dir).
 *
 * Everything is namespaced by virtual userId, so each virtual user has its own
 * Google accounts. Secrets (master token, auth tokens, SID/LSID, any userData) are
 * encrypted with an AndroidKeyStore AES-GCM key (see {@link GmsCrypto}).
 *
 * A secret is decrypted once and then kept in this process's memory. Each cached value
 * is tied to the encrypted text it came from, so it is ignored as soon as the stored
 * value changes, and it is dropped when the value or its account is removed. Writing a
 * value that is already stored does not touch the disk.
 *
 * Layout (prefs file "gms_accounts_v2"):
 *   u<uid>.accounts               -> Set<String> of emails
 *   u<uid>.default                -> email last used
 *   u<uid>.a.<email>.master       -> encrypted master (ac2dm) token
 *   u<uid>.a.<email>.ud.<key>     -> encrypted user data (AuthManager tokens, expiry, perms, profile)
 */
final class GmsTokenStore {

    private static final String PREFS = "gms_accounts_v2";

    /** A decrypted value together with the encrypted text it was read from. */
    private static final class Secret {
        final String stored;
        final String plain;

        Secret(String stored, String plain) {
            this.stored = stored;
            this.plain = plain;
        }
    }

    private final SharedPreferences prefs;
    private final Map<String, Secret> secrets = new HashMap<>();
    /** The last write did not reach the disk: do not skip any write until one does. */
    private boolean writeFailed;

    GmsTokenStore(Context ctx) {
        prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String u(int userId) {
        return "u" + userId + ".";
    }

    private static String a(int userId, String email) {
        return u(userId) + "a." + email + ".";
    }

    // ---- encrypted values (callers hold the lock) ---------------------------

    private String readSecret(String k) {
        String stored = prefs.getString(k, null);
        if (stored == null) {
            secrets.remove(k);
            return null;
        }
        Secret s = secrets.get(k);
        if (s != null && s.stored.equals(stored)) return s.plain;
        String plain = GmsCrypto.decrypt(stored);
        if (plain != null) secrets.put(k, new Secret(stored, plain));
        else secrets.remove(k); // may be a passing keystore error: try again next time
        return plain;
    }

    private boolean holdsSecret(String k, String plain) {
        return GmsCrypto.isCurrentFormat(prefs.getString(k, null)) && plain.equals(readSecret(k));
    }

    private void putSecret(SharedPreferences.Editor ed, String k, String plain) {
        String stored = GmsCrypto.encrypt(plain);
        ed.putString(k, stored);
        secrets.put(k, new Secret(stored, plain));
    }

    private void save(SharedPreferences.Editor ed) {
        writeFailed = !ed.commit();
    }

    // ---- accounts -----------------------------------------------------------

    synchronized void addAccount(int userId, String email, String masterToken) {
        Set<String> accounts = new HashSet<>(prefs.getStringSet(u(userId) + "accounts", Collections.<String>emptySet()));
        String master = a(userId, email) + "master";
        boolean added = accounts.add(email);
        if (!added && !writeFailed && holdsSecret(master, masterToken)
                && email.equals(prefs.getString(u(userId) + "default", null))) {
            return;
        }
        SharedPreferences.Editor ed = prefs.edit()
                .putStringSet(u(userId) + "accounts", accounts)
                .putString(u(userId) + "default", email);
        putSecret(ed, master, masterToken);
        save(ed);
    }

    synchronized void removeAccount(int userId, String email) {
        Set<String> accounts = new HashSet<>(prefs.getStringSet(u(userId) + "accounts", Collections.<String>emptySet()));
        accounts.remove(email);
        SharedPreferences.Editor ed = prefs.edit().putStringSet(u(userId) + "accounts", accounts);
        String prefix = a(userId, email);
        for (String k : prefs.getAll().keySet()) {
            if (k.startsWith(prefix)) ed.remove(k);
        }
        for (Iterator<String> it = secrets.keySet().iterator(); it.hasNext(); ) {
            if (it.next().startsWith(prefix)) it.remove();
        }
        if (email.equals(prefs.getString(u(userId) + "default", null))) {
            ed.remove(u(userId) + "default");
        }
        save(ed);
    }

    synchronized List<String> getAccounts(int userId) {
        List<String> list = new ArrayList<>(prefs.getStringSet(u(userId) + "accounts", Collections.<String>emptySet()));
        Collections.sort(list);
        return list;
    }

    synchronized boolean hasAccount(int userId, String email) {
        return email != null && prefs.contains(a(userId, email) + "master");
    }

    synchronized String getMasterToken(int userId, String email) {
        return readSecret(a(userId, email) + "master");
    }

    synchronized String getDefaultAccount(int userId) {
        String def = prefs.getString(u(userId) + "default", null);
        if (def != null && hasAccount(userId, def)) return def;
        List<String> all = getAccounts(userId);
        return all.isEmpty() ? null : all.get(0);
    }

    synchronized void setDefaultAccount(int userId, String email) {
        String k = u(userId) + "default";
        if (!writeFailed && email != null && email.equals(prefs.getString(k, null))) return;
        save(prefs.edit().putString(k, email));
    }

    // ---- account selected by each guest package (microG SignInConfigurationService) ----

    synchronized String getPackageAccount(int userId, String packageName) {
        String email = prefs.getString(u(userId) + "pkg." + packageName, null);
        return hasAccount(userId, email) ? email : null;
    }

    synchronized void setPackageAccount(int userId, String packageName, String email) {
        String k = u(userId) + "pkg." + packageName;
        String old = prefs.getString(k, null);
        if (!writeFailed && (email == null ? old == null : email.equals(old))) return;
        save(email == null ? prefs.edit().remove(k) : prefs.edit().putString(k, email));
    }

    // ---- per-account user data (AuthManager's AccountManager.getUserData) ---

    synchronized String getUserData(int userId, String email, String key) {
        if (email == null || key == null) return null;
        return readSecret(a(userId, email) + "ud." + key);
    }

    synchronized void setUserData(int userId, String email, String key, String value) {
        if (email == null || key == null) return;
        String k = a(userId, email) + "ud." + key;
        if (value == null) {
            secrets.remove(k);
            if (!writeFailed && !prefs.contains(k)) return;
            save(prefs.edit().remove(k));
        } else {
            if (!writeFailed && holdsSecret(k, value)) return;
            SharedPreferences.Editor ed = prefs.edit();
            putSecret(ed, k, value);
            save(ed);
        }
    }

    /** One-time cleanup of the old plaintext store from the previous implementation. */
    static void deleteLegacyPlaintextStore(Context ctx) {
        SharedPreferences old = ctx.getApplicationContext().getSharedPreferences("gms_tokens", Context.MODE_PRIVATE);
        Map<String, ?> all = old.getAll();
        if (!all.isEmpty()) old.edit().clear().commit();
    }
}
