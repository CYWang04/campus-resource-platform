package cn.edu.fudan.campus.m1.resource;

import static org.junit.jupiter.api.Assertions.*;

import cn.edu.fudan.campus.common.Api;
import cn.edu.fudan.campus.common.Identity.Actor;
import cn.edu.fudan.campus.common.Ids;
import cn.edu.fudan.campus.m1.resource.ResourceAllocation.Effect;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/** Boot only the resource package, without controllers, HTTP clients or scheduled jobs. */
@SpringJUnitConfig(ResourceLayerTest.Config.class)
class ResourceLayerTest {
  private static final String ROOM = "10000000-0000-0000-0000-000000000001";
  private static final String SEAT = "11000000-0000-0000-0000-000000000001";
  private static final String M2 = "M2_ROOM_APPLICATION";
  private static final String M3 = "M3_MAINTENANCE";
  private static final Actor STUDENT = new Actor(Ids.uuid(), "student", "Student",
      "student@campus.test", "CS", List.of("resources:read", "reservations:create"));
  // 08:00 in Shanghai, with all test bookings also in the database clock's future.
  private static final Instant NOW = LocalDate.now(ZoneOffset.UTC).plusDays(1)
      .atStartOfDay(ZoneOffset.UTC).toInstant();
  private static final Instant NINE = NOW.plusSeconds(3600);
  private static final Instant TEN = NINE.plusSeconds(3600);
  private static final Instant ELEVEN = TEN.plusSeconds(3600);

  @Configuration
  @ComponentScan(basePackageClasses = ResourceAllocation.class)
  @EnableTransactionManagement
  static class Config {
    @Bean DataSource dataSource() {
      return new DriverManagerDataSource(
          "jdbc:h2:mem:resource_layer;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
          "sa", "");
    }

    @Bean JdbcTemplate jdbc(DataSource ds) { return new JdbcTemplate(ds); }
    @Bean DataSourceTransactionManager transactions(DataSource ds) {
      return new DataSourceTransactionManager(ds);
    }

    @Bean Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    @Bean ObjectMapper mapper() {
      return new ObjectMapper().registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }
  }

  @Autowired JdbcTemplate db;
  @Autowired ResourceAllocation allocation;
  @Autowired ResourceAvailability availability;
  @Autowired ResourceCatalog catalog;
  @Autowired ResourceHistory history;

  @BeforeEach
  void migrate() throws Exception {
    db.execute("DROP ALL OBJECTS");
    var scripts = new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*.sql");
    Arrays.sort(scripts, Comparator.comparingInt(r ->
        Integer.parseInt(r.getFilename().split("__")[0].substring(1))));
    for (Resource script : scripts) {
      // H2 treats a JDBC String assigned to JSON as a quoted scalar and requires separate ADDs.
      String sql = script.getContentAsString(StandardCharsets.UTF_8)
          .replace(" JSON NOT NULL", " VARCHAR(16000) NOT NULL").replace(" AFTER start_at", "");
      for (String statement : sql.split(";")) {
        statement = statement.trim();
        if (statement.isEmpty()) continue;
        if (statement.startsWith("ALTER TABLE")) {
          String table = statement.split("\\s+")[2];
          statement = statement.replaceAll(",\\s*ADD COLUMN", ";ALTER TABLE " + table + " ADD COLUMN");
        }
        for (String part : statement.split(";")) db.execute(part);
      }
    }
  }

  private static void rejects(String code, Executable operation) {
    assertEquals(code, assertThrows(Api.Failure.class, operation).code);
  }

  private String book() {
    return allocation.reserveSeat(STUDENT, SEAT, NINE, TEN, "复习");
  }

  private long version() {
    return ((Number) availability.current(STUDENT, ROOM).get("availabilityVersion")).longValue();
  }

  private static Effect claim(long version, Instant start, Instant end) {
    return new Effect(Ids.uuid(), 1, ROOM, "ACTIVE", start, end, version, "申请");
  }

  private static Effect repair(Instant start, Instant end) {
    return new Effect(Ids.uuid(), 1, ROOM, "ACTIVE", start, end, null, "维修");
  }

  private static Effect release() {
    return new Effect(Ids.uuid(), 2, ROOM, "RELEASED", null, null, null, "解除");
  }

