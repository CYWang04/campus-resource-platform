package cn.edu.fudan.campus.common;

import jakarta.validation.constraints.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

/** Only allowlisted identifiers and status values cross the audit boundary. */
public final class AuditTrail {
  private AuditTrail() {}

  public record Event(String service, Instant at, String kind, String entityId, String action,
      String actorId, String requestId, String reference, String status) {
    public static Event from(ResultSet row, String service, String kind) throws SQLException {
      return new Event(service, row.getTimestamp("created_at").toInstant(), kind,
          row.getString("entity_id"), row.getString("action"), row.getString("actor_id"),
          row.getString("request_id"), row.getString("reference_id"), row.getString("state_value"));
    }
  }

  public record Applications(@NotEmpty @Size(max=50) List<@NotBlank @Size(max=36) String> ids) {}
  public record Delivery(@Size(max=36) String orderId,
      @NotNull @Size(max=100) List<@NotBlank @Size(max=100) String> eventKeys) {}
  public record Segment(List<Event> events, List<String> missingIds, boolean truncated) {}
  public record Report(List<Event> events, Map<String,String> sources, List<String> missingIds,
      boolean truncated) {}

  public static String placeholders(Collection<?> ids) {
    return String.join(",", Collections.nCopies(ids.size(), "?"));
  }

  public static Segment segment(List<Event> events, List<String> missing) {
    return new Segment(events.stream().limit(500).toList(), missing, events.size() > 500);
  }
}
