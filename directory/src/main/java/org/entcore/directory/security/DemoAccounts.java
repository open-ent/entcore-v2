package org.entcore.directory.security;

import io.vertx.core.Handler;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.entcore.common.neo4j.Neo4j;
import org.entcore.common.user.DefaultFunctions;
import org.entcore.common.user.UserInfos;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Comptes de démonstration : partagés entre visiteurs, ils ne doivent pas importer d'utilisateurs.
 *
 * <p>Est un compte de démonstration, comme pour le dashboard ({@code server/demo-account.ts}) :</p>
 * <ul>
 *   <li>un compte aux identifiants verrouillés ({@code lockedCredentials}) ;</li>
 *   <li>ou un compte rattaché UNIQUEMENT à des établissements de démonstration, marqués
 *       {@code demo = true} sur le nœud {@code Structure} par l'écran « Comptes de démonstration »
 *       du dashboard (/admin/demo).</li>
 * </ul>
 * <p>Le super-administrateur n'est jamais concerné. En cas d'erreur de lecture, on refuse : un
 * import empêché se rejoue, un import fait par un visiteur doit être défait à la main.</p>
 */
public final class DemoAccounts {

	private static final String QUERY =
			"MATCH (u:User {id: $userId}) " +
			"OPTIONAL MATCH (s:Structure) WHERE s.id IN $structures " +
			"RETURN u.lockedCredentials AS locked, count(s) AS total, " +
			"sum(CASE WHEN s.demo = true THEN 1 ELSE 0 END) AS demo";

	private DemoAccounts() {}

	public static boolean isSuperAdmin(UserInfos user) {
		final Map<String, UserInfos.Function> functions = user.getFunctions();
		return functions != null && functions.containsKey(DefaultFunctions.SUPER_ADMIN);
	}

	/** Répond {@code true} si l'appelant peut importer des utilisateurs (pas un compte de démo). */
	public static void notDemo(final HttpServerRequest request, final UserInfos user, final Handler<Boolean> handler) {
		if (isSuperAdmin(user)) {
			handler.handle(true);
			return;
		}
		final List<String> structures = user.getStructures() != null ? user.getStructures() : new ArrayList<>();
		final JsonObject params = new JsonObject()
				.put("userId", user.getUserId())
				.put("structures", new JsonArray(new ArrayList<>(structures)));
		request.pause();
		Neo4j.getInstance().execute(QUERY, params, r -> {
			request.resume();
			final JsonArray res = r.body().getJsonArray("result");
			if (!"ok".equals(r.body().getString("status")) || res == null || res.size() != 1) {
				handler.handle(false);
				return;
			}
			final JsonObject row = res.getJsonObject(0);
			final boolean locked = Boolean.TRUE.equals(row.getValue("locked"));
			final long total = asLong(row.getValue("total"));
			final long demo = asLong(row.getValue("demo"));
			handler.handle(!(locked || (total > 0 && demo == total)));
		});
	}

	private static long asLong(Object v) {
		return v instanceof Number ? ((Number) v).longValue() : 0L;
	}
}
