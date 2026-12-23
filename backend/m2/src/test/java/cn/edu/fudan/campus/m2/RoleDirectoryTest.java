package cn.edu.fudan.campus.m2;

import static org.junit.jupiter.api.Assertions.*;

import cn.edu.fudan.campus.common.*;
import java.util.*;
import org.junit.jupiter.api.*;

class RoleDirectoryTest {
  private MigrationHistoryTest.Database fixture;
  private RoleDirectory directory;
  private AuthController auth;
  private String student;
  private String manager;
  private String token;
  private final String serviceKey = Ids.uuid();

  @BeforeEach
  void init() throws Exception {
    fixture = new MigrationHistoryTest.Database();
    fixture.flyway("m2", null).migrate();
    var db = fixture.db;
    directory = new RoleDirectory(db);
    auth = new AuthController(db, new Identity(serviceKey, "http://unused.invalid"));
    var password = Ids.uuid();
    auth.seed(password).run(null);
    student = db.queryForObject("SELECT id FROM users WHERE username='student'", String.class);
    manager = db.queryForObject("SELECT id FROM users WHERE username='manager'", String.class);
    var result = (Map<?,?>) auth.login(new AuthController.Login("student", password));
    token = (String)((Map<?,?>)result.get("data")).get("token");
  }

  @AfterEach void close() throws Exception { fixture.close(); }

  private List<String> permissions() {
    return auth.introspect(serviceKey, new AuthController.Token(token)).permissions();
  }

  @Test void effectivePermissionsChangeOnSameSessionWithoutLosingDirectPermissions() {
    var before = permissions();
    assertFalse(before.contains("reservations:stats"));
    var role = directory.save(manager,null,new RoleDirectory.Definition(
        "统计",Set.of("reservations:stats","resources:read"),null));
    directory.membership(manager,student,role.id(),true);
    directory.membership(manager,student,role.id(),true);
    assertTrue(permissions().contains("reservations:stats"));
    assertEquals(before.size()+1,permissions().size());
    var newRole = directory.save(manager,role.id(),
        new RoleDirectory.Definition("统计",Set.of("workorders:repair"),1L));
    assertFalse(permissions().contains("reservations:stats"));
    assertTrue(permissions().contains("workorders:repair"));
    assertEquals(409, assertThrows(Api.Failure.class, () ->
        directory.delete(manager,role.id(),newRole.version())).status);
    directory.membership(manager,student,role.id(),false);
    directory.membership(manager,student,role.id(),false);
    assertEquals(before,permissions());
    directory.delete(manager,role.id(),newRole.version());
    assertEquals(5,directory.history().size());
    assertTrue(directory.roles().isEmpty());
  }

  @Test void protectedGrantsAndStaleChangesFail() {
    var controller = new RoleController(auth, directory);
    assertEquals(403,assertThrows(Api.Failure.class,()->controller.users("Bearer "+token)).status);
    assertEquals(401,assertThrows(Api.Failure.class,()->controller.users(null)).status);
    for (String p : List.of("identity:manage","not-a-permission"))
      assertEquals(400,assertThrows(Api.Failure.class,()->directory.save(manager,null,
          new RoleDirectory.Definition("权限", Set.of(p), null))).status);
    var role = directory.save(manager,null,new RoleDirectory.Definition("查看", Set.of(),null));
    assertEquals(409,assertThrows(Api.Failure.class,()->directory.save(manager,role.id(),
        new RoleDirectory.Definition("过期",Set.of("resources:manage"),2L))).status);
    assertEquals(1,directory.history().size());
    assertEquals("查看",directory.roles().getFirst().name());
  }

  @Test void roleOnlyAccountHasExactlyTheConfiguredPermissions() {
    var db = fixture.db;
    String id = Ids.uuid();
    db.update("""
        INSERT INTO users(id,username,display_name,email,password_hash)
        SELECT ?, 'role-only','Role only','role-only@campus.test',password_hash
        FROM users WHERE id=?
        """, id,student);
    String session = Ids.uuid();
    db.update("INSERT INTO sessions(token_hash,user_id,expires_at) VALUES(?,?,?)",
        Ids.hash(session),id,java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(3600)));
    var input = new AuthController.Token(session);
    assertTrue(auth.introspect(serviceKey,input).permissions().isEmpty());
    var role = directory.save(manager,null,
        new RoleDirectory.Definition("仅读统计",Set.of("reservations:stats"),null));
    directory.membership(manager,id,role.id(),true);
    assertEquals(List.of("reservations:stats"),auth.introspect(serviceKey,input).permissions());
    directory.membership(manager,id,role.id(),false);
    assertTrue(auth.introspect(serviceKey,input).permissions().isEmpty());
  }

  @Test void secondRoleKeepsItsGrantAfterFirstRevocation() {
    var roles = new ArrayList<String>();
    for (String name : List.of("甲","乙")) {
      String id = directory.save(manager,null,
          new RoleDirectory.Definition(name,Set.of("reservations:stats"),null)).id();
      roles.add(id);
      directory.membership(manager,student,id,true);
    }
    directory.membership(manager,student,roles.getFirst(),false);
    assertTrue(permissions().contains("reservations:stats"));
    directory.membership(manager,student,roles.getLast(),false);
    assertFalse(permissions().contains("reservations:stats"));
  }
}
