package org.entcore.workspace.controllers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import org.entcore.common.folders.ElementQuery;
import org.junit.Test;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

public class UserDocumentsAdminControllerTest {

	@Test
	public void laRequeteNePorteQueSurLeCompteVise() {
		final ElementQuery query = UserDocumentsAdminController.ownedBy("u1");
		assertEquals(Collections.singleton("u1"), query.getOwnerIds());
	}

	/**
	 * Sans propriétaire, le filtre disparaît de la requête Mongo : la purge viderait l'espace
	 * documentaire de toute la plate-forme.
	 */
	@Test
	public void unIdentifiantVideEstRefuse() {
		for (String userId : new String[] { null, "", "   " }) {
			try {
				UserDocumentsAdminController.ownedBy(userId);
				fail("identifiant accepté : [" + userId + "]");
			} catch (IllegalArgumentException expected) {
				assertEquals("user.id.required", expected.getMessage());
			}
		}
	}

	/** Une sélection vide ou mal formée ne doit jamais retomber sur « tous les documents ». */
	@Test
	public void laSelectionNeGardeQueDesIdentifiantsNonVides() {
		assertEquals(Collections.emptySet(), UserDocumentsAdminController.selectedIds(null));
		assertEquals(Collections.emptySet(), UserDocumentsAdminController.selectedIds(new JsonObject()));
		final JsonObject body = new JsonObject().put("ids", new JsonArray().add("a").add("").add("  ").add(3).add("b").add("a"));
		assertEquals(new HashSet<>(Arrays.asList("a", "b")), UserDocumentsAdminController.selectedIds(body));
	}
}
