package cn.edu.fudan.campus.m3;

import cn.edu.fudan.campus.common.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

@Component
public class DeliveryWorker {
  private final JdbcTemplate db;
  private final Orders orders;
  private final Identity identity;
  private final RestClient client;

  public DeliveryWorker(
      JdbcTemplate db,
      Orders orders,
      Identity identity,
      @Value("${campus.resource-url}") String url) {
    this.db = db;
    this.orders = orders;
    this.identity = identity;
    client =
        RestClient.builder()
            .baseUrl(url)
            .requestFactory(
                new org.springframework.http.client.SimpleClientHttpRequestFactory() {
                  {
                    setConnectTimeout(3000);
                    setReadTimeout(5000);
                  }
                })
            .build();
  }

  private record Receipt(String operationId, String roomId, String status, String currentSourceState) {}
  private record Response(Receipt data) {}

  @Scheduled(fixedDelay = 2000)
  public void resources() {
    for (var task :
        db.queryForList(
            "SELECT * FROM sync_tasks WHERE status='PENDING' AND next_attempt<=CURRENT_TIMESTAMP"
                + " ORDER BY created_at LIMIT 20")) {
      String id = (String) task.get("id");
      try {
        var response = client
            .put()
            .uri("/internal/v1/resource-effects/M3_MAINTENANCE/" + task.get("order_id"))
            .header("X-Service-Key", identity.key())
            .header("X-Request-Id", (String) task.get("request_id"))
            .body(
                Map.of(
                    "operationId",
                    id,
                    "sourceVersion",
                    task.get("source_version"),
                    "roomId",
                    task.get("room_id"),
                    "desiredState",
                    task.get("desired_state"),
                    "reason",
                    "维修工单 " + task.get("order_id")))
            .retrieve()
            .toEntity(Response.class);
        var body = response.getBody();
        var receipt = response.getStatusCode().is2xxSuccessful() && body != null ? body.data() : null;
        if (receipt == null || receipt.currentSourceState() == null || !"APPLIED".equals(receipt.status())
            || !id.equals(receipt.operationId()) || !task.get("room_id").equals(receipt.roomId())) {
          failure(task, false, "资源回执无效，将继续重试");
          continue;
        }
        // A replay can return a historical success after the source has changed.
        if (!task.get("desired_state").equals(receipt.currentSourceState())) {
          failure(task, true, "资源当前状态与工单不符，请核查");
          continue;
        }
        orders.applied(id);
      } catch (HttpClientErrorException e) {
        boolean terminal = !Set.of(401, 403, 408, 429).contains(e.getStatusCode().value());
        failure(task, terminal, terminal ? "资源服务拒绝，请人工检查" : "资源服务暂未接受请求，将继续重试");
      } catch (RuntimeException e) {
        failure(task, false, "同步暂未完成，将继续重试");
      }
    }
  }

  private void failure(Map<String, Object> task, boolean terminal, String message) {
    int attempts = ((Number) task.get("attempts")).intValue();
    db.update("""
        UPDATE sync_tasks SET attempts=attempts+1,status=?,last_error=?,next_attempt=?
        WHERE id=? AND status='PENDING' AND attempts=?
        """, terminal ? "FAILED" : "PENDING", message,
        Timestamp.from(Instant.now().plusSeconds(Math.min(60, (attempts + 1L) * 5))),
        task.get("id"), attempts);
  }
}
