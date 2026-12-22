package cn.edu.fudan.campus.m1;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import cn.edu.fudan.campus.common.*;
import cn.edu.fudan.campus.m1.resource.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class IdempotencyTest {
  private final ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  @Test void successfulCreationCanReplayAfterItsStartTime() throws Exception {
    var db=mock(JdbcTemplate.class);var identity=mock(Identity.class);var allocation=mock(ResourceAllocation.class);
    var actor=new Identity.Actor("student","student","Student","student@campus.test","CS",List.of("reservations:create"));
    when(identity.require("Bearer test","reservations:create")).thenReturn(actor);
    var input=new Reservations.Create(UUID.randomUUID().toString(),Instant.parse("2020-01-01T00:00:00Z"),Instant.parse("2020-01-01T01:00:00Z"),"复习");
    String fingerprint=Ids.hash("CREATE"+json.writeValueAsString(input));
    when(db.queryForList("SELECT fingerprint,result_json FROM reservation_commands WHERE actor_id=? AND idempotency_key=? FOR UPDATE","student","same-key"))
        .thenReturn(List.of(Map.of("fingerprint",fingerprint,"result_json","{\"id\":\"existing-reservation\",\"status\":\"CONFIRMED\"}")));
    var controller=new Reservations(db, identity, json, mock(BookingPolicy.class),
        mock(ResourceAuditLog.class), allocation, mock(CheckInCodes.class));
    var response=(Map<?,?>)controller.create("Bearer test","same-key",input);
    assertEquals("existing-reservation",((Map<?,?>)response.get("data")).get("id"));
    verifyNoInteractions(allocation);
    assertTrue(mockingDetails(db).getInvocations().stream().noneMatch(i->i.getMethod().getName().equals("update")));
  }
}
