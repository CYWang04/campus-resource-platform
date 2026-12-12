package cn.edu.fudan.campus.m1;

import cn.edu.fudan.campus.common.Identity;
import cn.edu.fudan.campus.m1.resource.ResourceOutbox;
import java.time.Clock;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class ResourceCancellationWorker {
  private final ResourceOutbox outbox;
  private final Identity identity;
  private final Clock clock;
  private final RestClient applications;

  public ResourceCancellationWorker(ResourceOutbox outbox, Identity identity, Clock clock,
      @Value("${campus.identity-url}") String url) {
    this.outbox = outbox;
    this.identity = identity;
    this.clock = clock;
    var factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(3000);
    factory.setReadTimeout(5000);
    applications = RestClient.builder().baseUrl(url).requestFactory(factory).build();
  }

  @Scheduled(fixedDelay = 2000)
  public void deliver() {
    for (var task : outbox.pendingCancellations()) {
      String id = (String) task.get("id");
      try {
        applications.post().uri("/internal/v1/room-applications/{id}/maintenance-cancellations",
                task.get("application_id"))
            .header("X-Service-Key", identity.key())
            .header("X-Request-Id", (String) task.get("request_id"))
            .body(Map.of("eventId", id, "roomId", task.get("room_id"),
                "sourceVersion", task.get("source_version"), "maintenanceSourceId", task.get("maintenance_source_id")))
            .retrieve().toBodilessEntity();
        outbox.cancellationSent(id);
      } catch (RestClientException e) {
        outbox.retryCancellation(id, ((Number) task.get("attempts")).intValue() + 1, clock.instant());
      }
    }
  }
}
