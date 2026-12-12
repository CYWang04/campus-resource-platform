package cn.edu.fudan.campus.m1.resource;

import cn.edu.fudan.campus.common.Ids;
import cn.edu.fudan.campus.common.Trace;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ResourceAuditLog {
  private final JdbcTemplate db;

  public ResourceAuditLog(JdbcTemplate db) {
    this.db = db;
  }

  public void record(String actor, String action, String type, String id, String reason) {
    db.update("""
        INSERT INTO resource_audit_events(id,actor_id,action,entity_type,entity_id,reason,request_id)
        VALUES(?,?,?,?,?,?,?)
        """, Ids.uuid(), actor, action, type, id, reason, Trace.id());
  }

  void maintenanceCancellation(String type, String id, String maintenanceId) {
    db.update("""
        INSERT INTO resource_audit_events(id,actor_id,action,entity_type,entity_id,reason,request_id,
          maintenance_source_id) VALUES(?,'M3_MAINTENANCE','MAINTENANCE_CANCELLED',?,?,?,?,?)
        """, Ids.uuid(), type, id, "维修来源 " + maintenanceId, Trace.id(), maintenanceId);
  }

  public List<Map<String, Object>> recent() {
    return db.queryForList("SELECT * FROM resource_audit_events ORDER BY created_at DESC LIMIT 100");
  }
}
