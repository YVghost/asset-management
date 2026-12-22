ALTER TABLE assets DROP CONSTRAINT assets_status_check;
ALTER TABLE assets ADD CONSTRAINT assets_status_check
 CHECK (status IN ('AVAILABLE','ASSIGNED','IN_MAINTENANCE','RETIRED','DISPOSED','LOST','PAYMENT_STOPPED'));
ALTER TABLE assets ADD CONSTRAINT assets_payment_status_kind_check
 CHECK (status <> 'PAYMENT_STOPPED' OR asset_kind = 'DIGITAL');

CREATE TABLE asset_archive_entries (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 organization_id uuid NOT NULL REFERENCES organizations(id),
 asset_id uuid NOT NULL,
 category_id uuid NOT NULL,
 category_name varchar(160) NOT NULL,
 asset_code varchar(80) NOT NULL,
 asset_name varchar(200) NOT NULL,
 asset_kind varchar(15) NOT NULL CHECK (asset_kind IN ('HARDWARE','DIGITAL')),
 acquisition_date date,
 status varchar(30) NOT NULL CHECK (status IN ('RETIRED','DISPOSED','PAYMENT_STOPPED')),
 occurred_at timestamptz,
 reason varchar(2000),
 recorded_at timestamptz NOT NULL DEFAULT now(),
 FOREIGN KEY(organization_id,asset_id) REFERENCES assets(organization_id,id),
 FOREIGN KEY(organization_id,category_id) REFERENCES asset_categories(organization_id,id),
 CHECK ((asset_kind='HARDWARE' AND status IN ('RETIRED','DISPOSED'))
     OR (asset_kind='DIGITAL' AND status='PAYMENT_STOPPED'))
);
CREATE INDEX archive_organization_category ON asset_archive_entries(organization_id,asset_kind,category_id);
CREATE INDEX archive_asset ON asset_archive_entries(organization_id,asset_id);

-- Include documented past closures, even when the asset has since been reactivated.
INSERT INTO asset_archive_entries
 (id,organization_id,asset_id,category_id,category_name,asset_code,asset_name,asset_kind,
  acquisition_date,status,occurred_at,reason)
SELECT e.id,a.organization_id,a.id,a.category_id,c.name,a.asset_code,a.name,a.asset_kind,
 a.acquisition_date,CASE WHEN a.asset_kind='DIGITAL' THEN 'PAYMENT_STOPPED' ELSE e.changes->>'after' END,
 e.occurred_at,e.changes->>'reason'
FROM asset_events e JOIN assets a ON a.id=e.asset_id AND a.organization_id=e.organization_id
JOIN asset_categories c ON c.id=a.category_id
WHERE e.event_type='STATUS_CHANGED' AND e.changes->>'after' IN ('RETIRED','DISPOSED')
 AND e.changes->>'before' IS DISTINCT FROM e.changes->>'after';

-- Do not invent dates or reasons for legacy closures without an audit record.
INSERT INTO asset_archive_entries
 (organization_id,asset_id,category_id,category_name,asset_code,asset_name,asset_kind,
  acquisition_date,status)
SELECT a.organization_id,a.id,a.category_id,c.name,a.asset_code,a.name,a.asset_kind,
 a.acquisition_date,CASE WHEN a.asset_kind='DIGITAL' THEN 'PAYMENT_STOPPED' ELSE a.status END
FROM assets a JOIN asset_categories c ON c.id=a.category_id
WHERE a.status IN ('RETIRED','DISPOSED') AND NOT EXISTS (
 SELECT 1 FROM asset_archive_entries e WHERE e.asset_id=a.id
  AND e.organization_id=a.organization_id
  AND e.status=CASE WHEN a.asset_kind='DIGITAL' THEN 'PAYMENT_STOPPED' ELSE a.status END
);

UPDATE digital_asset_details d SET auto_renew=false
FROM assets a WHERE a.id=d.asset_id AND a.asset_kind='DIGITAL' AND a.status IN ('RETIRED','DISPOSED');
UPDATE assets SET status='PAYMENT_STOPPED' WHERE asset_kind='DIGITAL' AND status IN ('RETIRED','DISPOSED');
