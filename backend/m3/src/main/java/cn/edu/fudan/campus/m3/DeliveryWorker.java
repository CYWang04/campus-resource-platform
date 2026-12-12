package cn.edu.fudan.campus.m3;

import cn.edu.fudan.campus.common.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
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

  @Scheduled(fixedDelay = 2000)
  public void resources() {
    for (var task :
        db.queryForList(
            "SELECT * FROM sync_tasks WHERE status='PENDING' AND next_attempt<=CURRENT_TIMESTAMP"
                + " ORDER BY created_at LIMIT 20")) {
      String id = (String) task.get("id");
      try {
        client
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
            .toBodilessEntity();
        orders.applied(id);
      } catch (Exception e) {
        int attempts = ((Number) task.get("attempts")).intValue() + 1;
        boolean terminal = e instanceof org.springframework.web.client.HttpClientErrorException;
        db.update(
            "UPDATE sync_tasks SET attempts=?,status=?,last_error=?,next_attempt=? WHERE id=? AND"
                + " status='PENDING'",
            attempts,
            terminal ? "FAILED" : "PENDING",
            terminal ? "资源服务拒绝，请人工检查" : "依赖暂不可用，将继续重试",
            Timestamp.from(Instant.now().plusSeconds(Math.min(60, attempts * 5L))),
            id);
      }
    }
  }
}
