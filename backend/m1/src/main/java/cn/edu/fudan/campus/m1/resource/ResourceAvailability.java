package cn.edu.fudan.campus.m1.resource;

import cn.edu.fudan.campus.common.Api;
import cn.edu.fudan.campus.common.Identity.Actor;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Point queries include the start instant. Period queries use half-open intervals. */
@Service
public class ResourceAvailability {
  private final JdbcTemplate db;
  private final ResourceStore store;
  private final BookingPolicy policy;

  ResourceAvailability(JdbcTemplate db, ResourceStore store, BookingPolicy policy) {
    this.db = db;
    this.store = store;
    this.policy = policy;
  }

  record Window(Instant start, Instant end) {
    Timestamp from() { return Timestamp.from(start); }
    Timestamp until() { return Timestamp.from(end); }

    // Parameters in all overlap predicates are [end, start].
    private String startsBeforeEnd() {
      return start.equals(end) ? "start_at<=?" : "start_at<?";
    }

    String reservationOverlap() {
      return "r.status IN ('CONFIRMED','CHECKED_IN') AND r." + startsBeforeEnd() + " AND r.end_at>?";
    }

    String effectOverlap() {
      return "state='ACTIVE' AND " + startsBeforeEnd() + " AND (end_at IS NULL OR end_at>?)";
    }
  }

  private Window queryWindow(Instant start, Instant end) {
    if ((start == null) != (end == null))
      throw Api.fail(400, "TIME_RANGE_REQUIRED", "开始和结束时间必须同时提供");
    if (start == null) {
      var now = policy.now();
      return new Window(now, now);
    }
    policy.validate(start, end);
    return new Window(start, end);
  }

  private static boolean filterPower(String power) {
    if (power == null || power.isBlank()) return false;
    if (!Set.of("FIXED", "RAIL", "NONE").contains(power))
      throw Api.fail(400, "INVALID_POWER_TYPE", "插座类型不正确");
    return true;
  }

  private List<Map<String, Object>> effects(String roomId, Window w) {
    return db.queryForList(
        "SELECT source_type,source_id,reason,start_at,end_at FROM resource_effects WHERE room_id=? AND "
            + w.effectOverlap(), roomId, w.until(), w.from());
  }

  private static String reason(Map<String, Object> room, Window w, List<Map<String, Object>> limits) {
    String reason = RoomRules.unavailable(room, w.start(), w.end());
    if (reason != null || limits.isEmpty()) return reason;
    return limits.stream().anyMatch(e -> "M3_MAINTENANCE".equals(e.get("source_type")))
        ? "MAINTENANCE" : "ROOM_APPLICATION";
  }

  private static String occupied(Window w) {
    return "EXISTS(SELECT 1 FROM reservations r WHERE r.seat_id=s.id AND " + w.reservationOverlap() + ")";
  }

