package cn.edu.fudan.campus.m3;

import cn.edu.fudan.campus.common.*;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
public class NotificationController {
  private final Identity identity;
  private final NotificationCenter center;

  public NotificationController(Identity identity, NotificationCenter center) {
    this.identity = identity;
    this.center = center;
  }

  @PostMapping("/internal/v1/notifications")
  public Object receive(@RequestHeader(value="X-Service-Key", required=false) String key,
      @Valid @RequestBody NotificationCenter.Event event) {
    identity.internal(key);
    return Api.ok(center.receive(event));
  }

  @GetMapping("/api/v1/notifications")
  public Object inbox(@RequestHeader(value="Authorization", required=false) String auth) {
    return Api.ok(center.inbox(identity.require(auth, null).id()));
  }

  @PutMapping("/api/v1/notifications/{id}/read")
  public Object read(@RequestHeader(value="Authorization", required=false) String auth,
      @PathVariable String id) {
    center.markRead(identity.require(auth, null).id(), id);
    return Api.ok(Map.of("isRead",true));
  }

  @GetMapping("/api/v1/admin/notifications/failed")
  public Object failures(@RequestHeader(value="Authorization", required=false) String auth) {
    identity.require(auth,"notifications:manage");
    return Api.ok(center.failures());
  }

  @PostMapping("/api/v1/admin/notifications/{id}/retry")
  public Object retry(@RequestHeader(value="Authorization", required=false) String auth,
      @PathVariable String id) {
    center.retry(identity.require(auth,"notifications:manage").id(), id);
    return Api.ok(Map.of("mailState","PENDING"));
  }
}
