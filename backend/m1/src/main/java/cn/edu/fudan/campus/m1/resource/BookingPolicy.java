package cn.edu.fudan.campus.m1.resource;

import cn.edu.fudan.campus.common.Api;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BookingPolicy {
  public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  private final JdbcTemplate db;
  private final Clock clock;
  private final ResourceAuditLog audit;

  public BookingPolicy(JdbcTemplate db, Clock clock, ResourceAuditLog audit) {
    this.db = db;
    this.clock = clock;
    this.audit = audit;
  }

  public record Settings(
      @Min(1) @Max(12) int maxDurationHours,
      @Min(1) @Max(30) int maxAdvanceDays,
      @Min(1) long version) {}

  public Instant now() {
    return clock.instant();
  }

  public Settings current() {
    return db.queryForObject("SELECT * FROM reservation_settings WHERE id=1",
        (row, n) -> new Settings(row.getInt("max_duration_hours"),
            row.getInt("max_advance_days"), row.getLong("version")));
  }

  @Transactional
  public Settings update(String actorId, Settings input) {
    int changed = db.update("""
        UPDATE reservation_settings SET max_duration_hours=?, max_advance_days=?, version=version+1
        WHERE id=1 AND version=?
        """, input.maxDurationHours(), input.maxAdvanceDays(), input.version());
    if (changed != 1) throw Api.fail(409, "POLICY_VERSION_CONFLICT", "预约配置已变化，请刷新后重试");
    audit.record(actorId, "POLICY_UPDATED", "POLICY", "1",
        "单次上限=" + input.maxDurationHours() + "小时，预约窗口=" + input.maxAdvanceDays() + "天");
    return current();
  }

  void validate(Instant start, Instant end) {
    validate(start, end, true, current(), now());
  }

  static boolean wholeHour(Instant time) {
    return time != null && time.getNano() == 0 && time.getEpochSecond() % 3600 == 0;
  }

  static void validate(Instant start, Instant end, boolean advance, Settings settings, Instant now) {
    if (!wholeHour(start) || !wholeHour(end))
      throw Api.fail(400, "WHOLE_HOUR_REQUIRED", "预约时间必须为整点");
    var duration = Duration.between(start, end);
    if (duration.isNegative() || duration.isZero()
        || duration.compareTo(Duration.ofHours(settings.maxDurationHours())) > 0)
      throw Api.fail(400, "INVALID_DURATION", "预约时长必须为1至" + settings.maxDurationHours() + "小时");
    if (advance && !start.isAfter(now))
      throw Api.fail(409, "START_IN_PAST", "预约开始时间必须晚于当前时间");
    if (advance && start.isAfter(now.plus(Duration.ofDays(settings.maxAdvanceDays()))))
      throw Api.fail(409, "START_TOO_LATE", "只能预约未来" + settings.maxAdvanceDays() + "天内的时段");
  }

  public static boolean checkInOpen(Instant now, Instant start) {
    return !now.isBefore(start) && now.isBefore(start.plus(Duration.ofMinutes(15)));
  }
}
