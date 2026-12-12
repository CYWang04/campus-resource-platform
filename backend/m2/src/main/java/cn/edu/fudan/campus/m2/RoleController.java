package cn.edu.fudan.campus.m2;

import cn.edu.fudan.campus.common.Api;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/admin")
public class RoleController {
  private final AuthController auth;
  private final RoleDirectory directory;

  public RoleController(AuthController auth, RoleDirectory directory) {
    this.auth = auth;
    this.directory = directory;
  }

  private String admin(String bearer) {
    return auth.requireLocal(bearer, "identity:manage").id();
  }

  @GetMapping("/permissions")
  public Object permissions(@RequestHeader(value="Authorization", required=false) String bearer) {
    admin(bearer);
    return Api.ok(RoleDirectory.ASSIGNABLE);
  }

  @GetMapping("/users")
  public Object users(@RequestHeader(value="Authorization", required=false) String bearer) {
    admin(bearer);
    return Api.ok(directory.users());
  }

  @GetMapping("/roles")
  public Object roles(@RequestHeader(value="Authorization", required=false) String bearer) {
    admin(bearer);
    return Api.ok(directory.roles());
  }

  @PostMapping("/roles")
  public Object create(@RequestHeader(value="Authorization", required=false) String bearer,
      @Valid @RequestBody RoleDirectory.Definition input) {
    return Api.ok(directory.save(admin(bearer), null, input));
  }

  @PutMapping("/roles/{roleId}")
  public Object edit(@RequestHeader(value="Authorization", required=false) String bearer,
      @PathVariable String roleId, @Valid @RequestBody RoleDirectory.Definition input) {
    return Api.ok(directory.save(admin(bearer), roleId, input));
  }

  @DeleteMapping("/roles/{roleId}")
  public Object delete(@RequestHeader(value="Authorization", required=false) String bearer,
      @PathVariable String roleId, @RequestParam(required=false) Long version) {
    directory.delete(admin(bearer), roleId, version);
    return Api.ok(Map.of("deleted", true));
  }

  @PutMapping("/users/{userId}/roles/{roleId}")
  public Object grant(@RequestHeader(value="Authorization", required=false) String bearer,
      @PathVariable String userId, @PathVariable String roleId) {
    directory.membership(admin(bearer), userId, roleId, true);
    return Api.ok(Map.of("assigned", true));
  }

  @DeleteMapping("/users/{userId}/roles/{roleId}")
  public Object revoke(@RequestHeader(value="Authorization", required=false) String bearer,
      @PathVariable String userId, @PathVariable String roleId) {
    directory.membership(admin(bearer), userId, roleId, false);
    return Api.ok(Map.of("assigned", false));
  }

  @GetMapping("/role-audit")
  public Object history(@RequestHeader(value="Authorization", required=false) String bearer) {
    auth.requireLocal(bearer, "audit:read");
    return Api.ok(directory.history());
  }
}
