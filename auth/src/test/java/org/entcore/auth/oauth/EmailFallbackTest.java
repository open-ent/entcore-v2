package org.entcore.auth.oauth;

import io.vertx.core.json.JsonObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class EmailFallbackTest {

	private static final String CLIENT = "moodle-college-nord";
	private final EmailFallback fallback = new EmailFallback(new JsonObject().put(CLIENT, "moodle.exemple.fr"));

	@Test
	public void compteSansEmailRecoitLAdresseDeSubstitution() {
		final JsonObject info = new JsonObject().put("userId", "u-123");
		assertEquals("u-123@moodle.exemple.fr", fallback.apply(info, CLIENT).getString("email"));
	}

	@Test
	public void emailVideOuBlancEstSubstitue() {
		assertEquals("u-123@moodle.exemple.fr",
				fallback.apply(new JsonObject().put("userId", "u-123").put("email", "  "), CLIENT).getString("email"));
		assertEquals("u-123@moodle.exemple.fr",
				fallback.apply(new JsonObject().put("userId", "u-123").put("email", ""), CLIENT).getString("email"));
	}

	@Test
	public void emailExistantEstConserve() {
		final JsonObject info = new JsonObject().put("userId", "u-123").put("email", "eleve@ecole.fr");
		assertEquals("eleve@ecole.fr", fallback.apply(info, CLIENT).getString("email"));
	}

	@Test
	public void unAutreClientNEstPasTouche() {
		final JsonObject info = new JsonObject().put("userId", "u-123");
		assertNull(fallback.apply(info, "nextcloud").getString("email"));
		assertNull(fallback.apply(new JsonObject().put("userId", "u-123"), null).getString("email"));
	}

	@Test
	public void sansConfigurationRienNeChange() {
		final JsonObject info = new JsonObject().put("userId", "u-123");
		assertNull(EmailFallback.NONE.apply(info, CLIENT).getString("email"));
		assertNull(new EmailFallback(new JsonObject()).apply(info, CLIENT).getString("email"));
	}

	@Test
	public void domaineAvecArobaseOuEspacesEstNormalise() {
		final EmailFallback f = new EmailFallback(new JsonObject().put(CLIENT, "  @moodle.exemple.fr "));
		assertEquals("u-1@moodle.exemple.fr", f.apply(new JsonObject().put("userId", "u-1"), CLIENT).getString("email"));
	}

	@Test
	public void entreesInvalidesSontIgnorees() {
		final EmailFallback f = new EmailFallback(new JsonObject().put(CLIENT, "").put("autre", 12).put(" ", "x.fr"));
		assertNull(f.apply(new JsonObject().put("userId", "u-1"), CLIENT).getString("email"));
		assertNull(f.apply(new JsonObject().put("userId", "u-1"), "autre").getString("email"));
	}

	@Test
	public void sansIdentifiantOnNeFabriquePasDAdresse() {
		assertNull(fallback.apply(new JsonObject(), CLIENT).getString("email"));
	}

	@Test
	public void identifiantRepliSurIdSiPasDeUserId() {
		assertEquals("id-9@moodle.exemple.fr", fallback.apply(new JsonObject().put("id", "id-9"), CLIENT).getString("email"));
	}

	@Test
	public void lAbsenceDeReponseEstTolerée() {
		assertSame(null, fallback.apply(null, CLIENT));
	}
}
