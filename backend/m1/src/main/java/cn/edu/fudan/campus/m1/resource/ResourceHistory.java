package cn.edu.fudan.campus.m1.resource;

import cn.edu.fudan.campus.common.*;
import cn.edu.fudan.campus.common.AuditTrail.Event;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ResourceHistory {
  public enum Kind { WORK_ORDER, APPLICATION, RESERVATION }
  public record Related(String orderId, List<String> applications, List<Event> events, boolean truncated) {}
  private final JdbcTemplate db;

  public ResourceHistory(JdbcTemplate db) {
    this.db = db;
  }

  /** Read a bounded local snapshot before any peer is contacted. */
  @Transactional(readOnly=true)
  public Related lookup(Kind kind, String id) {
    String entity = switch(kind) {
      case WORK_ORDER -> "M3_MAINTENANCE";
      case APPLICATION -> "M2_ROOM_APPLICATION";
      case RESERVATION -> "M1_RESERVATION";
    };
    String order = kind == Kind.WORK_ORDER ? id : db.queryForList("""
        SELECT maintenance_source_id FROM resource_audit_events
        WHERE entity_type=? AND entity_id=? AND maintenance_source_id IS NOT NULL
        ORDER BY created_at LIMIT 1
        """, String.class,entity,id).stream().findFirst().orElse(null);
    var applications = new ArrayList<String>();
    var reservations = new ArrayList<String>();
    if (kind == Kind.APPLICATION) applications.add(id);
    if (kind == Kind.RESERVATION) reservations.add(id);
    if (kind == Kind.WORK_ORDER) {
      applications.addAll(db.queryForList("""
          SELECT application_id FROM resource_cancellation_tasks
          WHERE maintenance_source_id=? ORDER BY application_id LIMIT 51
          """,String.class,id));
      reservations.addAll(db.queryForList("""
          SELECT entity_id FROM resource_audit_events
          WHERE maintenance_source_id=? AND entity_type='M1_RESERVATION' ORDER BY entity_id LIMIT 51
          """,String.class,id));
    }
    boolean limited = applications.size()>50 || reservations.size()>50;
    List<String> apps = applications.stream().limit(50).toList();
    List<String> seats = reservations.stream().limit(50).toList();
    var events = new ArrayList<Event>();
    if (order != null) history(events,"M3_MAINTENANCE",List.of(order));
    if (!apps.isEmpty()) {
      history(events,"M2_ROOM_APPLICATION",apps);
      events.addAll(db.query("""
          SELECT created_at,application_id AS entity_id,'CANCELLATION_QUEUED' AS action,
            NULL AS actor_id,request_id,id AS reference_id,status AS state_value
          FROM resource_cancellation_tasks WHERE application_id IN (%s) ORDER BY created_at
          """.formatted(AuditTrail.placeholders(apps)),(r,n) -> Event.from(r,"M1","CALLBACK"),apps.toArray()));
    }
    if (!seats.isEmpty()) {
      history(events,"M1_RESERVATION",seats);
      events.addAll(db.query("""
          SELECT created_at,reservation_id AS entity_id,'NOTICE_QUEUED' AS action,NULL AS actor_id,
            NULL AS request_id,event_key AS reference_id,status AS state_value
          FROM reservation_notification_tasks WHERE reservation_id IN (%s) ORDER BY created_at,id LIMIT 501
          """.formatted(AuditTrail.placeholders(seats)),(r,n) -> Event.from(r,"M1","NOTICE_TASK"),seats.toArray()));
    }
    return new Related(order,apps,events.stream().limit(500).toList(),limited || events.size()>500);
  }

  private void history(List<Event> events,String type,List<String> ids) {
    events.addAll(db.query("""
        SELECT created_at,entity_id,action,actor_id,request_id,maintenance_source_id AS reference_id,
          NULL AS state_value FROM resource_audit_events
        WHERE entity_type=? AND entity_id IN (%s) ORDER BY created_at,id LIMIT 501
        """.formatted(AuditTrail.placeholders(ids)),(r,n) -> Event.from(r,"M1",type),
        java.util.stream.Stream.concat(java.util.stream.Stream.of(type),ids.stream()).toArray()));
  }
}
