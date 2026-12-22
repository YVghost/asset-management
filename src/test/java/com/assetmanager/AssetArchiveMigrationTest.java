package com.assetmanager;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

@EnabledIf("dockerAvailable")
class AssetArchiveMigrationTest {
  static boolean dockerAvailable() {
    return DockerClientFactory.instance().isDockerAvailable();
  }

  @Test
  void upgradesExistingClosuresWithoutInventingMissingDatesOrReasons() {
    try (var container = new PostgreSQLContainer("postgres:17.6-alpine")) {
      container.start();
      var source =
          new DriverManagerDataSource(
              container.getJdbcUrl(), container.getUsername(), container.getPassword());
      Flyway.configure().dataSource(source).target("5").load().migrate();
      var db = new JdbcTemplate(source);
      UUID org = UUID.randomUUID(),
          user = UUID.randomUUID(),
          hardware = UUID.randomUUID(),
          digital = UUID.randomUUID();
      UUID retired = UUID.randomUUID(), stopped = UUID.randomUUID(), unknown = UUID.randomUUID();
      db.update("insert into organizations(id,name) values(?,'Migration test')", org);
      db.update(
          "insert into app_users(id,email,password_hash,full_name)"
              + " values(?,'migration@example.test','unused','Test')",
          user);
      db.update(
          "insert into asset_categories(id,organization_id,name,asset_kind)"
              + " values(?,?,?,'HARDWARE'),(?,?,'Software','DIGITAL')",
          hardware,
          org,
          "C".repeat(160),
          digital,
          org);
      for (UUID id : new UUID[] {retired, stopped, unknown}) {
        boolean isDigital = id.equals(stopped);
        db.update(
            "insert into"
                + " assets(id,organization_id,asset_code,name,asset_kind,category_id,status,created_by,acquisition_date)"
                + " values(?,?,?,?,?,?,?,?,'2020-01-02')",
            id,
            org,
            id.toString(),
            "Legacy",
            isDigital ? "DIGITAL" : "HARDWARE",
            isDigital ? digital : hardware,
            isDigital ? "DISPOSED" : "RETIRED",
            user);
      }
      db.update(
          "insert into digital_asset_details(asset_id,organization_id,auto_renew) values(?,?,true)",
          stopped,
          org);
      db.update(
          "insert into"
              + " asset_events(id,organization_id,asset_id,user_id,event_type,occurred_at,changes)"
              + " values(gen_random_uuid(),?,?,?,'STATUS_CHANGED','2024-02-03T10:00:00Z','{\"before\":\"AVAILABLE\",\"after\":\"RETIRED\",\"reason\":\"Desgaste\"}')",
          org,
          retired,
          user);
      UUID reactivated = UUID.randomUUID();
      db.update(
          "insert into"
              + " assets(id,organization_id,asset_code,name,asset_kind,category_id,status,created_by)"
              + " values(?,?,'REACTIVATED','Activo reactivado','HARDWARE',?,'AVAILABLE',?)",
          reactivated,
          org,
          hardware,
          user);
      db.update(
          "insert into"
              + " asset_events(id,organization_id,asset_id,user_id,event_type,occurred_at,changes)"
              + " values(gen_random_uuid(),?,?,?,'STATUS_CHANGED','2023-01-01T10:00:00Z','{\"before\":\"AVAILABLE\",\"after\":\"RETIRED\"}')",
          org,
          reactivated,
          user);
      Flyway.configure().dataSource(source).load().migrate();
      assertEquals(4L, db.queryForObject("select count(*) from asset_archive_entries", Long.class));
      assertEquals(
          1L,
          db.queryForObject(
              "select count(*) from asset_archive_entries where asset_id=?",
              Long.class,
              reactivated));
      assertEquals(
          "AVAILABLE",
          db.queryForObject("select status from assets where id=?", String.class, reactivated));
      var known = db.queryForMap("select * from asset_archive_entries where asset_id=?", retired);
      assertEquals("Desgaste", known.get("reason"));
      assertEquals("C".repeat(160), known.get("category_name"));
      assertEquals(
          Instant.parse("2024-02-03T10:00:00Z"),
          ((java.sql.Timestamp) known.get("occurred_at")).toInstant());
      var missing = db.queryForMap("select * from asset_archive_entries where asset_id=?", unknown);
      assertNull(missing.get("occurred_at"));
      assertNull(missing.get("reason"));
      assertEquals(
          "PAYMENT_STOPPED",
          db.queryForObject("select status from assets where id=?", String.class, stopped));
      assertFalse(
          db.queryForObject(
              "select auto_renew from digital_asset_details where asset_id=?",
              Boolean.class,
              stopped));
      assertEquals(
          "2020-01-02",
          db.queryForObject(
              "select acquisition_date::text from asset_archive_entries where asset_id=?",
              String.class,
              stopped));
      Flyway.configure().dataSource(source).load().validate();
    }
  }
}
