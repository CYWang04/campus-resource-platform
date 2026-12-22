package cn.edu.fudan.campus.m3;

import cn.edu.fudan.campus.common.*;
import cn.edu.fudan.campus.common.AuditTrail.*;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public class DeliveryAudit {
  private final Identity identity;
  private final JdbcTemplate db;

  public DeliveryAudit(Identity identity, JdbcTemplate db) {
    this.identity = identity;
    this.db = db;
  }

  @PostMapping("/internal/v1/audit/delivery")
  public Segment trace(@RequestHeader(value="X-Service-Key",required=false) String key,
      @RequestHeader(value="Authorization",required=false) String bearer,
      @Valid @RequestBody Delivery input) {
    identity.internal(key);
    identity.require(bearer, "audit:read");
    var events = new ArrayList<Event>();
    var missing = new ArrayList<String>();
    if (input.orderId() != null) {
      String id = Ids.uuid(input.orderId());
      events.addAll(db.query("""
          SELECT created_at,order_id AS entity_id,action,actor_id,request_id,
            NULL AS reference_id,NULL AS state_value
          FROM audit_events WHERE order_id=? ORDER BY created_at,id LIMIT 501
          """, (r,n) -> Event.from(r,"M3","WORK_ORDER"),id));
      if (events.isEmpty()) missing.add(id);
    }
    var keys = input.eventKeys();
    if (!keys.isEmpty()) {
      var slots = AuditTrail.placeholders(keys);
      var notices = db.query("""
          SELECT created_at,id AS entity_id,'INBOX_STORED' AS action,NULL AS actor_id,NULL AS request_id,
            external_event_key AS reference_id,mail_state AS state_value
          FROM notifications WHERE external_event_key IN (%s) ORDER BY created_at,id
          """.formatted(slots), (r,n) -> Event.from(r,"M3","NOTICE"),keys.toArray());
      events.addAll(notices);
      var received = notices.stream().map(Event::reference).toList();
      for (String event : keys) if (!received.contains(event)) missing.add(event);
      events.addAll(db.query("""
          SELECT a.created_at,a.notification_id AS entity_id,a.action,a.actor_id,a.request_id,
            n.external_event_key AS reference_id,NULL AS state_value
          FROM notification_audit_events a JOIN notifications n ON n.id=a.notification_id
          WHERE n.external_event_key IN (%s) ORDER BY a.created_at,a.id LIMIT 501
          """.formatted(slots), (r,n) -> Event.from(r,"M3","DELIVERY"),keys.toArray()));
    }
    return AuditTrail.segment(events,missing);
  }
}
