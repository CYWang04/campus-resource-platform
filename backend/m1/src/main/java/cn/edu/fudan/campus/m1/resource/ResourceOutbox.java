package cn.edu.fudan.campus.m1.resource;

import cn.edu.fudan.campus.common.Ids;
import cn.edu.fudan.campus.common.Trace;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Only persist tasks here. The scheduled workers send HTTP requests after commit. */
@Repository
public class ResourceOutbox {
  private final JdbcTemplate db;

  public ResourceOutbox(JdbcTemplate db) {
    this.db = db;
  }

  public void notifyReservation(Map<String, Object> booking, String type, String message) {
    db.update("""
        INSERT IGNORE INTO reservation_notification_tasks(id,event_key,reservation_id,user_id,email,message)
        VALUES(?,?,?,?,?,?)
        """, Ids.uuid(), type + ":" + booking.get("id"), booking.get("id"),
        booking.get("user_id"), booking.get("user_email"), message);
  }

  void cancelApplication(String roomId, String maintenanceId, Map<String, Object> source) {
    db.update("""
        INSERT INTO resource_cancellation_tasks
          (id,application_id,room_id,source_version,maintenance_source_id,request_id)
        VALUES(?,?,?,?,?,?)
        """, Ids.uuid(), source.get("source_id"), roomId, source.get("source_version"),
        maintenanceId, Trace.id());
  }

  public List<Map<String, Object>> pendingCancellations() {
    return db.queryForList("""
        SELECT * FROM resource_cancellation_tasks
        WHERE status='PENDING' AND next_attempt<=CURRENT_TIMESTAMP ORDER BY created_at LIMIT 20
        """);
  }

  public List<Map<String, Object>> pendingNotifications() {
    return db.queryForList("""
        SELECT t.*,r.status AS reservation_status,r.start_at
        FROM reservation_notification_tasks t JOIN reservations r ON r.id=t.reservation_id
        WHERE t.status='PENDING' AND t.next_attempt<=CURRENT_TIMESTAMP ORDER BY t.created_at LIMIT 20
        """);
  }

  public void skipNotification(String id) {
    db.update("UPDATE reservation_notification_tasks SET status='SKIPPED' WHERE id=? AND status='PENDING'", id);
  }

  public void cancellationSent(String id) {
    db.update("UPDATE resource_cancellation_tasks SET status='SENT',last_error=NULL WHERE id=?", id);
  }

  public void notificationSent(String id) {
    db.update("UPDATE reservation_notification_tasks SET status='SENT',last_error=NULL WHERE id=?", id);
  }

  public void retryCancellation(String id, int attempts, Instant now) {
    db.update("""
        UPDATE resource_cancellation_tasks SET attempts=?,next_attempt=?,last_error=?
        WHERE id=? AND status='PENDING'
        """, attempts, nextAttempt(now, attempts), "M2 取消同步暂未完成，将使用相同事件编号重试", id);
  }

  public void rejectedNotification(String id) {
    db.update("""
        UPDATE reservation_notification_tasks SET status='FAILED',last_error=?
        WHERE id=? AND status='PENDING'
        """, "通知参数或事件编号冲突，需人工核对原事件", id);
  }

  public void retryNotification(String id, int attempts, Instant now) {
    db.update("""
        UPDATE reservation_notification_tasks SET attempts=?,next_attempt=?,last_error=?
        WHERE id=? AND status='PENDING'
        """, attempts, nextAttempt(now, attempts), "通知服务暂不可用，将继续重试", id);
  }

  private static Timestamp nextAttempt(Instant now, int attempts) {
    return Timestamp.from(now.plusSeconds(Math.min(60, attempts * 5L)));
  }

  public List<Map<String, Object>> recentCancellations() {
    return db.queryForList("""
        SELECT id,application_id,room_id,status,attempts,last_error,next_attempt
        FROM resource_cancellation_tasks ORDER BY created_at DESC LIMIT 100
        """);
  }
}
