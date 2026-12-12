package cn.edu.fudan.campus.m1.resource;

import cn.edu.fudan.campus.common.Api;
import cn.edu.fudan.campus.common.Identity.Actor;
import cn.edu.fudan.campus.common.Ids;
import cn.edu.fudan.campus.m1.resource.ResourceAvailability.Window;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.constraints.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** M1 owns the only write path for seat allocations, whole-room claims and maintenance. */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
public class ResourceAllocation {
  private static final String APPLICATION = "M2_ROOM_APPLICATION";
  private static final String MAINTENANCE = "M3_MAINTENANCE";
  private final JdbcTemplate db;
  private final ResourceStore store;
  private final ResourceAvailability availability;
  private final BookingPolicy policy;
  private final ResourceAuditLog audit;
  private final ResourceOutbox outbox;
  private final ObjectMapper json;

  ResourceAllocation(JdbcTemplate db, ResourceStore store, ResourceAvailability availability,
      BookingPolicy policy, ResourceAuditLog audit, ResourceOutbox outbox, ObjectMapper json) {
    this.db = db;
    this.store = store;
    this.availability = availability;
    this.policy = policy;
    this.audit = audit;
    this.outbox = outbox;
    this.json = json;
  }

  public String reserveSeat(Actor actor, String seatId, Instant start, Instant end, String purpose) {
    // Seat membership is immutable. Locate the parent without taking a child lock first.
    String roomId = (String) store.seat(seatId, false).get("room_id");
    var room = store.lockRoom(roomId);
    var seat = store.seat(seatId, true);
    // A policy or time boundary can change while we wait for the room.
    policy.validate(start, end);
    var w = new Window(start, end);
    availability.requireSeat(actor, room, seat, w);
    String id = Ids.uuid();
    db.update("""
        INSERT INTO reservations(id,user_id,user_email,seat_id,room_id,start_at,end_at,status,purpose)
        VALUES(?,?,?,?,?,?,?,'CONFIRMED',?)
        """, id, actor.id(), actor.email(), seatId, roomId, w.from(), w.until(), purpose.trim());
    audit.record(actor.id(), "RESERVATION_CREATED", "M1_RESERVATION", id, "创建个人预约");
    return id;
  }

  public void cancelSeat(String actorId, String id) {
    var rows = db.queryForList(
        "SELECT * FROM reservations WHERE id=? AND user_id=? FOR UPDATE", id, actorId);
    if (rows.isEmpty()) throw Api.fail(404, "RESERVATION_NOT_FOUND", "预约不存在");
    var reservation = rows.getFirst();
    if (!"CONFIRMED".equals(reservation.get("status")))
      throw Api.fail(409, "RESERVATION_NOT_ACTIVE", "预约已经取消或不能再操作");
    Instant startAt = ((Timestamp) reservation.get("start_at")).toInstant();
    if (!policy.now().isBefore(startAt))
      throw Api.fail(409, "RESERVATION_STARTED", "预约开始后不能取消");
    db.update("UPDATE reservations SET status='CANCELLED',cancelled_at=CURRENT_TIMESTAMP(6) WHERE id=?", id);
    audit.record(actorId, "RESERVATION_CANCELLED", "M1_RESERVATION", id, "用户主动取消预约");
  }

  // The caller records the violation and notification in this same transaction.
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean releaseNoShow(String id) {
    return db.update("""
        UPDATE reservations SET status='NO_SHOW',cancelled_at=CURRENT_TIMESTAMP(6)
        WHERE id=? AND status='CONFIRMED' AND start_at<=CURRENT_TIMESTAMP-INTERVAL 15 MINUTE
        """, id) == 1;
  }

  // Keep field order stable: the persisted operation fingerprint includes the serialized payload.
  public record Effect(
      @NotBlank String operationId, @Min(1) long sourceVersion, @NotBlank String roomId,
      @Pattern(regexp = "ACTIVE|RELEASED") @NotNull String desiredState,
      Instant startAt, Instant endAt, Long expectedAvailabilityVersion,
      @NotBlank @Size(max = 500) String reason) {}

