import { renderHook, waitFor, act } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { ReactNode } from "react";

const listContent = vi.fn();
vi.mock("./workspace.service", () => ({
  workspaceService: { listContent: (...a: unknown[]) => listContent(...a) },
  fetchText: vi.fn(), getElement: vi.fn(), publishedIds: vi.fn(), searchElements: vi.fn(),
}));
vi.mock("@open-ent/client", () => ({ odeServices: { http: () => ({}) } }));

import { SERVER_PAGE_SIZE, useContent } from "./queries";

const el = (i: number) => ({ _id: `e${i}`, name: `n${i}` });
const wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{children}</QueryClientProvider>
);

describe("liste chargée page par page", () => {
  beforeEach(() => {
    listContent.mockReset();
  });

  it("Documents partagés : une page pleine propose la suite, la page suivante s'ajoute à la liste", async () => {
    listContent.mockImplementation(async (_t, _p, page) =>
      page.skip === 0 ? Array.from({ length: SERVER_PAGE_SIZE }, (_, i) => el(i)) : [el(900), el(901)]);
    const { result } = renderHook(() => useContent("shared"), { wrapper });
    await waitFor(() => expect(result.current.data).toHaveLength(SERVER_PAGE_SIZE));
    expect(result.current.hasMore).toBe(true);
    expect(listContent).toHaveBeenCalledWith("shared", undefined, { limit: SERVER_PAGE_SIZE, skip: 0 });
    await act(async () => { await result.current.loadMore(); });
    await waitFor(() => expect(result.current.data).toHaveLength(SERVER_PAGE_SIZE + 2));
    expect(listContent).toHaveBeenLastCalledWith("shared", undefined, { limit: SERVER_PAGE_SIZE, skip: SERVER_PAGE_SIZE });
    expect(result.current.hasMore).toBe(false);
  });

  it("une page incomplète n'a pas de suite", async () => {
    listContent.mockResolvedValue([el(1), el(2)]);
    const { result } = renderHook(() => useContent("trash"), { wrapper });
    await waitFor(() => expect(result.current.data).toHaveLength(2));
    expect(result.current.hasMore).toBe(false);
  });

  it("les autres arbres sont chargés d'un bloc, sans pagination", async () => {
    listContent.mockResolvedValue(Array.from({ length: SERVER_PAGE_SIZE + 50 }, (_, i) => el(i)));
    const { result } = renderHook(() => useContent("owner"), { wrapper });
    await waitFor(() => expect(result.current.data).toHaveLength(SERVER_PAGE_SIZE + 50));
    expect(result.current.hasMore).toBe(false);
    expect(listContent).toHaveBeenCalledWith("owner", undefined, undefined);
  });
});
