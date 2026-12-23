package cn.edu.fudan.campus.m1.resource;

import cn.edu.fudan.campus.common.Api;
import cn.edu.fudan.campus.common.Ids;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ResourceStore {
  private final JdbcTemplate db;

  ResourceStore(JdbcTemplate db) {
    this.db = db;
  }

  Map<String, Object> room(String id) {
    return findRoom(id, false);
  }

  // Every allocation, change of a source or edit to an existing room takes this lock first.
  Map<String, Object> lockRoom(String id) {
    return findRoom(id, true);
  }

  private Map<String, Object> findRoom(String id, boolean lock) {
    Ids.uuid(id);
    var rows = db.queryForList("SELECT * FROM rooms WHERE id=?" + (lock ? " FOR UPDATE" : ""), id);
    if (rows.isEmpty()) throw Api.fail(404, "ROOM_NOT_FOUND", "教室不存在");
    return rows.getFirst();
  }

  Map<String, Object> seat(String id, boolean lock) {
    Ids.uuid(id);
    var rows = db.queryForList("SELECT * FROM seats WHERE id=?" + (lock ? " FOR UPDATE" : ""), id);
    if (rows.isEmpty()) throw Api.fail(404, "SEAT_NOT_FOUND", "座位不存在");
    return rows.getFirst();
  }

  void bumpVersion(String roomId) {
    db.update("UPDATE rooms SET availability_version=availability_version+1 WHERE id=?", roomId);
  }
}