  public Map<String, Object> apply(String sourceType, String sourceId, Effect e)
      throws JsonProcessingException {
    if (!APPLICATION.equals(sourceType) && !MAINTENANCE.equals(sourceType))
      throw Api.fail(403, "SOURCE_FORBIDDEN", "来源类型不允许");
    Ids.uuid(sourceId);
    Ids.uuid(e.roomId());
    Ids.uuid(e.operationId());
    var room = store.lockRoom(e.roomId());
    String fingerprint = Ids.hash(sourceType + sourceId + json.writeValueAsString(e));
    var previous = db.queryForList("SELECT * FROM operations WHERE id=?", e.operationId());
    if (!previous.isEmpty()) return replay(sourceType, sourceId, fingerprint, previous.getFirst());

    var sources = db.queryForList(
        "SELECT * FROM resource_effects WHERE source_type=? AND source_id=? FOR UPDATE",
        sourceType, sourceId);
    String state = sources.isEmpty() ? e.desiredState() : nextState(sources.getFirst(), e);
    Instant start = e.startAt() == null ? policy.now() : e.startAt();
    if (e.endAt() != null && !e.endAt().isAfter(start))
      throw Api.fail(400, "INVALID_TIME", "结束时间必须晚于开始时间");
    if (APPLICATION.equals(sourceType) && "ACTIVE".equals(state)) {
      availability.requireWholeRoom(room, new Window(e.startAt(), e.endAt()),
          e.expectedAvailabilityVersion(), sourceId);
    }

    Timestamp end = e.endAt() == null ? null : Timestamp.from(e.endAt());
    if (sources.isEmpty()) {
      // A concurrent first write for the same source in another room must never overwrite it.
      db.update("""
          INSERT INTO resource_effects(source_type,source_id,source_version,room_id,state,start_at,end_at,reason)
          VALUES(?,?,?,?,?,?,?,?)
          """, sourceType, sourceId, e.sourceVersion(), e.roomId(), state, Timestamp.from(start), end, e.reason());
    } else {
      db.update("""
          UPDATE resource_effects SET source_version=?,state=?,start_at=?,end_at=?,reason=?
          WHERE source_type=? AND source_id=?
          """, e.sourceVersion(), state, Timestamp.from(start), end, e.reason(), sourceType, sourceId);
    }
    if (MAINTENANCE.equals(sourceType) && "ACTIVE".equals(state))
      cancelForMaintenance(e.roomId(), sourceId, start, e.endAt());
    store.bumpVersion(e.roomId());
    Map<String, Object> result = Map.of("operationId", e.operationId(), "status", "APPLIED",
        "sourceState", state, "currentSourceState", state, "roomId", e.roomId());
    db.update("INSERT INTO operations(id,fingerprint,result_json) VALUES(?,?,?)",
        e.operationId(), fingerprint, json.writeValueAsString(result));
    audit.record(sourceType, state, sourceType, sourceId, e.reason());
    return result;
  }

  private Map<String, Object> replay(String type, String id, String fingerprint, Map<String, Object> old)
      throws JsonProcessingException {
    if (!fingerprint.equals(old.get("fingerprint")))
      throw Api.fail(409, "IDEMPOTENCY_CONFLICT", "操作编号已经用于其他内容");
    Map<String, Object> result = json.readValue(
        (String) old.get("result_json"), new TypeReference<>() {});
    var current = db.queryForMap(
        "SELECT state,invalidated_by FROM resource_effects WHERE source_type=? AND source_id=?", type, id);
    result.put("currentSourceState", current.get("state"));
    result.put("invalidatedBy", current.get("invalidated_by"));
    return result;
  }

  private static String nextState(Map<String, Object> old, Effect e) {
    if (!e.roomId().equals(old.get("room_id")))
      throw Api.fail(409, "SOURCE_ROOM_CONFLICT", "来源不能更换教室");
    if (e.sourceVersion() <= ((Number) old.get("source_version")).longValue())
      throw Api.fail(409, "STALE_SOURCE_VERSION", "来源版本过期");
    if (!"CANCELLED".equals(old.get("state"))) return e.desiredState();
    if ("ACTIVE".equals(e.desiredState()))
      throw Api.fail(409, "SOURCE_TERMINAL", "该申请已因维修终止，必须重新申请");
    return "CANCELLED";
  }

  private void cancelForMaintenance(String roomId, String maintenance, Instant start, Instant end) {
    Instant now = policy.now();
    Instant from = start.isBefore(now) ? now : start;
    if (end != null && !end.isAfter(from)) return;
    String overlap = " AND end_at>?" + (end == null ? "" : " AND start_at<?");
    var args = new ArrayList<Object>(List.of(roomId, Timestamp.from(from)));
    if (end != null) args.add(Timestamp.from(end));
    var bookings = db.queryForList(
        "SELECT * FROM reservations WHERE room_id=? AND status IN ('CONFIRMED','CHECKED_IN')"
            + overlap + " FOR UPDATE", args.toArray());
    for (var booking : bookings) {
      String id = (String) booking.get("id");
      db.update("""
          UPDATE reservations SET status='CANCELLED_MAINTENANCE',cancelled_at=CURRENT_TIMESTAMP(6)
          WHERE id=?
          """, id);
      outbox.notifyReservation(booking, "MAINTENANCE_CANCELLED", "预约因教室紧急维修而取消，座位已释放且不记录违约");
      audit.maintenanceCancellation("M1_RESERVATION", id, maintenance);
    }
    var claims = db.queryForList(
        "SELECT * FROM resource_effects WHERE room_id=? AND source_type='M2_ROOM_APPLICATION'"
            + " AND state='ACTIVE'" + overlap + " FOR UPDATE", args.toArray());
    for (var claim : claims) {
      String id = (String) claim.get("source_id");
      db.update("""
          UPDATE resource_effects SET state='CANCELLED',invalidated_by=?
          WHERE source_type='M2_ROOM_APPLICATION' AND source_id=?
          """, maintenance, id);
      outbox.cancelApplication(roomId, maintenance, claim);
      audit.maintenanceCancellation(APPLICATION, id, maintenance);
    }
  }
}
