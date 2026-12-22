package cn.edu.fudan.campus.m2;

import cn.edu.fudan.campus.common.*;
import cn.edu.fudan.campus.common.AuditTrail.*;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public class ApplicationAudit {
  private final JdbcTemplate db;
  private final Identity identity;
  private final AuthController auth;

  public ApplicationAudit(JdbcTemplate db, Identity identity, AuthController auth) {
    this.db = db;
    this.identity = identity;
    this.auth = auth;
  }

  @PostMapping("/internal/v1/audit/applications")
  public Segment trace(@RequestHeader(value="X-Service-Key",required=false) String key,
      @RequestHeader(value="Authorization",required=false) String bearer,
      @Valid @RequestBody Applications input) {
    identity.internal(key);
    auth.requireLocal(bearer, "audit:read");
    List<String> ids = input.ids().stream().map(Ids::uuid).distinct().toList();
    String slots = AuditTrail.placeholders(ids);
    List<Event> events = new ArrayList<>();
    var missing = new ArrayList<>(ids);
    missing.removeAll(db.queryForList("SELECT id FROM room_applications WHERE id IN (" + slots + ")",
        String.class, ids.toArray()));
    events.addAll(db.query("""
        SELECT created_at,application_id AS entity_id,action,actor_id,request_id,
          NULL AS reference_id,NULL AS state_value
        FROM application_audit_events WHERE application_id IN (%s) ORDER BY created_at,id LIMIT 501
        """.formatted(slots), (r,n) -> Event.from(r,"M2","APPLICATION"), ids.toArray()));
    events.addAll(db.query("""
        SELECT created_at,application_id AS entity_id,'CANCELLATION_RECEIVED' AS action,
          NULL AS actor_id,NULL AS request_id,event_id AS reference_id,NULL AS state_value
        FROM application_cancellation_events WHERE application_id IN (%s) ORDER BY created_at,event_id LIMIT 501
        """.formatted(slots), (r,n) -> Event.from(r,"M2","CALLBACK"), ids.toArray()));
    events.addAll(db.query("""
        SELECT created_at,application_id AS entity_id,'NOTICE_QUEUED' AS action,
          NULL AS actor_id,NULL AS request_id,event_key AS reference_id,status AS state_value
        FROM application_notification_tasks WHERE application_id IN (%s) ORDER BY created_at,id LIMIT 501
        """.formatted(slots), (r,n) -> Event.from(r,"M2","NOTICE_TASK"), ids.toArray()));
    return AuditTrail.segment(events, missing);
  }
}
