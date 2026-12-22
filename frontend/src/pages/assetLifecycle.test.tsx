import { afterEach, expect, it, vi } from "vitest";
import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { AssetDetail } from "./AssetDetail";
import { AssetHistory } from "./AssetHistory";
import { LabelPage } from "./Tracking";
import { api } from "../services/api";

vi.mock("../hooks/session", () => ({
  useSession: () => ({ org: { id: "org", role: "ORG_ADMIN" } }),
  useCanWrite: () => true,
}));
vi.mock("../services/api", () => ({
  api: vi.fn(),
  allPages: vi.fn(),
  orgPath: (org: string, path: string) => `/organizations/${org}${path}`,
}));
afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});
function show(element: React.ReactNode, url: string, path: string) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[url]}>
        <Routes>
          <Route path={path} element={element} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}
const digital = {
  id: "digital",
  name: "Licencia de diseño",
  asset_code: "DIG-1",
  category_name: "Software",
  asset_kind: "DIGITAL",
  status: "AVAILABLE",
  lifecycle: { state: "NOT_CALCULABLE" },
  digital: { product: "Diseño", auto_renew: true },
  events: [],
};

it("ofrece dejar de pagar con motivo y oculta baja, mantenimiento y QR de licencias", async () => {
  vi.mocked(api).mockImplementation(async (path, method) =>
    method === "PATCH" ? {} : path.endsWith("/assignments") ? [] : digital,
  );
  show(<AssetDetail />, "/assets/digital", "/assets/:id");
  await screen.findByRole("heading", { name: "Licencia de diseño" });
  expect(
    screen.queryByRole("button", { name: "Enviar a mantenimiento" }),
  ).not.toBeInTheDocument();
  expect(
    screen.queryByRole("button", { name: "Dar de baja" }),
  ).not.toBeInTheDocument();
  expect(
    screen.queryByRole("link", { name: "Etiqueta QR" }),
  ).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "Dejar de pagar" }));
  expect(screen.getByRole("button", { name: "Confirmar" })).toBeDisabled();
  fireEvent.change(screen.getByLabelText("Motivo del cese de pago *"), {
    target: { value: "Servicio duplicado" },
  });
  fireEvent.click(screen.getByRole("button", { name: "Confirmar" }));
  await waitFor(() =>
    expect(api).toHaveBeenCalledWith(
      "/organizations/org/assets/digital/status",
      "PATCH",
      { status: "PAYMENT_STOPPED", reason: "Servicio duplicado" },
    ),
  );
});

it("mantiene QR y mantenimiento del hardware y pide motivo para la baja", async () => {
  const hardware = {
    ...digital,
    asset_kind: "HARDWARE",
    hardware: { specifications: {} },
    digital: undefined,
  };
  vi.mocked(api).mockImplementation(async (path) =>
    path.endsWith("/assignments") ? [] : hardware,
  );
  show(<AssetDetail />, "/assets/hardware", "/assets/:id");
  await screen.findByRole("link", { name: "Etiqueta QR" });
  expect(
    screen.getByRole("button", { name: "Enviar a mantenimiento" }),
  ).toBeInTheDocument();
  expect(
    screen.queryByRole("button", { name: "Dejar de pagar" }),
  ).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "Dar de baja" }));
  expect(screen.getByLabelText("Motivo de la baja *")).toBeRequired();
});

it("rechaza enlaces directos a etiquetas digitales", async () => {
  vi.mocked(api).mockResolvedValue(digital);
  show(<LabelPage />, "/labels?ids=digital", "/labels");
  expect(await screen.findByRole("alert")).toHaveTextContent(
    "únicamente para hardware",
  );
  expect(
    screen.queryByRole("button", { name: "Imprimir etiquetas" }),
  ).not.toBeInTheDocument();
});

it("separa el histórico por categoría y conserva los datos originales de cada baja", async () => {
  vi.mocked(api).mockImplementation(async (path) => {
    if (path.includes("/archive/categories"))
      return [
        { category_id: "laptops", category_name: "Laptops", total: 1 },
        { category_id: "monitors", category_name: "Monitores", total: 1 },
      ];
    return {
      content: path.includes("categoryId=monitors")
        ? []
        : [
            {
              id: "archive",
              asset_id: "old",
              asset_name: "Equipo antiguo",
              asset_code: "OLD-1",
              category_name: "Portátiles originales",
              acquisition_date: "2020-01-02",
              occurred_at: "2026-12-22T12:00:00Z",
              reason: "Daño irreparable",
              status: "RETIRED",
            },
          ],
      totalElements: path.includes("categoryId=monitors") ? 0 : 1,
    };
  });
  show(<AssetHistory />, "/asset-history", "/asset-history");
  expect(await screen.findByText("Daño irreparable")).toBeInTheDocument();
  expect(screen.getByText("Portátiles originales")).toBeInTheDocument();
  expect(screen.getByRole("link", { name: "Equipo antiguo" })).toHaveAttribute(
    "href",
    "/assets/old",
  );
  fireEvent.click(screen.getByRole("button", { name: /Monitores/ }));
  await screen.findByText("No hay registros con estos filtros");
  await waitFor(() =>
    expect(api).toHaveBeenCalledWith(
      expect.stringContaining("categoryId=monitors"),
    ),
  );
});
