package org.entcore.directory.security;

import fr.wseduc.webutils.http.Binding;
import io.vertx.core.Handler;
import io.vertx.core.http.HttpServerRequest;
import org.entcore.common.http.filter.AdminFilter;
import org.entcore.common.user.DemoAccounts;
import org.entcore.common.user.UserInfos;

/**
 * {@link AdminFilter} (super-administrateur ou administrateur local), refusé aux comptes de
 * démonstration (cf. {@link DemoAccounts}). Garde l'assistant d'import d'utilisateurs.
 */
public class AdminNotDemoFilter extends AdminFilter {

	@Override
	public void authorize(final HttpServerRequest request, final Binding binding, final UserInfos user,
			final Handler<Boolean> handler) {
		super.authorize(request, binding, user, isAdmin -> {
			if (!Boolean.TRUE.equals(isAdmin)) {
				handler.handle(false);
				return;
			}
			DemoAccounts.notDemo(request, user, handler);
		});
	}
}