  private int count(String table) {
    return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  private String status(String id) {
    return db.queryForObject("SELECT status FROM reservations WHERE id=?", String.class, id);
  }

  @Test
  void filteredCountsMatchSeatsAndAdjacentHoursStayFree() {
    var id = book();
    var items = (List<?>) availability.rooms(STUDENT, "第三教学楼", "FIXED", NINE, TEN).get("items");
    assertEquals(1, items.size());
    var room = (Map<?, ?>) items.getFirst();
    assertEquals(1, room.get("seatCount"));
    assertEquals(0, room.get("availableSeats"));
    assertEquals("NO_AVAILABLE_SEATS", room.get("availabilityReason"));
    assertEquals("RESERVATION_CONFLICT", availability.seats(STUDENT, ROOM, NINE, TEN, "FIXED")
        .getFirst().get("unavailableReason"));
    assertEquals(true, availability.seats(STUDENT, ROOM, NINE, TEN, "RAIL").getFirst().get("available"));
    assertEquals(true, availability.current(STUDENT, ROOM).get("available"));
    rejects("RESERVATION_CONFLICT", this::book);
    allocation.reserveSeat(STUDENT, SEAT, TEN, ELEVEN, "相邻");
    rejects("RESERVATION_NOT_FOUND", () -> allocation.cancelSeat(Ids.uuid(), id));
    allocation.cancelSeat(STUDENT.id(), id);
    assertEquals(true, availability.seats(STUDENT, ROOM, NINE, TEN, "FIXED").getFirst().get("available"));
    assertEquals(0, version());
  }

  @Test
  void departmentAndInactiveRulesHoldForDirectWritesToo() {
    db.update("UPDATE rooms SET department_code='MATH' WHERE id=?", ROOM);
    assertEquals(0, availability.rooms(STUDENT, null, "FIXED", NINE, TEN).get("total"));
    rejects("DEPARTMENT_FORBIDDEN", () -> availability.current(STUDENT, ROOM));
    rejects("DEPARTMENT_FORBIDDEN", this::book);
    db.update("UPDATE rooms SET department_code=NULL WHERE id=?", ROOM);
    db.update("UPDATE seats SET active=FALSE WHERE id=?", SEAT);
    rejects("RESOURCE_INACTIVE", this::book);
    assertEquals(0, count("reservations"));
  }

  @Test
  void cosmeticRoomEditsKeepTheVersionAndRulesChangeItOnce() {
    var renamed = new ResourceCatalog.RoomInput("新名称", "第三教学楼", " ",
        LocalTime.of(7, 0), LocalTime.of(23, 0), true);
    catalog.updateRoom("manager", ROOM, renamed);
    assertEquals(0, version());
    var restricted = new ResourceCatalog.RoomInput("新名称", "第三教学楼", "CS",
        LocalTime.of(10, 0), LocalTime.of(23, 0), true);
    catalog.updateRoom("manager", ROOM, restricted);
    assertEquals(1, version());
    rejects("OUTSIDE_OPEN_HOURS", this::book);
    assertEquals("OUTSIDE_OPEN_HOURS", availability.seats(STUDENT, ROOM, NINE, TEN, "FIXED")
        .getFirst().get("unavailableReason"));
  }

  @Test
  void releaseBeforeActivationRejectsOlderRequestsAndRoomChanges() throws Exception {
    String source = Ids.uuid();
    allocation.apply(M3, source, release());
    rejects("STALE_SOURCE_VERSION", () -> allocation.apply(M3, source, repair(null, null)));
    var move = new Effect(Ids.uuid(), 3, "10000000-0000-0000-0000-000000000002",
        "ACTIVE", null, null, null, "换教室");
    rejects("SOURCE_ROOM_CONFLICT", () -> allocation.apply(M3, source, move));
    rejects("SOURCE_FORBIDDEN", () -> allocation.apply("UNSUPPORTED", source, repair(null, null)));
    assertEquals(1, count("operations"));
    assertEquals(1, version());
    book();
  }

  @Test
  void currentIncludesTheExactStartAndExcludesTheExactEnd() throws Exception {
    allocation.apply(M3, Ids.uuid(), repair(NOW.minusSeconds(3600), NOW));
    assertEquals(true, availability.current(STUDENT, ROOM).get("available"));
    allocation.apply(M3, Ids.uuid(), repair(NOW, NINE));
    assertEquals("MAINTENANCE", availability.current(STUDENT, ROOM).get("availabilityReason"));
    book();
  }

  @Test
  void approvalRechecksPersonalBookingsEvenWithACurrentVersion() throws Exception {
    var request = claim(version(), NINE, TEN);
    String id = book();
    String application = Ids.uuid();
    rejects("PERSONAL_RESERVATION_CONFLICT", () -> allocation.apply(M2, application, request));
    assertEquals(0, count("operations"));
    allocation.cancelSeat(STUDENT.id(), id);
    allocation.apply(M2, application, request);
    rejects("ROOM_UNAVAILABLE", this::book);
    rejects("ROOM_EFFECT_CONFLICT", () -> allocation.apply(M2, Ids.uuid(), claim(version(), NINE, TEN)));
    assertEquals("ROOM_APPLICATION", availability.seats(STUDENT, ROOM, NINE, TEN, null)
        .getFirst().get("unavailableReason"));
    allocation.apply(M2, application, release());
    book();
  }

  @Test
  void catalogChangesProtectBookingsAndInvalidateOldApprovals() {
    String id = book();
    var seat = new ResourceCatalog.SeatInput(ROOM, "H3101-01", "FIXED", false);
    var room = new ResourceCatalog.RoomInput("H3101", "第三教学楼", null,
        LocalTime.of(10, 0), LocalTime.of(23, 0), true);
    rejects("ACTIVE_RESERVATIONS", () -> catalog.updateSeat("manager", SEAT, seat));
    rejects("ACTIVE_RESERVATIONS", () -> catalog.updateRoom("manager", ROOM, room));
    assertEquals(0, version());
    allocation.cancelSeat(STUDENT.id(), id);
    catalog.updateSeat("manager", SEAT, seat);
    assertEquals(1, version());
    rejects("RESOURCE_VERSION_CONFLICT", () -> allocation.apply(M2, Ids.uuid(), claim(0, NINE, TEN)));
  }

  @Test
  void effectReplayUsesCurrentStateDespiteAnOlderExpectedRoomVersion() throws Exception {
    String application = Ids.uuid();
    String maintenance = Ids.uuid();
    var request = claim(version(), NINE, TEN);
    allocation.apply(M2, application, request);
    allocation.apply(M3, maintenance, repair(null, null));
    var result = allocation.apply(M2, application, request);
    assertEquals("ACTIVE", result.get("sourceState"));
    assertEquals("CANCELLED", result.get("currentSourceState"));
    assertEquals(maintenance, result.get("invalidatedBy"));
    assertEquals(2, version());
    assertEquals(2, count("operations"));
    assertEquals(1, count("resource_cancellation_tasks"));
    rejects("SOURCE_TERMINAL", () -> allocation.apply(M2, application,
        new Effect(Ids.uuid(), 2, ROOM, "ACTIVE", NINE, TEN, version(), "再次占用")));
    assertEquals("CANCELLED", allocation.apply(M2, application, release()).get("currentSourceState"));
    allocation.apply(M3, maintenance, release());
    assertEquals("CANCELLED", allocation.apply(M2, application, request).get("currentSourceState"));
    book();
  }

  @Test
  void historyLinksOnlyAffectedEntitiesAndSurvivesRelease() throws Exception {
    String application = Ids.uuid(), work = Ids.uuid(), seat = book();
    allocation.apply(M2, application, claim(version(), TEN, ELEVEN));
    allocation.apply(M3, work, repair(null,null));
    allocation.apply(M3, work, release());
    var result = history.lookup(ResourceHistory.Kind.WORK_ORDER,work);
    assertEquals(List.of(application),result.applications());
    assertEquals(2,result.events().stream()
        .filter(e->"MAINTENANCE_CANCELLED".equals(e.action()) && work.equals(e.reference())).count());
    var personal = history.lookup(ResourceHistory.Kind.RESERVATION,seat);
    assertEquals(work,personal.orderId());
    assertTrue(personal.applications().isEmpty());
    assertFalse(personal.events().stream().anyMatch(e->application.equals(e.entityId())));
    var whole = history.lookup(ResourceHistory.Kind.APPLICATION,application);
    assertEquals(work,whole.orderId());
    assertTrue(whole.events().stream().anyMatch(e->"CALLBACK".equals(e.kind())));
    assertTrue(history.lookup(ResourceHistory.Kind.WORK_ORDER,Ids.uuid()).events().isEmpty());
  }

  @Test
  void duplicateMaintenanceOnlyCancelsOnceAndOnlyItsOwnReleaseTakesEffect() throws Exception {
    String first = Ids.uuid(), second = Ids.uuid();
    String id = book();
    var request = repair(null, null);
    allocation.apply(M3, first, request);
    allocation.apply(M3, first, request);
    allocation.apply(M3, second, repair(null, null));
    assertEquals("CANCELLED_MAINTENANCE", status(id));
    assertEquals(1, count("reservation_notification_tasks"));
    assertEquals(0, count("violation_records"));
    assertEquals(2, version());
    rejects("IDEMPOTENCY_CONFLICT", () -> allocation.apply(M3, second, request));
    allocation.apply(M3, first, release());
    rejects("STALE_SOURCE_VERSION", () -> allocation.apply(M3, first, repair(null, null)));
    rejects("ROOM_UNAVAILABLE", this::book);
    assertEquals("MAINTENANCE", availability.current(STUDENT, ROOM).get("availabilityReason"));
    allocation.apply(M3, second, release());
    assertEquals(true, availability.current(STUDENT, ROOM).get("available"));
    assertEquals("CANCELLED_MAINTENANCE", status(id));
  }

  @Test
  void finiteMaintenanceCancelsCheckedInButSkipsAdjacentBookings() throws Exception {
    String first = book();
    db.update("UPDATE reservations SET status='CHECKED_IN' WHERE id=?", first);
    String second = allocation.reserveSeat(STUDENT, SEAT, TEN, ELEVEN, "相邻");
    allocation.apply(M3, Ids.uuid(), repair(NINE, TEN));
    assertEquals("CANCELLED_MAINTENANCE", status(first));
    assertEquals("CONFIRMED", status(second));
    assertEquals(1, count("reservation_notification_tasks"));
    assertEquals(0, count("violation_records"));
  }

  @Test
  void operationFailureRollsBackBothCancellationsAndTheirOutboxes() throws Exception {
    String id = book();
    String application = Ids.uuid();
    allocation.apply(M2, application, claim(version(), TEN, ELEVEN));
    int events = count("resource_audit_events");
    var request = repair(null, null);
    // Reject only the final operation insert, after cancellations, tasks and version updates.
    db.execute("ALTER TABLE operations ADD CONSTRAINT fail_insert CHECK (id <> '" + request.operationId() + "')");
    assertThrows(DataIntegrityViolationException.class, () -> allocation.apply(M3, Ids.uuid(), request));
    assertEquals("CONFIRMED", status(id));
    assertEquals("ACTIVE", db.queryForObject(
        "SELECT state FROM resource_effects WHERE source_id=?", String.class, application));
    assertEquals(1, version());
    assertEquals(1, count("resource_effects"));
    assertEquals(1, count("operations"));
    assertEquals(events, count("resource_audit_events"));
    assertEquals(0, count("reservation_notification_tasks"));
    assertEquals(0, count("resource_cancellation_tasks"));
  }

  private static String compete(CyclicBarrier barrier, Callable<?> command) throws Exception {
    barrier.await(5, TimeUnit.SECONDS);
    try {
      command.call();
      return "OK";
    } catch (Api.Failure rejection) {
      return rejection.code;
    }
  }

  private static List<String> race(Callable<?> first, Callable<?> second) throws Exception {
    var barrier = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a = pool.submit(() -> compete(barrier, first));
      var b = pool.submit(() -> compete(barrier, second));
      return List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
    }
  }

  @Test
  void sameSeatRaceGrantsOneBooking() throws Exception {
    var outcomes = race(this::book, this::book);
    assertTrue(outcomes.contains("OK"));
    assertTrue(outcomes.contains("RESERVATION_CONFLICT"));
    assertEquals(1, count("reservations"));
    assertEquals(1, count("resource_audit_events"));
  }

  @Test
  void wholeRoomAndSeatRaceCannotBothWin() throws Exception {
    var request = claim(version(), NINE, TEN);
    var outcomes = race(this::book, () -> allocation.apply(M2, Ids.uuid(), request));
    assertTrue(outcomes.equals(List.of("OK", "PERSONAL_RESERVATION_CONFLICT"))
        || outcomes.equals(List.of("ROOM_UNAVAILABLE", "OK")), outcomes.toString());
    assertEquals(1, count("reservations") + count("resource_effects"));
    assertEquals(1, count("resource_audit_events"));
  }
}
