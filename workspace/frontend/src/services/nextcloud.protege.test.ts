import { beforeEach } from "vitest";

let statut = 200;
vi.mock("@open-ent/client", () => ({ odeServices: { http: () => ({ latestResponse: { status: statut } }) } }));

import { refuseSiProtege, SYNC_FOLDER_PROTECTED } from "./nextcloud.service";

beforeEach(() => { statut = 200; });

describe("dossier synchronisé protégé", () => {
  it("un 403 levé par le client HTTP devient l'erreur « protégé »", async () => {
    statut = 403;
    await expect(refuseSiProtege(Promise.reject(new Error("Forbidden")))).rejects.toThrow(SYNC_FOLDER_PROTECTED);
  });

  it("un 403 renvoyé sans exception devient aussi l'erreur « protégé »", async () => {
    statut = 403;
    await expect(refuseSiProtege(Promise.resolve({}))).rejects.toThrow(SYNC_FOLDER_PROTECTED);
  });

  it("une autre erreur reste inchangée", async () => {
    statut = 500;
    await expect(refuseSiProtege(Promise.reject(new Error("boom")))).rejects.toThrow("boom");
  });

  it("un succès renvoie le résultat", async () => {
    await expect(refuseSiProtege(Promise.resolve({ ok: 1 }))).resolves.toEqual({ ok: 1 });
  });
});