  @Transactional(readOnly = true)
  public Map<String, Object> rooms(Actor actor, String building, String power, Instant start, Instant end) {
    Window w = queryWindow(start, end);
    boolean filtered = filterPower(power);
    var sql = new StringBuilder("""
        SELECT r.* FROM rooms r
        WHERE r.active=TRUE AND (r.department_code IS NULL OR r.department_code=? OR ?)
        """);
    List<Object> args = new ArrayList<>(Arrays.asList(
        actor.departmentCode(), actor.permissions().contains("resources:manage")));
    if (building != null && !building.isBlank()) {
      sql.append(" AND r.building=?");
      args.add(building.trim());
    }
    if (filtered) {
      sql.append(" AND EXISTS(SELECT 1 FROM seats s WHERE s.room_id=r.id AND s.active=TRUE AND s.power_type=?)");
      args.add(power);
    }
    var items = db.queryForList(sql + " ORDER BY r.name,r.id", args.toArray());
    for (var room : items) {
      String id = (String) room.get("id");
      var limits = effects(id, w);
      String reason = reason(room, w, limits);
      var params = new ArrayList<>(List.<Object>of(w.until(), w.from(), id));
      if (filtered) params.add(power);
      var counts = db.queryForMap(
          "SELECT COUNT(*) AS capacity, COUNT(CASE WHEN NOT " + occupied(w) + " THEN 1 END) AS free_count"
              + " FROM seats s WHERE s.room_id=? AND s.active=TRUE" + (filtered ? " AND s.power_type=?" : ""),
          params.toArray());
      int available = ((Number) counts.get("free_count")).intValue();
      if (reason == null && available == 0) reason = "NO_AVAILABLE_SEATS";
      room.put("seatCount", ((Number) counts.get("capacity")).intValue());
      room.put("availableSeats", reason == null ? available : 0);
      room.put("available", reason == null);
      room.put("availabilityReason", reason == null ? "AVAILABLE" : reason);
      room.put("effects", limits);
    }
    return Map.of("items", items, "total", items.size(), "page", 1, "pageSize", Math.max(1, items.size()));
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> seats(Actor actor, String id, Instant start, Instant end, String power) {
    var room = store.room(id);
    RoomRules.access(room, actor);
    Window w = queryWindow(start, end);
    boolean filtered = filterPower(power);
    String roomReason = reason(room, w, effects(id, w));
    var args = new ArrayList<>(List.<Object>of(w.until(), w.from(), id));
    if (filtered) args.add(power);
    var rows = db.queryForList(
        "SELECT s.id,s.code,s.power_type AS powerType," + occupied(w)
            + " AS occupied FROM seats s WHERE s.room_id=? AND s.active=TRUE"
            + (filtered ? " AND s.power_type=?" : "") + " ORDER BY s.code", args.toArray());
    for (var seat : rows) {
      Object value = seat.remove("occupied");
      boolean occupied = Boolean.TRUE.equals(value) || (value instanceof Number n && n.intValue() != 0);
      String reason = roomReason != null ? roomReason : occupied ? "RESERVATION_CONFLICT" : null;
      seat.put("available", reason == null);
      seat.put("unavailableReason", reason == null ? "AVAILABLE" : reason);
    }
    return rows;
  }

  /** Current room restrictions only. A free room here does not guarantee a free seat. */
  @Transactional(readOnly = true)
  public Map<String, Object> current(Actor actor, String id) {
    var room = store.room(id);
    RoomRules.access(room, actor);
    var w = queryWindow(null, null);
    var limits = effects(id, w);
    String reason = reason(room, w, limits);
    return Map.of("roomId", id, "availabilityVersion", room.get("availability_version"),
        "available", reason == null, "availabilityReason", reason == null ? "AVAILABLE" : reason,
        "effects", limits);
  }

  // Write-side checks are always called while holding the parent room lock.
  void requireSeat(Actor actor, Map<String, Object> room, Map<String, Object> seat, Window w) {
    if (!Boolean.TRUE.equals(seat.get("active"))) throw Api.fail(409, "RESOURCE_INACTIVE", "座位已停用");
    RoomRules.access(room, actor);
    RoomRules.requireOpen(room, w.start(), w.end());
    if (!effects((String) room.get("id"), w).isEmpty())
      throw Api.fail(409, "ROOM_UNAVAILABLE", "教室在该时段受整室占用或维修限制，不能预约");
    if (!db.queryForList("SELECT r.id FROM reservations r WHERE r.seat_id=? AND " + w.reservationOverlap(),
        seat.get("id"), w.until(), w.from()).isEmpty())
      throw Api.fail(409, "RESERVATION_CONFLICT", "该座位在所选时段已被预约");
  }

  void requireWholeRoom(Map<String, Object> room, Window w, Long expectedVersion, String sourceId) {
    if (!BookingPolicy.wholeHour(w.start()) || !BookingPolicy.wholeHour(w.end()))
      throw Api.fail(400, "TIME_RANGE_REQUIRED", "整教室占用必须提供整点时段");
    if (!w.end().isAfter(policy.now())) throw Api.fail(409, "APPLICATION_ENDED", "使用时段已经结束");
    RoomRules.requireOpen(room, w.start(), w.end());
    if (expectedVersion == null || expectedVersion != ((Number) room.get("availability_version")).longValue())
      throw Api.fail(409, "RESOURCE_VERSION_CONFLICT", "教室资源版本已变化，请重新提交申请");
    // Personal bookings do not advance the room version.
    if (!db.queryForList("SELECT r.id FROM reservations r WHERE r.room_id=? AND "
        + w.reservationOverlap() + " FOR UPDATE", room.get("id"), w.until(), w.from()).isEmpty())
      throw Api.fail(409, "PERSONAL_RESERVATION_CONFLICT", "该时段已有个人座位预约，不能批准整教室申请");
    if (!db.queryForList("SELECT source_id FROM resource_effects WHERE room_id=?"
        + " AND NOT(source_type='M2_ROOM_APPLICATION' AND source_id=?) AND " + w.effectOverlap()
        + " FOR UPDATE", room.get("id"), sourceId, w.until(), w.from()).isEmpty())
      throw Api.fail(409, "ROOM_EFFECT_CONFLICT", "该时段已有整教室占用或维修限制");
  }
}
