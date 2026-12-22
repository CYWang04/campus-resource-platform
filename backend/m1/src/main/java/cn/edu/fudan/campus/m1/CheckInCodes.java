package cn.edu.fudan.campus.m1;

import cn.edu.fudan.campus.common.Identity;
import cn.edu.fudan.campus.common.Ids;
import cn.edu.fudan.campus.m1.resource.BookingPolicy;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
class CheckInCodes {
  private final Identity identity;
  private final Clock clock;

  CheckInCodes(Identity identity, Clock clock) {
    this.identity = identity;
    this.clock = clock;
  }

  Map<String, String> today(String roomId) {
    LocalDate date = LocalDate.ofInstant(clock.instant(), BookingPolicy.ZONE);
    return Map.of("roomId", roomId, "date", date.toString(), "code", forDate(roomId, date));
  }

  String forDate(String roomId, LocalDate date) {
    String hash = Ids.hash(identity.key() + "|" + roomId + "|" + date);
    long value = Long.parseLong(hash.substring(0, 12), 16) % 1000000;
    return String.format(Locale.ROOT, "%06d", value);
  }
}
