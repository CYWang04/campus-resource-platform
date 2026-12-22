package cn.edu.fudan.campus.m1.resource;

import static org.junit.jupiter.api.Assertions.*;
import cn.edu.fudan.campus.common.Api;
import java.time.*;
import org.junit.jupiter.api.Test;

class ReservationPolicyTest {
  private final Instant now=Instant.parse("2026-10-26T00:00:00Z");
  private final Instant start=now.plusSeconds(3600);
  private final BookingPolicy.Settings defaults=new BookingPolicy.Settings(4,7,1);

  @Test void durationUsesConfiguredLimit(){
    var error=assertThrows(Api.Failure.class,()->BookingPolicy.validate(start,start.plusSeconds(6*3600),true,defaults,now));
    assertEquals("INVALID_DURATION",error.code);
    assertDoesNotThrow(()->BookingPolicy.validate(start,start.plusSeconds(6*3600),true,new BookingPolicy.Settings(6,7,2),now));
  }

  @Test void rejectsEmptyReverseAndFractionalHours(){
    assertThrows(Api.Failure.class,()->BookingPolicy.validate(start,start,true,defaults,now));
    assertThrows(Api.Failure.class,()->BookingPolicy.validate(start,start.minusSeconds(3600),true,defaults,now));
    assertEquals("WHOLE_HOUR_REQUIRED",assertThrows(Api.Failure.class,()->BookingPolicy.validate(start.plusNanos(1),start.plusSeconds(3600),true,defaults,now)).code);
    assertThrows(Api.Failure.class,()->BookingPolicy.validate(start.plusSeconds(60),start.plusSeconds(3660),true,defaults,now));
  }

  @Test void advanceWindowIsBoundedAndConfigurable(){
    assertEquals("START_IN_PAST",assertThrows(Api.Failure.class,()->BookingPolicy.validate(now,now.plusSeconds(3600),true,defaults,now)).code);
    Instant sevenDays=now.plus(Duration.ofDays(7));
    assertDoesNotThrow(()->BookingPolicy.validate(sevenDays,sevenDays.plusSeconds(3600),true,defaults,now));
    assertEquals("START_TOO_LATE",assertThrows(Api.Failure.class,()->BookingPolicy.validate(sevenDays.plusSeconds(3600),sevenDays.plusSeconds(7200),true,defaults,now)).code);
    assertThrows(Api.Failure.class,()->BookingPolicy.validate(start,start.plusSeconds(3600),true,new BookingPolicy.Settings(4,1,1),now.minus(Duration.ofDays(2))));
  }

  @Test void checkInWindowIsHalfOpen(){
    assertFalse(BookingPolicy.checkInOpen(start.minusNanos(1),start));
    assertTrue(BookingPolicy.checkInOpen(start,start));
    assertTrue(BookingPolicy.checkInOpen(start.plusSeconds(900).minusNanos(1),start));
    assertFalse(BookingPolicy.checkInOpen(start.plusSeconds(900),start));
    assertFalse(BookingPolicy.checkInOpen(start.plusSeconds(901),start));
  }
}
