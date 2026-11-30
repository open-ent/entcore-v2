package org.entcore.session;

import io.vertx.core.json.JsonObject;
import org.junit.Assert;
import org.junit.Test;

/** Préférences en cache de session : même forme quel que soit le moteur de graphe. */
public class AuthManagerPreferencesTest {

	private JsonObject unwrapped(JsonObject cache) {
		AuthManager.unwrapPreferences(cache);
		return cache;
	}

	@Test
	public void arcadedbNoeudDeballe() {
		final JsonObject data = new JsonObject().put("language", "{\"default-domain\":\"fr\"}").put("theme", "one");
		final JsonObject cache = unwrapped(new JsonObject().put("preferences", new JsonObject()
				.put("metadata", new JsonObject().put("id", "#1:2")).put("data", data)));
		Assert.assertEquals(data, cache.getJsonObject("preferences"));
	}

	@Test
	public void neo4jInchange() {
		final JsonObject cache = new JsonObject().put("preferences", new JsonObject().put("language", "fr"));
		Assert.assertEquals(cache.copy(), unwrapped(cache));
	}

	@Test
	public void sansPreferencesOuPreferenceNommeeData() {
		Assert.assertEquals(new JsonObject(), unwrapped(new JsonObject()));
		Assert.assertEquals(new JsonObject().putNull("preferences"), unwrapped(new JsonObject().putNull("preferences")));
		final JsonObject named = new JsonObject().put("preferences", new JsonObject().put("data", "texte"));
		Assert.assertEquals(named.copy(), unwrapped(named));
	}
}
