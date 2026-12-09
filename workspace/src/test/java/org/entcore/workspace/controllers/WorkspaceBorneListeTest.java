package org.entcore.workspace.controllers;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Borne des listes volumineuses : « Documents partagés » et la corbeille ne chargent plus tout d'un coup. */
public class WorkspaceBorneListeTest {

    @Test
    public void lesFiltresVolumineuxSontBornes() {
        assertTrue(WorkspaceController.doitBornerListe("all", null, false));
        assertTrue(WorkspaceController.doitBornerListe("shared", null, false));
        assertTrue(WorkspaceController.doitBornerListe("trash", "", false));
    }

    @Test
    public void lesAutresFiltresNeSontPasBornes() {
        assertFalse(WorkspaceController.doitBornerListe("owner", null, false));
        assertFalse(WorkspaceController.doitBornerListe("protected", null, false));
        assertFalse(WorkspaceController.doitBornerListe("public", null, false));
    }

    @Test
    public void estFiltreVolumineux() {
        assertTrue(WorkspaceController.estFiltreVolumineux("shared"));
        assertTrue(WorkspaceController.estFiltreVolumineux("trash"));
        assertFalse(WorkspaceController.estFiltreVolumineux("owner"));
    }

    @Test
    public void unIdentifiantOuUnePaginationFournisDesactiveLaBorne() {
        assertFalse(WorkspaceController.doitBornerListe("shared", "abc", false));
        assertFalse(WorkspaceController.doitBornerListe("shared", null, true));
    }
}
