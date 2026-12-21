package org.entcore.registry;

import org.entcore.registry.services.impl.DefaultExternalApplicationService;
import org.junit.Test;

import java.lang.reflect.Method;

import io.vertx.core.json.JsonObject;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Connecteur global : créé sans établissement, valable pour tout l'ENT (exemple : le client OAuth 2 d'un Moodle).
 * Ces tests portent sur les requêtes et leurs paramètres, sans base de données.
 */
public class GlobalExternalAppQueriesTest {

	private static Object call(String name, Class<?>[] types, Object... args) throws Exception {
		Method m = DefaultExternalApplicationService.class.getDeclaredMethod(name, types);
		m.setAccessible(true);
		return m.invoke(null, args);
	}

	@Test
	public void sansEtablissementLeConnecteurEstGlobal() {
		assertTrue(DefaultExternalApplicationService.isGlobal(null));
		assertTrue(DefaultExternalApplicationService.isGlobal(""));
		assertTrue(DefaultExternalApplicationService.isGlobal("   "));
		assertFalse(DefaultExternalApplicationService.isGlobal("1234-abcd"));
	}

	@Test
	public void roleGlobalSansStructureId() throws Exception {
		final String query = (String) call("createActionsAndRolesQuery", new Class<?>[]{boolean.class}, true);
		assertTrue(query.contains("MERGE (r:Role {id: $roleId, name: $roleName})"));
		assertFalse("un MERGE avec une propriété nulle échoue", query.contains("$structureId"));
	}

	@Test
	public void roleDEtablissementPorteLeStructureId() throws Exception {
		final String query = (String) call("createActionsAndRolesQuery", new Class<?>[]{boolean.class}, false);
		assertTrue(query.contains("MERGE (r:Role {id: $roleId, name: $roleName, structureId: $structureId})"));
	}

	@Test
	public void parametresDuConnecteurGlobalSansStructureId() throws Exception {
		final JsonObject p = (JsonObject) call("createActionsAndRolesParams",
				new Class<?>[]{String.class, String.class, String.class}, "app-1", "moodle-dept", null);
		assertNull(p.getValue("structureId"));
		assertFalse(p.containsKey("structureId"));
		assertEquals("app-1", p.getString("id"));
		assertEquals("moodle-dept|address", p.getString("name"));
		assertEquals("moodle-dept- ACCESS ", p.getString("roleName"));
	}

	@Test
	public void parametresDuConnecteurDEtablissementGardentLeStructureId() throws Exception {
		final JsonObject p = (JsonObject) call("createActionsAndRolesParams",
				new Class<?>[]{String.class, String.class, String.class}, "app-1", "moodle-college", "str-1");
		assertEquals("str-1", p.getString("structureId"));
	}

	@Test
	public void suppressionPrevoitUnConnecteurSansRoleNiEtablissement() throws Exception {
		final String query = (String) call("deleteExternalApplicationQuery", new Class<?>[]{});
		// L'action et le rôle sont facultatifs : un connecteur sans rôle doit pouvoir être supprimé.
		assertTrue(query.contains("OPTIONAL MATCH (n)-[r1:PROVIDE]->(a:Action)"));
		// null = null ne s'évalue pas à vrai : le cas global est écrit explicitement.
		assertTrue(query.contains("r.structureId IS NULL AND n.structureId IS NULL"));
	}
}
