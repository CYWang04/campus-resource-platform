package cn.edu.fudan.campus.m1;

import cn.edu.fudan.campus.common.Api;
import cn.edu.fudan.campus.common.Identity;
import cn.edu.fudan.campus.m1.resource.BookingPolicy;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
public class ReservationPolicy {
  private final Identity identity;
  private final BookingPolicy policy;

  public ReservationPolicy(Identity identity, BookingPolicy policy) {
    this.identity = identity;
    this.policy = policy;
  }

  @GetMapping("/api/v1/reservation-policy")
  public Object read(@RequestHeader(value = "Authorization", required = false) String auth) {
    identity.require(auth, "resources:read");
    return Api.ok(policy.current());
  }

  @PutMapping("/api/v1/admin/reservation-policy")
  public Object update(@RequestHeader(value = "Authorization", required = false) String auth,
      @Valid @RequestBody BookingPolicy.Settings input) {
    var actor = identity.require(auth, "resources:manage");
    return Api.ok(policy.update(actor.id(), input));
  }
}
