package org.entcore.common.trace;

import io.vertx.core.Handler;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonObject;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.lang.reflect.Method;
import java.util.HashSet;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class TraceFilterTest {
    private TraceFilter filter;
    private HttpServerRequest request;
    private Promise<Object> future;

    @Before
    public void setUp() {
        filter = new TraceFilter(mock(EventBus.class), new HashSet<>());
        request = mock(HttpServerRequest.class);
        future = Promise.promise();
    }

    private void getBody() throws Exception {
        Method m = TraceFilter.class.getDeclaredMethod("getBody", HttpServerRequest.class, Promise.class);
        m.setAccessible(true);
        m.invoke(filter, request, future);
    }

    @Test
    public void requeteDejaTermineeCompleteSansCorpsNiBodyHandler() throws Exception {
        // Régression : accès refusé après une recherche en base, la requête est déjà terminée
        // quand la réponse se termine ; poser un bodyHandler levait « Request has already been read »
        // (18 fois en 15 h en production, route PUT /incidents/punishments/:id/acknowledge).
        when(request.isEnded()).thenReturn(true);
        getBody();
        assertTrue(future.future().isComplete());
        assertNull(future.future().result());
        verify(request, never()).bodyHandler(any());
    }

    @Test
    public void requeteTermineeEntreLeControleEtLaPoseDuGestionnaireCompleteSansCorps() throws Exception {
        when(request.isEnded()).thenReturn(false);
        when(request.bodyHandler(any())).thenThrow(new IllegalStateException("Request has already been read"));
        getBody();
        assertTrue(future.future().isComplete());
        assertNull(future.future().result());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void corpsJsonLuQuandLaRequeteEstEncoreOuverte() throws Exception {
        when(request.isEnded()).thenReturn(false);
        getBody();
        ArgumentCaptor<Handler<Buffer>> captor = ArgumentCaptor.forClass(Handler.class);
        verify(request).bodyHandler(captor.capture());
        captor.getValue().handle(Buffer.buffer("{\"titre\":\"x\"}"));
        assertEquals(new JsonObject().put("titre", "x"), future.future().result());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void corpsVideDonneNull() throws Exception {
        when(request.isEnded()).thenReturn(false);
        getBody();
        ArgumentCaptor<Handler<Buffer>> captor = ArgumentCaptor.forClass(Handler.class);
        verify(request).bodyHandler(captor.capture());
        captor.getValue().handle(Buffer.buffer(""));
        assertTrue(future.future().isComplete());
        assertNull(future.future().result());
    }
}
