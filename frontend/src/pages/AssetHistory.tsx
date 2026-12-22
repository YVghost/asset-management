import { Link, useSearchParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { Archive, Search } from "lucide-react";
import { api, orgPath } from "../services/api";
import { useSession } from "../hooks/session";
import {
  Badge,
  Empty,
  ErrorBox,
  Loading,
  Pagination,
  date,
} from "../components/ui";
import type { Page, Row } from "../types";

export function AssetHistory() {
  const { org } = useSession();
  const [params, setParams] = useSearchParams();
  const kind = params.get("kind") === "DIGITAL" ? "DIGITAL" : "HARDWARE";
  const digital = kind === "DIGITAL";
  const page = Math.max(0, Number(params.get("page")) || 0);
  const categories = useQuery({
    queryKey: [org.id, "archive-categories", kind],
    queryFn: () =>
      api<Row[]>(orgPath(org.id, "/assets/archive/categories?kind=" + kind)),
  });
  const categoryId =
    params.get("categoryId") || categories.data?.[0]?.category_id || "";
  const filters = new URLSearchParams({
    kind,
    categoryId,
    page: String(page),
    search: params.get("search") || "",
  });
  const entries = useQuery({
    queryKey: [org.id, "archive", filters.toString()],
    queryFn: () => api<Page>(orgPath(org.id, "/assets/archive?" + filters)),
    enabled: !!categoryId,
  });
  function update(key: string, value: string) {
    const next = new URLSearchParams(params);
    next.set(key, value);
    if (key !== "page") next.delete("page");
    if (key === "kind") {
      next.delete("categoryId");
      next.delete("search");
    }
    setParams(next);
  }
  return (
    <>
      <div className="page-heading">
        <div>
          <span className="eyebrow">TRAZABILIDAD DE LA EMPRESA</span>
          <h1>Histórico de activos</h1>
          <p>
            Bajas y ceses de pago por categoría, conservando los datos
            registrados en cada operación.
          </p>
        </div>
        <Archive size={28} />
      </div>
      <div className="report-presets" aria-label="Tipo de histórico">
        <button
          className={digital ? "button secondary" : "button"}
          aria-pressed={!digital}
          onClick={() => update("kind", "HARDWARE")}
        >
          Activos dados de baja
        </button>
        <button
          className={digital ? "button" : "button secondary"}
          aria-pressed={digital}
          onClick={() => update("kind", "DIGITAL")}
        >
          Licencias con pago suspendido
        </button>
      </div>
      {categories.isPending ? (
        <Loading />
      ) : categories.error ? (
        <ErrorBox error={categories.error} />
      ) : !categories.data.length ? (
        <section className="panel">
          <Empty>
            {digital
              ? "No hay ceses de pago registrados"
              : "No hay activos dados de baja"}
          </Empty>
        </section>
      ) : (
        <div className="archive-layout">
          <nav
            className="panel archive-categories"
            aria-label="Categorías del histórico"
          >
            <h2>Categorías</h2>
            {categories.data.map((category) => (
              <button
                key={category.category_id}
                aria-pressed={categoryId === category.category_id}
                onClick={() => update("categoryId", category.category_id)}
              >
                <span>{category.category_name}</span>
                <strong>{category.total}</strong>
              </button>
            ))}
          </nav>
          <section className="panel inventory-panel">
            <div className="panel-heading">
              <h2>
                {categories.data.find((c) => c.category_id === categoryId)
                  ?.category_name || "Registros de la categoría"}
              </h2>
            </div>
            <div className="inventory-toolbar">
              <div className="search-input">
                <Search size={17} />
                <input
                  aria-label="Buscar en el histórico"
                  placeholder="Nombre, código o motivo…"
                  value={params.get("search") || ""}
                  onChange={(e) => update("search", e.target.value)}
                />
              </div>
            </div>
            {entries.isPending ? (
              <Loading />
            ) : entries.error ? (
              <ErrorBox error={entries.error} />
            ) : entries.data.content.length ? (
              <>
                <div className="table-wrap">
                  <table>
                    <thead>
                      <tr>
                        <th>ACTIVO</th>
                        <th>CATEGORÍA AL REGISTRAR</th>
                        <th>ADQUISICIÓN</th>
                        <th>{digital ? "CESE DE PAGO" : "FECHA DE BAJA"}</th>
                        <th>MOTIVO</th>
                        <th>ESTADO REGISTRADO</th>
                      </tr>
                    </thead>
                    <tbody>
                      {entries.data.content.map((entry) => (
                        <tr key={entry.id}>
                          <td>
                            <Link
                              className="text-link"
                              to={"/assets/" + entry.asset_id}
                            >
                              {entry.asset_name}
                            </Link>
                            <small>{entry.asset_code}</small>
                          </td>
                          <td>{entry.category_name}</td>
                          <td>
                            {entry.acquisition_date
                              ? date(entry.acquisition_date)
                              : "Fecha no registrada"}
                          </td>
                          <td>
                            {entry.occurred_at
                              ? date(entry.occurred_at)
                              : "Fecha no registrada"}
                          </td>
                          <td className="archive-reason">
                            {entry.reason || "Motivo no registrado"}
                          </td>
                          <td>
                            <Badge status={entry.status} />
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                <Pagination
                  page={page}
                  total={entries.data.totalElements}
                  setPage={(value) => update("page", String(value))}
                />
              </>
            ) : (
              <Empty>No hay registros con estos filtros</Empty>
            )}
          </section>
        </div>
      )}
    </>
  );
}
