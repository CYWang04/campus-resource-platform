package cn.edu.fudan.campus.m3;

import cn.edu.fudan.campus.common.*;
import jakarta.validation.constraints.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class NotificationCenter {
  public record Event(@NotBlank @Size(max=100) String eventId,
      @NotBlank @Size(max=36) String userId, @NotBlank @Email @Size(max=200) String email,
      @NotBlank @Size(max=500) String message) {}
  public record Delivery(String id, String claim, String email, String message, int failures) {}

  private final JdbcTemplate db;

  public NotificationCenter(JdbcTemplate db) {
    this.db = db;
  }

  /** Serialize concurrent replays through the unique event key without swallowing malformed rows. */
  public Map<String, Object> receive(Event input) {
    String id = Ids.uuid();
    db.update("""
        INSERT INTO notifications(id,user_id,email,message,external_event_key) VALUES(?,?,?,?,?)
        ON DUPLICATE KEY UPDATE external_event_key=external_event_key
        """, id, input.userId(), input.email(), input.message(), input.eventId());
    var row = db.queryForMap("""
        SELECT id,user_id,email,message,external_event_key FROM notifications
        WHERE external_event_key=? FOR UPDATE
        """, input.eventId());
    if (!input.eventId().equals(row.get("external_event_key"))
        || !input.userId().equals(row.get("user_id")) || !input.email().equals(row.get("email"))
        || !input.message().equals(row.get("message")))
      throw Api.fail(409, "NOTIFICATION_EVENT_CONFLICT", "事件编号已用于不同通知");
    if (id.equals(row.get("id"))) record(id,"SYSTEM","RECEIVED");
    return Map.of("accepted", true, "eventId", input.eventId());
  }

  public List<Map<String,Object>> inbox(String userId) {
    return db.queryForList("""
        SELECT id,message,is_read,mail_state,created_at FROM notifications
        WHERE user_id=? ORDER BY created_at DESC,id LIMIT 100
        """, userId);
  }

  public void markRead(String userId, String id) {
    String notice = Ids.uuid(id);
    var rows = db.queryForList("SELECT is_read FROM notifications WHERE id=? AND user_id=? FOR UPDATE",
        Boolean.class, notice, userId);
    if (rows.isEmpty()) throw Api.fail(404, "NOTICE_NOT_FOUND", "通知不存在");
    if (Boolean.TRUE.equals(rows.getFirst())) return;
    db.update("UPDATE notifications SET is_read=TRUE WHERE id=? AND user_id=?", notice, userId);
    record(notice,userId,"READ");
  }

  public List<Map<String,Object>> failures() {
    return db.queryForList("""
        SELECT id,external_event_key AS event_id,mail_state,mail_attempts,mail_error,created_at
        FROM notifications WHERE mail_state='FAILED' ORDER BY created_at DESC,id LIMIT 100
        """);
  }

  public void retry(String actor, String id) {
    String notice = Ids.uuid(id);
    int changed = db.update("""
        UPDATE notifications SET mail_state='PENDING',mail_attempts=0,mail_error=NULL,
          mail_claim=NULL,next_attempt=CURRENT_TIMESTAMP(6) WHERE id=? AND mail_state='FAILED'
        """, notice);
    if (changed != 1)
      throw Api.fail(409, "MAIL_NOT_FAILED", "只能重新投递失败的邮件");
    record(notice,actor,"MAIL_REQUEUED");
  }

  @Transactional(readOnly = true)
  public List<String> pending() {
    return db.queryForList("""
        SELECT id FROM notifications WHERE mail_state='PENDING' AND next_attempt<=CURRENT_TIMESTAMP(6)
        ORDER BY next_attempt,id LIMIT 20
        """, String.class);
  }

  // A crashed sender releases its claim by expiry. No database lock is held during SMTP.
  public Optional<Delivery> claim(String id) {
    String claim = Ids.uuid();
    int changed = db.update("""
        UPDATE notifications SET mail_claim=?,next_attempt=?
        WHERE id=? AND mail_state='PENDING' AND next_attempt<=CURRENT_TIMESTAMP(6)
        """, claim, Timestamp.from(Instant.now().plusSeconds(120)), id);
    if (changed != 1) return Optional.empty();
    return Optional.of(db.queryForObject("SELECT email,message,mail_attempts FROM notifications WHERE id=?",
        (r,n) -> new Delivery(id,claim,r.getString(1),r.getString(2),r.getInt(3)), id));
  }

  public void finish(Delivery d, boolean sent) {
    int failures = d.failures() + (sent ? 0 : 1);
    String state = sent ? "SENT" : failures >= 10 ? "FAILED" : "PENDING";
    int changed = db.update("""
        UPDATE notifications SET mail_state=?,mail_claim=NULL,mail_attempts=?,mail_error=?,next_attempt=?
        WHERE id=? AND mail_state='PENDING' AND mail_claim=?
        """, state, failures, sent ? null : "SMTP_DELIVERY_FAILED",
        Timestamp.from(Instant.now().plusSeconds(30)), d.id(), d.claim());
    if (changed == 1) record(d.id(), "SYSTEM", "MAIL_" + state);
  }

  private void record(String id, String actor, String action) {
    db.update("""
        INSERT INTO notification_audit_events(id,notification_id,actor_id,action,request_id)
        VALUES(?,?,?,?,?)
        """, Ids.uuid(), id, actor, action, Trace.id());
  }
}
