package cn.edu.fudan.campus.m1;

import cn.edu.fudan.campus.common.Api;
import cn.edu.fudan.campus.common.Identity;
import cn.edu.fudan.campus.m1.resource.ResourceAuditLog;
import cn.edu.fudan.campus.m1.resource.ResourceOutbox;
import org.springframework.web.bind.annotation.*;

@RestController
public class ResourceAudit {
  private final Identity identity;
  private final ResourceAuditLog audit;
  private final ResourceOutbox outbox;

  public ResourceAudit(Identity identity, ResourceAuditLog audit, ResourceOutbox outbox) {
    this.identity = identity;
    this.audit = audit;
    this.outbox = outbox;
  }

  @GetMapping("/api/v1/admin/resource-audit-events")
  public Object list(@RequestHeader(value = "Authorization", required = false) String auth) {
    identity.require(auth, "audit:read");
    return Api.ok(audit.recent());
  }

  @GetMapping("/api/v1/admin/resource-sync-tasks")
  public Object tasks(@RequestHeader(value = "Authorization", required = false) String auth) {
    identity.require(auth, "resources:manage");
    return Api.ok(outbox.recentCancellations());
  }
}
