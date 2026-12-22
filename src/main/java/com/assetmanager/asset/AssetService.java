package com.assetmanager.asset;

import com.assetmanager.audit.AuditService;
import com.assetmanager.identity.AccessService;
import com.assetmanager.shared.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AssetService {
  private final AssetRepository assets;
  private final JdbcTemplate db;
  private final AccessService access;
  private final AuditService audit;
  private final JsonSupport json;
  private final int alertMonths;

  public AssetService(
      AssetRepository assets,
      JdbcTemplate db,
      AccessService access,
      AuditService audit,
      JsonSupport json,
      @Value("${ams.lifecycle.alert-months:6}") int alertMonths) {
    this.assets = assets;
    this.db = db;
    this.access = access;
    this.audit = audit;
    this.json = json;
    this.alertMonths = alertMonths;
  }

  public Asset require(UUID org, UUID id) {
    access.role(org);
    return assets.findByIdAndOrganizationId(id, org).orElseThrow(ApiException::missing);
  }

  public Asset locked(UUID org, UUID id) {
    access.write(org);
    return assets.lock(id, org).orElseThrow(ApiException::missing);
  }

  public void reference(UUID org, String table, UUID id) {
    if (id != null
        && db.queryForObject(
                "select count(*) from "
                    + table
                    + " where organization_id=? and id=? and active=true",
                Long.class,
                org,
                id)
            == 0)
      throw ApiException.invalid(
          "La referencia seleccionada no pertenece a la empresa o está inactiva");
  }

  public void reference(UUID org, String table, UUID id, UUID retained) {
    if (id != null && id.equals(retained)) return;
    reference(org, table, id);
  }

  @Transactional
  public Map<String, Object> save(UUID org, UUID id, AssetInput in, String kind) {
    access.write(org);
    // Serialize parent relationship edits per organization so concurrent changes cannot form a
    // cycle.
    db.queryForObject(
        "select pg_advisory_xact_lock(hashtextextended(?::text,0))", Object.class, org.toString());
    Asset previous = id == null ? null : locked(org, id);
    if (!in.assetKind().equals(kind)) throw ApiException.invalid("Tipo de activo incorrecto");
    reference(
        org, "asset_categories", in.categoryId(), previous == null ? null : previous.categoryId);
    reference(org, "locations", in.locationId(), previous == null ? null : previous.locationId);
    reference(
        org, "departments", in.departmentId(), previous == null ? null : previous.departmentId);
    reference(org, "suppliers", in.supplierId(), previous == null ? null : previous.supplierId);
    String categoryKind =
        db.queryForObject(
            "select asset_kind from asset_categories where id=? and organization_id=?",
            String.class,
            in.categoryId(),
            org);
    if (!kind.equals(categoryKind))
      throw ApiException.invalid("La categoría no corresponde al tipo de activo");
    if (in.acquisitionDate() != null
        && in.inServiceDate() != null
        && in.inServiceDate().isBefore(in.acquisitionDate()))
      throw ApiException.invalid("La entrada en servicio no puede preceder a la compra");
    if (in.parentAssetId() != null) {
      var parent = require(org, in.parentAssetId());
      Set<UUID> visited = new HashSet<>();
      if (id != null) visited.add(id);
      while (parent != null) {
        if (!visited.add(parent.id))
          throw ApiException.invalid("La relación entre activos genera un ciclo");
        parent = parent.parentAssetId == null ? null : require(org, parent.parentAssetId);
      }
    }
    boolean create = id == null;
    Asset a = create ? new Asset() : previous;
    if (!create && !a.assetKind.equals(kind))
      throw ApiException.invalid("No puedes cambiar el tipo del activo");
    Map<String, Object> before = create ? Map.of() : snapshot(a);
    if (create) {
      a.id = UUID.randomUUID();
      a.organizationId = org;
      a.status = "AVAILABLE";
      a.createdAt = Instant.now();
      a.createdBy = access.userId();
    }
    a.assetCode = in.assetCode().trim();
    a.name = in.name().trim();
    a.description = in.description();
    a.assetKind = kind;
    a.categoryId = in.categoryId();
    a.acquisitionDate = in.acquisitionDate();
    a.acquisitionCost = in.acquisitionCost();
    a.residualValue = in.residualValue();
    a.currency = in.currency();
    a.inServiceDate = in.inServiceDate();
    a.usefulLifeMonths = in.usefulLifeMonths();
    a.locationId = in.locationId();
    a.departmentId = in.departmentId();
    a.supplierId = in.supplierId();
    a.parentAssetId = in.parentAssetId();
    a.invoiceReference = in.invoiceReference();
    a.notes = in.notes();
    a.updatedAt = Instant.now();
    assets.saveAndFlush(a);
    if (kind.equals("HARDWARE")) {
      var h = in.hardware();
      if (h == null) throw ApiException.invalid("Faltan los datos de hardware");
      Map<String, String> specs = h.specifications() == null ? Map.of() : h.specifications();
      if (specs.size() > 30
          || specs.entrySet().stream()
              .anyMatch(
                  e ->
                      e.getKey().length() > 80
                          || e.getValue() == null
                          || e.getValue().length() > 500))
        throw ApiException.invalid("Especificaciones técnicas demasiado extensas");
      db.update(
          "insert into"
              + " hardware_asset_details(asset_id,organization_id,brand,model,serial_number,patrimonial_tag,physical_condition,warranty_end_date,specifications)"
              + " values(?,?,?,?,?,?,?,?,?::jsonb) on conflict(asset_id) do update set"
              + " brand=excluded.brand,model=excluded.model,serial_number=excluded.serial_number,patrimonial_tag=excluded.patrimonial_tag,physical_condition=excluded.physical_condition,warranty_end_date=excluded.warranty_end_date,specifications=excluded.specifications",
          a.id,
          org,
          h.brand(),
          h.model(),
          h.serialNumber(),
          h.patrimonialTag(),
          h.physicalCondition(),
          h.warrantyEndDate(),
          json.write(specs));
    } else {
      var d = in.digital();
      if (d == null) throw ApiException.invalid("Faltan los datos del activo digital");
      if ("PAYMENT_STOPPED".equals(a.status) && d.autoRenew())
        throw ApiException.invalid(
            "Una licencia cuyo pago ha cesado no puede renovarse automáticamente");
      reference(org, "employees", d.responsibleEmployeeId());
      if (d.activationDate() != null
          && d.expirationDate() != null
          && d.expirationDate().isBefore(d.activationDate()))
        throw ApiException.invalid("El vencimiento debe ser posterior a la activación");
      db.update(
          "insert into"
              + " digital_asset_details(asset_id,organization_id,product,license_type,contract_reference,activation_date,expiration_date,auto_renew,renewal_cost,seats,responsible_employee_id,management_url)"
              + " values(?,?,?,?,?,?,?,?,?,?,?,?) on conflict(asset_id) do update set"
              + " product=excluded.product,license_type=excluded.license_type,contract_reference=excluded.contract_reference,activation_date=excluded.activation_date,expiration_date=excluded.expiration_date,auto_renew=excluded.auto_renew,renewal_cost=excluded.renewal_cost,seats=excluded.seats,responsible_employee_id=excluded.responsible_employee_id,management_url=excluded.management_url",
          a.id,
          org,
          d.product(),
          d.licenseType(),
          d.contractReference(),
          d.activationDate(),
          d.expirationDate(),
          d.autoRenew(),
          d.renewalCost(),
          d.seats(),
          d.responsibleEmployeeId(),
          d.managementUrl());
    }
    audit.record(
        org, a.id, create ? "CREATED" : "UPDATED", Map.of("before", before, "after", snapshot(a)));
    if (create && in.employeeId() != null) {
      if (!kind.equals("HARDWARE"))
        throw ApiException.invalid("Las licencias utilizan un responsable y puestos contratados");
      reference(org, "employees", in.employeeId());
      db.update(
          "insert into"
              + " asset_assignments(id,organization_id,asset_id,employee_id,assigned_at,assigned_by_user_id)"
              + " values(?,?,?,?,?,?)",
          UUID.randomUUID(),
          org,
          a.id,
          in.employeeId(),
          java.sql.Timestamp.from(Instant.now()),
          access.userId());
      a.status = "ASSIGNED";
      assets.saveAndFlush(a);
      audit.record(org, a.id, "ASSIGNED", Map.of("employeeId", in.employeeId()));
    }
    return detail(org, a.id);
  }

  private Map<String, Object> snapshot(Asset a) {
    var data = new LinkedHashMap<String, Object>();
    data.put("assetCode", a.assetCode);
    data.put("name", a.name);
    data.put("status", a.status);
    data.put("inServiceDate", a.inServiceDate);
    data.put("usefulLifeMonths", a.usefulLifeMonths);
    data.put("locationId", a.locationId);
    data.put("departmentId", a.departmentId);
    data.put("acquisitionCost", a.acquisitionCost);
    return data;
  }

  public static final String SELECT =
      "select a.*,c.name category_name,l.name location_name,d.name department_name,s.name"
          + " supplier_name,h.brand,h.model,h.serial_number,h.warranty_end_date,"
          + " coalesce(nullif(concat_ws(' ',e.first_name,e.last_name),''),concat_ws('"
          + " ',responsible.first_name,responsible.last_name))"
          + " assigned_employee,coalesce(e.employee_code,responsible.employee_code)"
          + " employee_code,coalesce(aa.employee_id,dd.responsible_employee_id)"
          + " employee_id,aa.assigned_at current_assigned_at,aa.expected_return_at"
          + " current_expected_return_at from assets a join asset_categories c on"
          + " c.id=a.category_id left join locations l on l.id=a.location_id left join departments"
          + " d on d.id=a.department_id left join suppliers s on s.id=a.supplier_id left join"
          + " hardware_asset_details h on h.asset_id=a.id left join asset_assignments aa on"
          + " aa.asset_id=a.id and aa.returned_at is null left join employees e on"
          + " e.id=aa.employee_id left join digital_asset_details dd on dd.asset_id=a.id left join"
          + " employees responsible on responsible.id=dd.responsible_employee_id";

  public record Filter(
      String search,
      String kind,
      String status,
      UUID categoryId,
      UUID employeeId,
      UUID departmentId,
      UUID locationId,
      String lifecycle,
      String expiry,
      String brand,
      String model,
      String person,
      @jakarta.validation.constraints.Pattern(regexp = "CURRENT|HISTORY|ANY") String personScope,
      @jakarta.validation.constraints.Pattern(regexp = "ASSIGNED|UNASSIGNED")
          String assignmentState,
      UUID supplierId,
      @jakarta.validation.constraints.Pattern(
              regexp = "ACQUISITION|ASSIGNED|RETURNED|WARRANTY|EXPIRATION")
          String dateField,
      @org.springframework.format.annotation.DateTimeFormat(
              iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
          LocalDate from,
      @org.springframework.format.annotation.DateTimeFormat(
              iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
          LocalDate to) {
    public Filter(
        String search,
        String kind,
        String status,
        UUID categoryId,
        UUID employeeId,
        UUID departmentId,
        UUID locationId,
        String lifecycle,
        String expiry) {
      this(
          search,
          kind,
          status,
          categoryId,
          employeeId,
          departmentId,
          locationId,
          lifecycle,
          expiry,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null);
    }

    public Filter withKind(String kind) {
      return new Filter(
          search,
          kind,
          status,
          categoryId,
          employeeId,
          departmentId,
          locationId,
          lifecycle,
          expiry,
          brand,
          model,
          person,
          personScope,
          assignmentState,
          supplierId,
          dateField,
          from,
          to);
    }
  }

  public record Query(String where, List<Object> args) {}

  public Query query(UUID org, Filter f) {
    access.role(org);
    StringBuilder w = new StringBuilder(" where a.organization_id=?");
    List<Object> args = new ArrayList<>();
    args.add(org);
    if (f.search() != null && !f.search().isBlank()) {
      w.append(
          " and (a.name ilike ? or a.asset_code ilike ? or h.serial_number ilike ? or h.brand ilike"
              + " ? or h.model ilike ? or dd.product ilike ?)");
      for (int i = 0; i < 6; i++) args.add("%" + f.search() + "%");
    }
    String[] cols = {
      "a.asset_kind",
      "a.status",
      "a.category_id",
      "a.supplier_id",
      "a.department_id",
      "a.location_id"
    };
    Object[] vals = {
      f.kind(), f.status(), f.categoryId(), f.supplierId(), f.departmentId(), f.locationId()
    };
    for (int i = 0; i < cols.length; i++)
      if (vals[i] != null && !vals[i].toString().isBlank()) {
        w.append(" and ").append(cols[i]).append("=?");
        args.add(vals[i]);
      }
    if ("EXPIRING".equals(f.lifecycle()))
      w.append(
          " and a.in_service_date is not null and a.useful_life_months is not null and"
              + " (a.in_service_date + make_interval(months=>a.useful_life_months))::date between"
              + " current_date and (current_date + make_interval(months=>"
              + alertMonths
              + "))::date");
    if ("EXCEEDED".equals(f.lifecycle()))
      w.append(
          " and (a.in_service_date + make_interval(months=>a.useful_life_months))::date <="
              + " current_date");
    if ("DIGITAL".equals(f.expiry()))
      w.append(
          " and a.status<>'PAYMENT_STOPPED' and exists(select 1 from digital_asset_details dd where"
              + " dd.asset_id=a.id and dd.expiration_date between current_date and"
              + " current_date+30)");
    if ("WARRANTY".equals(f.expiry()))
      w.append(" and h.warranty_end_date between current_date and current_date+30");
    if ("CURRENT".equals(f.lifecycle()))
      w.append(
          " and (a.in_service_date+make_interval(months=>a.useful_life_months))::date >"
              + " (current_date+make_interval(months=>"
              + alertMonths
              + "))::date");
    if ("NOT_CALCULABLE".equals(f.lifecycle()))
      w.append(" and (a.in_service_date is null or a.useful_life_months is null)");
    if (f.brand() != null && !f.brand().isBlank()) {
      w.append(" and h.brand ilike ?");
      args.add("%" + f.brand() + "%");
    }
    if (f.model() != null && !f.model().isBlank()) {
      w.append(" and h.model ilike ?");
      args.add("%" + f.model() + "%");
    }
    if ("UNASSIGNED".equals(f.assignmentState()))
      w.append(" and coalesce(aa.employee_id,dd.responsible_employee_id) is null");
    if ("ASSIGNED".equals(f.assignmentState()))
      w.append(" and coalesce(aa.employee_id,dd.responsible_employee_id) is not null");
    if (f.from() != null && f.to() != null && f.from().isAfter(f.to()))
      throw ApiException.invalid("La fecha inicial debe ser anterior a la final");
    boolean person = f.employeeId() != null || f.person() != null && !f.person().isBlank();
    boolean assignmentDate =
        (f.from() != null || f.to() != null)
            && Set.of("ASSIGNED", "RETURNED").contains(f.dateField() == null ? "" : f.dateField());
    String scope = f.personScope() == null ? "CURRENT" : f.personScope();
    if ((person && !scope.equals("CURRENT")) || assignmentDate) {
      w.append(
          " and exists(select 1 from asset_assignments ha join employees he on he.id=ha.employee_id"
              + " where ha.asset_id=a.id and ha.organization_id=a.organization_id");
      if (scope.equals("CURRENT")) w.append(" and ha.returned_at is null");
      if (scope.equals("HISTORY")) w.append(" and ha.returned_at is not null");
      if (f.employeeId() != null) {
        w.append(" and ha.employee_id=?");
        args.add(f.employeeId());
      }
      if (f.person() != null && !f.person().isBlank()) {
        w.append(" and concat_ws(' ',he.first_name,he.last_name,he.employee_code) ilike ?");
        args.add("%" + f.person() + "%");
      }
      if (assignmentDate)
        dateRange(
            w,
            args,
            "ha." + ("RETURNED".equals(f.dateField()) ? "returned_at" : "assigned_at"),
            f.from(),
            f.to(),
            true);
      w.append(")");
    } else if (person) {
      if (f.employeeId() != null) {
        w.append(" and coalesce(aa.employee_id,dd.responsible_employee_id)=?");
        args.add(f.employeeId());
      }
      if (f.person() != null && !f.person().isBlank()) {
        w.append(
            " and concat_ws('"
                + " ',e.first_name,e.last_name,e.employee_code,responsible.first_name,responsible.last_name,responsible.employee_code)"
                + " ilike ?");
        args.add("%" + f.person() + "%");
      }
    }
    if (!assignmentDate && (f.from() != null || f.to() != null))
      dateRange(
          w,
          args,
          switch (f.dateField() == null ? "ACQUISITION" : f.dateField()) {
            case "WARRANTY" -> "h.warranty_end_date";
            case "EXPIRATION" -> "dd.expiration_date";
            default -> "a.acquisition_date";
          },
          f.from(),
          f.to(),
          false);
    return new Query(w.toString(), args);
  }

  private static void dateRange(
      StringBuilder sql,
      List<Object> args,
      String column,
      LocalDate from,
      LocalDate to,
      boolean timestamp) {
    if (from != null) {
      sql.append(" and ").append(column).append(">=?");
      args.add(
          timestamp
              ? java.sql.Timestamp.from(from.atStartOfDay(ZoneOffset.UTC).toInstant())
              : from);
    }
    if (to != null) {
      sql.append(" and ").append(column).append(timestamp ? "<?" : "<=?");
      args.add(
          timestamp
              ? java.sql.Timestamp.from(to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant())
              : to);
    }
  }

  public Map<String, Object> list(
      UUID org, Filter f, int page, int size, String sort, String direction) {
    var q = query(org, f);
    page = Math.max(0, page);
    size = Math.min(100, Math.max(1, size));
    String col =
        Map.of(
                "name",
                "a.name",
                "assetCode",
                "a.asset_code",
                "createdAt",
                "a.created_at",
                "status",
                "a.status")
            .getOrDefault(sort == null ? "" : sort, "a.created_at");
    Long total =
        db.queryForObject(
            "select count(*) from (" + SELECT + q.where() + ") result",
            Long.class,
            q.args().toArray());
    var args = new ArrayList<>(q.args());
    args.add(size);
    args.add(page * size);
    var rows =
        db.queryForList(
            SELECT
                + q.where()
                + " order by "
                + col
                + ("asc".equalsIgnoreCase(direction) ? " asc" : " desc")
                + ",a.id limit ? offset ?",
            args.toArray());
    rows.forEach(this::enrich);
    return Map.of(
        "content",
        rows,
        "totalElements",
        total,
        "page",
        page,
        "size",
        size,
        "totalPages",
        (total + size - 1) / size);
  }

  private void enrich(Map<String, Object> row) {
    var start = (java.sql.Date) row.get("in_service_date");
    row.put(
        "lifecycle",
        Lifecycle.calculate(
            start == null ? null : start.toLocalDate(),
            (Integer) row.get("useful_life_months"),
            LocalDate.now(ZoneOffset.UTC),
            alertMonths));
  }

  public Map<String, Object> detail(UUID org, UUID id) {
    require(org, id);
    var row = db.queryForMap(SELECT + " where a.organization_id=? and a.id=?", org, id);
    enrich(row);
    if (row.get("asset_kind").equals("HARDWARE")) {
      var h =
          db.queryForMap(
              "select"
                  + " brand,model,serial_number,patrimonial_tag,physical_condition,warranty_end_date,specifications::text"
                  + " from hardware_asset_details where organization_id=? and asset_id=?",
              org,
              id);
      h.put("specifications", json.read((String) h.get("specifications")));
      row.put("hardware", h);
    } else
      row.put(
          "digital",
          db.queryForMap(
              "select"
                  + " product,license_type,contract_reference,activation_date,expiration_date,auto_renew,renewal_cost,seats,responsible_employee_id,management_url"
                  + " from digital_asset_details where organization_id=? and asset_id=?",
              org,
              id));
    row.put("events", audit.history(org, id));
    var archive =
        db.queryForList(
            "select * from asset_archive_entries where organization_id=? and asset_id=?"
                + " order by recorded_at desc,id desc limit 1",
            org,
            id);
    row.put("archive", archive.isEmpty() ? null : archive.getFirst());
    return row;
  }

  @Transactional
  public Map<String, Object> status(UUID org, UUID id, String next) {
    return status(org, id, next, null);
  }

  @Transactional
  public Map<String, Object> status(UUID org, UUID id, String next, String reason) {
    var a = locked(org, id);
    boolean digital = "DIGITAL".equals(a.assetKind);
    var allowed =
        digital
            ? Set.of("AVAILABLE", "PAYMENT_STOPPED")
            : Set.of("AVAILABLE", "IN_MAINTENANCE", "RETIRED", "DISPOSED", "LOST");
    if (!allowed.contains(next)) throw ApiException.invalid("Estado no válido");
    if (a.status.equals("ASSIGNED"))
      throw ApiException.conflict("Registra primero la devolución del activo");
    if (a.status.equals(next)) return detail(org, id);
    boolean close = Set.of("RETIRED", "DISPOSED", "PAYMENT_STOPPED").contains(next);
    if (close && (reason == null || reason.isBlank() || reason.trim().length() > 2000))
      throw ApiException.invalid("Indica el motivo (entre 1 y 2000 caracteres)");
    String before = a.status;
    a.status = next;
    a.updatedAt = Instant.now();
    assets.saveAndFlush(a);
    if (close) {
      db.update(
          "insert into asset_archive_entries(organization_id,asset_id,category_id,category_name,"
              + "asset_code,asset_name,asset_kind,acquisition_date,status,occurred_at,reason)"
              + " select"
              + " a.organization_id,a.id,a.category_id,c.name,a.asset_code,a.name,a.asset_kind,a.acquisition_date,a.status,?,?"
              + " from assets a join asset_categories c on c.id=a.category_id where a.id=? and"
              + " a.organization_id=?",
          java.sql.Timestamp.from(a.updatedAt),
          reason.trim(),
          id,
          org);
      if (digital)
        db.update(
            "update digital_asset_details set auto_renew=false where asset_id=? and"
                + " organization_id=?",
            id,
            org);
    }
    audit.record(
        org,
        id,
        "STATUS_CHANGED",
        close
            ? Map.of("before", before, "after", next, "reason", reason.trim())
            : Map.of("before", before, "after", next));
    return detail(org, id);
  }

  private void archiveAccess(UUID org, String kind) {
    access.role(org);
    if (!Set.of("HARDWARE", "DIGITAL").contains(kind))
      throw ApiException.invalid("Tipo de activo no válido");
  }

  public List<Map<String, Object>> archiveCategories(UUID org, String kind) {
    archiveAccess(org, kind);
    return db.queryForList(
        "select e.category_id,c.name category_name,count(*) total from asset_archive_entries e join"
            + " asset_categories c on c.id=e.category_id where e.organization_id=? and"
            + " e.asset_kind=? group by e.category_id,c.name order by c.name,e.category_id",
        org,
        kind);
  }

  public Map<String, Object> archive(
      UUID org, String kind, UUID categoryId, String search, int page, int size) {
    archiveAccess(org, kind);
    String where = " where organization_id=? and asset_kind=?";
    List<Object> args = new ArrayList<>(List.of(org, kind));
    if (categoryId != null) {
      where += " and category_id=?";
      args.add(categoryId);
    }
    if (search != null && !search.isBlank()) {
      where += " and (asset_name ilike ? or asset_code ilike ? or reason ilike ?)";
      for (int i = 0; i < 3; i++) args.add("%" + search + "%");
    }
    Long total =
        db.queryForObject(
            "select count(*) from asset_archive_entries" + where, Long.class, args.toArray());
    page = Math.max(0, page);
    size = Math.max(1, Math.min(100, size));
    args.add(size);
    args.add(page * size);
    var rows =
        db.queryForList(
            "select * from asset_archive_entries"
                + where
                + " order by occurred_at desc nulls last,recorded_at desc,id desc limit ? offset ?",
            args.toArray());
    return Map.of(
        "content",
        rows,
        "totalElements",
        total,
        "page",
        page,
        "size",
        size,
        "totalPages",
        (total + size - 1) / size);
  }
}
