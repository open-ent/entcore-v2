package org.entcore.directory.security;

import fr.wseduc.webutils.http.Binding;
import io.vertx.core.Handler;
import io.vertx.core.http.HttpServerRequest;
import org.entcore.common.user.DemoAccounts;
import org.entcore.common.user.UserInfos;

/**
 * {@link TeacherOfClass}, refusé aux comptes de démonstration (cf. {@link DemoAccounts}). Garde
 * l'import d'utilisateurs dans une classe, ouvert aussi aux administrateurs locaux.
 */
public class TeacherOfClassNotDemo extends TeacherOfClass {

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
