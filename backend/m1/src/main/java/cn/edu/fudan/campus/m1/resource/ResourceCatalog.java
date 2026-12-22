package cn.edu.fudan.campus.m1.resource;

import cn.edu.fudan.campus.common.Api;
import cn.edu.fudan.campus.common.Ids;
import jakarta.validation.constraints.*;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class ResourceCatalog {
  private final JdbcTemplate db;
  private final ResourceStore store;
  private final ResourceAuditLog audit;

  ResourceCatalog(JdbcTemplate db, ResourceStore store, ResourceAuditLog audit) {
    this.db = db;
    this.store = store;
    this.audit = audit;
  }

  public record RoomInput(
      @NotBlank @Size(max = 100) String name,
      @NotBlank @Size(max = 100) String building,
      @Size(max = 40) String departmentCode,
      @NotNull LocalTime openTime,
      @NotNull LocalTime closeTime,
      boolean active) {
    void checkHours() {
      if (!closeTime.isAfter(openTime))
        throw Api.fail(400, "INVALID_OPEN_HOURS", "关闭时间必须晚于开放时间");
    }
  }

  public record SeatInput(
      @NotBlank String roomId,
      @NotBlank @Size(max = 32) String code,
      @NotBlank @Pattern(regexp = "FIXED|RAIL|NONE") String powerType,
      boolean active) {}

  @Transactional(readOnly = true)
  public Map<String, Object> rooms() {
    var rows = db.queryForList("SELECT * FROM rooms ORDER BY name,id");
    return Map.of("items", rows, "total", rows.size());
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> seats(String roomId) {
    store.room(roomId);
    return db.queryForList("SELECT * FROM seats WHERE room_id=? ORDER BY code", roomId);
  }

  @Transactional(readOnly = true)
  public void requireRoom(String roomId) {
    store.room(roomId);
  }

  public Map<String, Object> createRoom(String actorId, RoomInput input) {
    input.checkHours();
    String id = Ids.uuid();
    db.update("""
        INSERT INTO rooms(id,name,building,department_code,open_time,close_time,active)
        VALUES(?,?,?,?,?,?,?)
        """, id, input.name().trim(), input.building().trim(), RoomRules.department(input.departmentCode()),
        input.openTime(), input.closeTime(), input.active());
    audit.record(actorId, "ROOM_CREATED", "ROOM", id, "登记教室");
    return store.room(id);
  }

  public Map<String, Object> updateRoom(String actorId, String id, RoomInput input) {
    var old = store.lockRoom(id);
    input.checkHours();
    String department = RoomRules.department(input.departmentCode());
    boolean departmentChanged = !Objects.equals(old.get("department_code"), department);
    Map<String, Object> proposed = Map.of("active", input.active(),
        "open_time", Time.valueOf(input.openTime()), "close_time", Time.valueOf(input.closeTime()));
    boolean changed = departmentChanged || proposed.entrySet().stream()
        .anyMatch(entry -> !entry.getValue().equals(old.get(entry.getKey())));
    if (changed) {
      boolean restrict = department != null && departmentChanged;
      var bookings = db.queryForList("""
          SELECT start_at,end_at FROM reservations WHERE room_id=?
          AND status IN ('CONFIRMED','CHECKED_IN') AND end_at>CURRENT_TIMESTAMP FOR UPDATE
          """, id);
      var occupancies = db.queryForList("""
          SELECT start_at,end_at FROM resource_effects WHERE room_id=?
          AND source_type='M2_ROOM_APPLICATION' AND state='ACTIVE' AND end_at>CURRENT_TIMESTAMP FOR UPDATE
          """, id);
      for (var booking : bookings) protectChange(proposed, booking, restrict);
      for (var occupancy : occupancies) protectChange(proposed, occupancy, restrict);
    }
    db.update("""
        UPDATE rooms SET name=?, building=?, department_code=?, open_time=?, close_time=?, active=?,
        availability_version=availability_version+? WHERE id=?
        """, input.name().trim(), input.building().trim(), department, input.openTime(),
        input.closeTime(), input.active(), changed ? 1 : 0, id);
    audit.record(actorId, "ROOM_UPDATED", "ROOM", id, "更新教室规则或启用状态");
    return store.room(id);
  }

  private static void protectChange(
      Map<String, Object> proposed, Map<String, Object> record, boolean restrict) {
    if (restrict || RoomRules.unavailable(proposed,
        ((Timestamp) record.get("start_at")).toInstant(), ((Timestamp) record.get("end_at")).toInstant()) != null)
      throw Api.fail(409, "ACTIVE_RESERVATIONS", "调整将影响有效预约或整室占用，请先处理相关业务");
  }

  public Map<String, Object> createSeat(String actorId, SeatInput input) {
    store.lockRoom(input.roomId());
    String id = Ids.uuid();
    db.update("INSERT INTO seats(id,room_id,code,power_type,active) VALUES(?,?,?,?,?)",
        id, input.roomId(), input.code().trim(), input.powerType(), input.active());
    store.bumpVersion(input.roomId());
    audit.record(actorId, "SEAT_CREATED", "SEAT", id, "登记座位");
    return store.seat(id, false);
  }

  public Map<String, Object> updateSeat(String actorId, String id, SeatInput input) {
    var old = store.seat(id, false);
    if (!Objects.equals(old.get("room_id"), input.roomId()))
      throw Api.fail(409, "SEAT_ROOM_IMMUTABLE", "不能直接移动座位所属教室，请新建座位并停用原座位");
    store.lockRoom(input.roomId());
    store.seat(id, true);
    if (!input.active()) {
      var bookings = db.queryForList("""
          SELECT id FROM reservations WHERE seat_id=? AND status IN ('CONFIRMED','CHECKED_IN')
          AND end_at>CURRENT_TIMESTAMP FOR UPDATE
          """, id);
      var occupancies = db.queryForList("""
          SELECT source_id FROM resource_effects WHERE room_id=? AND source_type='M2_ROOM_APPLICATION'
          AND state='ACTIVE' AND end_at>CURRENT_TIMESTAMP FOR UPDATE
          """, input.roomId());
      if (!bookings.isEmpty() || !occupancies.isEmpty())
        throw Api.fail(409, "ACTIVE_RESERVATIONS", "存在有效预约或整室占用，不能停用座位");
    }
    db.update("UPDATE seats SET code=?,power_type=?,active=? WHERE id=?",
        input.code().trim(), input.powerType(), input.active(), id);
    store.bumpVersion(input.roomId());
    audit.record(actorId, "SEAT_UPDATED", "SEAT", id, "更新座位或启用状态");
    return store.seat(id, false);
  }
}
