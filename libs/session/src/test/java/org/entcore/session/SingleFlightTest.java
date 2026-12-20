package org.entcore.session;

import io.vertx.core.Future;
import io.vertx.core.Promise;
import org.junit.Assert;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

/** Une restauration de session au plus par identifiant, quel que soit le nombre de requêtes. */
public class SingleFlightTest {

	@Test
	public void appelsConcurrentsPartagentUnSeulTraitement() {
		final SingleFlight<String, String> flight = new SingleFlight<>();
		final AtomicInteger runs = new AtomicInteger();
		final Promise<String> pending = Promise.promise();

		final Future<String> first = flight.run("s1", () -> { runs.incrementAndGet(); return pending.future(); });
		final Future<String> others[] = new Future[50];
		for (int i = 0; i < others.length; i++) {
			others[i] = flight.run("s1", () -> { runs.incrementAndGet(); return Future.succeededFuture("doublon"); });
		}
		Assert.assertEquals(1, runs.get());
		Assert.assertEquals(1, flight.inFlight());

		pending.complete("session");
		Assert.assertEquals("session", first.result());
		for (Future<String> f : others) {
			Assert.assertEquals("session", f.result());
		}
		Assert.assertEquals(0, flight.inFlight());
	}

	@Test
	public void unEchecLibereLaCleEtSePartage() {
		final SingleFlight<String, String> flight = new SingleFlight<>();
		final Promise<String> pending = Promise.promise();
		final Future<String> a = flight.run("s1", pending::future);
		final Future<String> b = flight.run("s1", () -> Future.succeededFuture("jamais"));

		pending.fail("Session not found. 2");
		Assert.assertTrue(a.failed());
		Assert.assertTrue(b.failed());
		Assert.assertEquals("Session not found. 2", b.cause().getMessage());
		Assert.assertEquals(0, flight.inFlight());

		// L'appel suivant repart d'un traitement neuf.
		Assert.assertEquals("neuf", flight.run("s1", () -> Future.succeededFuture("neuf")).result());
	}

	@Test
	public void clesDistinctesIndependantes() {
		final SingleFlight<String, String> flight = new SingleFlight<>();
		final AtomicInteger runs = new AtomicInteger();
		final Promise<String> p1 = Promise.promise();
		final Promise<String> p2 = Promise.promise();
		flight.run("s1", () -> { runs.incrementAndGet(); return p1.future(); });
		flight.run("s2", () -> { runs.incrementAndGet(); return p2.future(); });
		Assert.assertEquals(2, runs.get());
		Assert.assertEquals(2, flight.inFlight());
		p1.complete("a");
		p2.complete("b");
		Assert.assertEquals(0, flight.inFlight());
	}

	@Test
	public void resultatSynchroneEtExceptionNeBloquentPasLaCle() {
		final SingleFlight<String, String> flight = new SingleFlight<>();
		Assert.assertEquals("ok", flight.run("s1", () -> Future.succeededFuture("ok")).result());
		Assert.assertEquals(0, flight.inFlight());

		final Future<String> boom = flight.run("s1", () -> { throw new IllegalStateException("boom"); });
		Assert.assertTrue(boom.failed());
		Assert.assertEquals(0, flight.inFlight());

		final Future<String> nul = flight.run("s1", () -> null);
		Assert.assertTrue(nul.failed());
		Assert.assertEquals(0, flight.inFlight());
	}

	@Test
	public void relanceDepuisLeGestionnaireDemarreUnTraitementNeuf() {
		final SingleFlight<String, String> flight = new SingleFlight<>();
		final AtomicInteger runs = new AtomicInteger();
		final Promise<String> pending = Promise.promise();
		final Future<String>[] relaunched = new Future[1];
		flight.run("s1", () -> { runs.incrementAndGet(); return pending.future(); })
				.onComplete(ar -> relaunched[0] = flight.run("s1", () -> { runs.incrementAndGet(); return Future.succeededFuture("deux"); }));
		pending.complete("un");
		Assert.assertEquals(2, runs.get());
		Assert.assertEquals("deux", relaunched[0].result());
	}
}
