package cn.edu.fudan.campus.m1;

import cn.edu.fudan.campus.common.*;
import cn.edu.fudan.campus.m1.resource.BookingPolicy;
import cn.edu.fudan.campus.m1.resource.ResourceAllocation;
import cn.edu.fudan.campus.m1.resource.ResourceAuditLog;
import cn.edu.fudan.campus.m1.resource.ResourceOutbox;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.*;

@Component
public class ReservationWorker {
  private final JdbcTemplate db;
  private final Identity identity;
  private final RestClient notices;
  private final BookingPolicy policy;
  private final ResourceAuditLog audit;
  private final ResourceAllocation allocation;
  private final ResourceOutbox outbox;

  public ReservationWorker(JdbcTemplate db, Identity identity, @Value("${campus.notification-url}") String url,
      BookingPolicy policy, ResourceAuditLog audit, ResourceAllocation allocation, ResourceOutbox outbox) {
    this.db = db;
    this.identity = identity;
    this.policy = policy;
    this.audit = audit;
    this.allocation = allocation;
    this.outbox = outbox;
    var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(3000);
    factory.setReadTimeout(5000);
    this.notices = RestClient.builder().baseUrl(url).requestFactory(factory).build();
  }

  @Scheduled(fixedDelay = 30000)
  @Transactional
  public void deadlines() {
    for (var r : db.queryForList("""
        SELECT * FROM reservations WHERE status='CONFIRMED'
        AND start_at>CURRENT_TIMESTAMP AND start_at<=CURRENT_TIMESTAMP+INTERVAL 15 MINUTE
        """))
      outbox.notifyReservation(r, "PRE_REMINDER", "预约将在15分钟内开始，请到教室输入当日签到码");
    for (var r : db.queryForList("""
        SELECT * FROM reservations WHERE status='CONFIRMED'
        AND start_at<=CURRENT_TIMESTAMP-INTERVAL 10 MINUTE AND start_at>CURRENT_TIMESTAMP-INTERVAL 15 MINUTE
        """))
      outbox.notifyReservation(r, "LATE_REMINDER", "预约已开始10分钟，请尽快签到，超过15分钟将自动取消并记录违约");
    for (var r : db.queryForList("""
        SELECT * FROM reservations WHERE status='CONFIRMED'
        AND start_at<=CURRENT_TIMESTAMP-INTERVAL 15 MINUTE FOR UPDATE
        """)) {
      String id = (String) r.get("id");
      if (allocation.releaseNoShow(id)) {
        db.update("INSERT IGNORE INTO violation_records(id,reservation_id,user_id,reason) VALUES(?,?,?,'NO_SHOW')",
            Ids.uuid(), id, r.get("user_id"));
        outbox.notifyReservation(r, "NO_SHOW", "预约因开始15分钟后仍未签到而取消，座位已释放并记录一次违约");
        audit.record("SYSTEM", "NO_SHOW", "M1_RESERVATION", id, "到期未签到，记录一次违约");
      }
    }
  }

  @Scheduled(fixedDelay = 3000)
  public void deliver() {
    for (var task : outbox.pendingNotifications()) {
      String id = (String) task.get("id");
      String event = (String) task.get("event_key");
      Instant start = ((Timestamp) task.get("start_at")).toInstant();
      Instant now = policy.now();
      boolean confirmed = "CONFIRMED".equals(task.get("reservation_status"));
      if ((event.startsWith("PRE_REMINDER:") && (!confirmed || !now.isBefore(start)))
          || (event.startsWith("LATE_REMINDER:") && (!confirmed || !now.isBefore(start.plusSeconds(900))))) {
        outbox.skipNotification(id);
        continue;
      }
      try {
        notices.post().uri("/internal/v1/notifications")
            .header("X-Service-Key", identity.key())
            .body(Map.of("eventId", event, "userId", task.get("user_id"),
                "email", task.get("email"), "message", task.get("message")))
            .retrieve().toBodilessEntity();
        outbox.notificationSent(id);
      } catch (HttpClientErrorException.BadRequest | HttpClientErrorException.Conflict rejected) {
        // Replaying invalid content with the same event key cannot repair a 400 or 409.
        outbox.rejectedNotification(id);
      } catch (RestClientException e) {
        outbox.retryNotification(id, ((Number) task.get("attempts")).intValue() + 1, policy.now());
      }
    }
  }
}
