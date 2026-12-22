package org.entcore.directory.security;

import fr.wseduc.webutils.http.Binding;
import io.vertx.core.Handler;
import io.vertx.core.http.HttpServerRequest;
import org.entcore.common.user.DemoAccounts;
import org.entcore.common.user.UserInfos;

/**
 * {@link AnyAdminOfUser}, refusé aux comptes de démonstration (cf. {@link DemoAccounts}). Garde la
 * restauration d'un compte en pré-suppression : sans elle, un visiteur fait revenir les comptes
 * qu'on vient de supprimer de l'établissement de démonstration.
 */
public class AnyAdminOfUserNotDemo extends AnyAdminOfUser {

	@Override
	public void authorize(final HttpServerRequest request, final Binding binding, final UserInfos user,
			final Handler<Boolean> handler) {
		super.authorize(request, binding, user, allowed -> {
			if (!Boolean.TRUE.equals(allowed)) {
				handler.handle(false);
				return;
			}
			DemoAccounts.notDemo(request, user, handler);
		});
	}
}
