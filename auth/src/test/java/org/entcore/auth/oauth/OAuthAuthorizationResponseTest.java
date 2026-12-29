package org.entcore.auth.oauth;

import org.junit.Test;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;


/**
 * Adresse de retour OAuth 2 : le « state » du client doit revenir intact, en un seul paramètre.
 * Cas réel : Moodle envoie state=/auth/oauth2/login.php?wantsurl&sesskey=amVo8XXu1P&id=5.
 */
public class OAuthAuthorizationResponseTest {

	private static final String STATE_MOODLE = "/auth/oauth2/login.php?wantsurl&sesskey=amVo8XXu1P&id=5";

	/** Lit les paramètres d'une adresse comme le fait un serveur : découpe sur « & », puis décode. */
	private static Map<String, String> lire(String params) {
		final Map<String, String> r = new HashMap<>();
		for (String p : params.split("&")) {
			final int i = p.indexOf('=');
			r.put(URLDecoder.decode(p.substring(0, i), StandardCharsets.UTF_8),
					URLDecoder.decode(p.substring(i + 1), StandardCharsets.UTF_8));
		}
		return r;
	}

	@Test
	public void leStateAvecEsperluetteRevientEnUnSeulParametre() {
		final String params = OAuthAuthorizationResponse.codeParams("abc123", STATE_MOODLE, null);
		final Map<String, String> lus = lire(params);
		assertEquals("abc123", lus.get("code"));
		assertEquals(STATE_MOODLE, lus.get("state"));
		assertEquals("seuls code et state sont présents", 2, lus.size());
		assertFalse("aucun « & » ni « ? » du state ne doit rester brut", params.contains("sesskey=amVo"));
	}

	@Test
	public void unStateSimpleResteLisible() {
		assertEquals("code=abc&state=xyz123", OAuthAuthorizationResponse.codeParams("abc", "xyz123", null));
	}

	@Test
	public void sansStateNiNonceSeulLeCodeEstRenvoye() {
		assertEquals("code=abc", OAuthAuthorizationResponse.codeParams("abc", null, null));
		assertEquals("code=abc", OAuthAuthorizationResponse.codeParams("abc", "  ", ""));
	}

	@Test
	public void leNonceEstEncodeAussi() {
		final Map<String, String> lus = lire(OAuthAuthorizationResponse.codeParams("abc", "s", "n&1=2"));
		assertEquals("n&1=2", lus.get("nonce"));
		assertEquals(3, lus.size());
	}

	@Test
	public void leStateDUneErreurEstEncodeLuiAussi() {
		final String params = OAuthAuthorizationResponse.errorParams("access_denied", STATE_MOODLE);
		final Map<String, String> lus = lire(params);
		assertEquals("access_denied", lus.get("error"));
		assertEquals(STATE_MOODLE, lus.get("state"));
		assertTrue(lus.size() == 2);
	}

	// --- loginPath : adresse de retour vers /auth/oauth2/auth après connexion ---

	@Test
	public void sansStateLAdresseDeConnexionEstConstruiteSansErreur() {
		// Régression du 29/12/2026 : /auth/oauth2/auth?client_id=GlpiSSO&response_type=code&redirect_uri=…&scope=openid
		// (sans state) levait une NullPointerException, la requête restait sans réponse.
		final String path = OAuthAuthorizationResponse.loginPath("code", "GlpiSSO",
				"https://glpi.ent-scolaire.fr/plugins/singlesignon/front/callback.php", "openid", null, null);
		assertEquals("/auth/oauth2/auth?scope=openid&response_type=code"
				+ "&redirect_uri=https%3A%2F%2Fglpi.ent-scolaire.fr%2Fplugins%2Fsinglesignon%2Ffront%2Fcallback.php"
				+ "&client_id=GlpiSSO", path);
		assertFalse("aucun paramètre state ne doit apparaître", path.contains("state="));
	}

	@Test
	public void unStateVideEstOmisCommeUnStateAbsent() {
		assertFalse(OAuthAuthorizationResponse.loginPath("code", "c", "https://x.fr/cb", "openid", "  ", null)
				.contains("state="));
	}

	@Test
	public void leStateEtLeNonceSontEncodesEtGardentLOrdreHabituel() {
		final String path = OAuthAuthorizationResponse.loginPath("code", "moodle", "https://m.fr/cb", "openid userinfo",
				STATE_MOODLE, "n&1=2");
		assertEquals("/auth/oauth2/auth?state=%2Fauth%2Foauth2%2Flogin.php%3Fwantsurl%26sesskey%3DamVo8XXu1P%26id%3D5"
				+ "&scope=openid+userinfo&response_type=code&redirect_uri=https%3A%2F%2Fm.fr%2Fcb&client_id=moodle"
				+ "&nonce=n%261%3D2", path);
	}
}
