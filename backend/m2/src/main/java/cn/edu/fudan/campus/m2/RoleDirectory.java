package cn.edu.fudan.campus.m2;

import cn.edu.fudan.campus.common.*;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class RoleDirectory {
  // identity:manage remains a bootstrap grant and cannot be delegated via a custom role.
  static final List<String> ASSIGNABLE = List.of(
      "resources:read", "resources:manage", "reservations:read", "reservations:create",
      "reservations:cancel", "reservations:checkin", "reservations:stats",
      "roomapplications:create", "roomapplications:read", "roomapplications:approve:department",
      "roomapplications:approve:resource", "workorders:create", "workorders:read",
      "workorders:assign", "workorders:accept", "workorders:repair", "audit:read",
      "notifications:manage");

  public record Definition(@NotBlank @Size(max=64) String name,
      @NotNull @Size(max=40) Set<@NotBlank String> permissions, @Positive Long version) {}
  public record Role(String id, String name, long version, List<String> permissions) {}
  private final JdbcTemplate db;

  public RoleDirectory(JdbcTemplate db) {
    this.db = db;
  }

  @Transactional(readOnly = true)
  public List<Role> roles() {
    var permissions = new HashMap<String,List<String>>();
    db.query("SELECT role_id,permission FROM identity_role_permissions ORDER BY permission", row -> {
      permissions.computeIfAbsent(row.getString(1), k -> new ArrayList<>()).add(row.getString(2));
    });
    return db.query("SELECT id,name,version FROM identity_roles ORDER BY name", (r,n) ->
        new Role(r.getString(1),r.getString(2),r.getLong(3),
            permissions.getOrDefault(r.getString(1), List.of())));
  }

  @Transactional(readOnly = true)
  public List<Map<String,Object>> users() {
    var users = db.queryForList("""
        SELECT id,username,display_name,department_code,enabled FROM users ORDER BY username
        """);
    var roles = new HashMap<String,List<String>>();
    db.query("SELECT user_id,role_id FROM identity_user_roles ORDER BY role_id", row -> {
      roles.computeIfAbsent(row.getString(1), k -> new ArrayList<>()).add(row.getString(2));
    });
    var direct = new HashMap<String,List<String>>();
    db.query("SELECT user_id,permission FROM permissions ORDER BY permission", row -> {
      direct.computeIfAbsent(row.getString(1), k -> new ArrayList<>()).add(row.getString(2));
    });
    for (var user : users) {
      user.put("roleIds", roles.getOrDefault(user.get("id"), List.of()));
      user.put("directPermissions", direct.getOrDefault(user.get("id"), List.of()));
    }
    return users;
  }

  public Role save(String actor, String roleId, Definition input) {
    if (!ASSIGNABLE.containsAll(input.permissions()))
      throw Api.fail(400, "INVALID_PERMISSION", "包含未知或不可委派的权限");
    boolean create = roleId == null;
    String id = create ? Ids.uuid() : Ids.uuid(roleId);
    String name = input.name().strip();
    if (create && input.version() != null)
      throw Api.fail(400, "BAD_VERSION", "创建时无需提供版本");
    if (!create) {
      var role = lock(id);
      if (!Objects.equals(input.version(), role.version()))
        throw Api.fail(409, "ROLE_VERSION_CONFLICT", "角色已更新，请刷新后再提交");
      if (role.name().equals(name) && input.permissions().equals(Set.copyOf(role.permissions())))
        return role;
    }
    try {
      if (create) db.update("INSERT INTO identity_roles(id,name) VALUES(?,?)", id, name);
      else db.update("UPDATE identity_roles SET name=?,version=version+1 WHERE id=?", name, id);
    } catch (DuplicateKeyException e) {
      throw Api.fail(409, "ROLE_EXISTS", "角色名称已存在");
    }
    db.update("DELETE FROM identity_role_permissions WHERE role_id=?", id);
    for (String p : input.permissions())
      db.update("INSERT INTO identity_role_permissions(role_id,permission) VALUES(?,?)", id, p);
    Role result = lock(id);
    audit(actor, create ? "ROLE_CREATED" : "ROLE_UPDATED", result, null);
    return result;
  }

  public void membership(String actor, String userId, String roleId, boolean grant) {
    String user = Ids.uuid(userId);
    var role = lock(Ids.uuid(roleId));
    if (db.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE", user).isEmpty())
      throw Api.fail(404, "USER_NOT_FOUND", "用户不存在");
    boolean assigned = !db.queryForList(
        "SELECT role_id FROM identity_user_roles WHERE user_id=? AND role_id=?", user, role.id()).isEmpty();
    if (assigned == grant) return;
    if (grant) db.update("INSERT INTO identity_user_roles(user_id,role_id) VALUES(?,?)", user, role.id());
    else db.update("DELETE FROM identity_user_roles WHERE user_id=? AND role_id=?", user, role.id());
    audit(actor, grant ? "ROLE_GRANTED" : "ROLE_REVOKED", role, user);
  }

  public void delete(String actor, String roleId, Long version) {
    var role = lock(Ids.uuid(roleId));
    if (!Objects.equals(version, role.version()))
      throw Api.fail(409, "ROLE_VERSION_CONFLICT", "请提供最新角色版本");
    if (!db.queryForList("SELECT user_id FROM identity_user_roles WHERE role_id=? LIMIT 1",
        role.id()).isEmpty()) throw Api.fail(409, "ROLE_IN_USE", "请先解除用户与角色的关联");
    db.update("DELETE FROM identity_roles WHERE id=?", role.id());
    audit(actor, "ROLE_DELETED", role, null);
  }

  private Role lock(String id) {
    var rows = db.queryForList("SELECT name,version FROM identity_roles WHERE id=? FOR UPDATE", id);
    if (rows.isEmpty()) throw Api.fail(404, "ROLE_NOT_FOUND", "角色不存在");
    var role = rows.getFirst();
    return new Role(id, (String) role.get("name"), ((Number)role.get("version")).longValue(),
        db.queryForList("SELECT permission FROM identity_role_permissions WHERE role_id=? ORDER BY permission",
            String.class, id));
  }

  private void audit(String actor, String action, Role role, String target) {
    db.update("""
        INSERT INTO identity_audit_events(id,actor_id,action,role_id,target_user_id,role_name,
          role_version,granted_permissions,request_id) VALUES(?,?,?,?,?,?,?,?,?)
        """, Ids.uuid(), actor, action, role.id(), target, role.name(), role.version(),
        String.join(",", role.permissions()), Trace.id());
  }

  public List<Map<String,Object>> history() {
    return db.queryForList("""
        SELECT id,actor_id,action,role_id,target_user_id,role_name,role_version,
          granted_permissions,request_id,created_at FROM identity_audit_events
        ORDER BY created_at DESC,id LIMIT 100
        """);
  }
}
