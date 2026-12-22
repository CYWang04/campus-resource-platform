ALTER TABLE resource_audit_events ADD COLUMN maintenance_source_id CHAR(36) NULL;

-- Backfill only earlier system cancellations with an exact, known maintenance source.
UPDATE resource_audit_events
SET maintenance_source_id=SUBSTRING(reason,6)
WHERE actor_id='M3_MAINTENANCE' AND action='MAINTENANCE_CANCELLED'
  AND CHAR_LENGTH(reason)=41 AND reason LIKE '维修来源 %'
  AND EXISTS (SELECT 1 FROM resource_effects e
    WHERE e.source_type='M3_MAINTENANCE' AND e.source_id=SUBSTRING(resource_audit_events.reason,6));

CREATE INDEX ix_audit_maintenance ON resource_audit_events(maintenance_source_id,entity_type,entity_id);
CREATE INDEX ix_cancellation_source ON resource_cancellation_tasks(maintenance_source_id,application_id);
